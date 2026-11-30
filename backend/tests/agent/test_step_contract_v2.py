"""Phase 1 tests: v2 step contract, legacy adapter, 3 migrated recipes, and nav graph subset."""
from __future__ import annotations

import pytest
from httpx import ASGITransport, AsyncClient

from app.agent.nodes.plan import _plan_from_recipe
from app.agent.schemas import (
    AppVersionRange,
    GuidancePlan,
    NavGraphSubset,
    NodeMatcher,
    Plan,
    PostconditionAnyOf,
    PostconditionDialog,
    PostconditionInPlace,
    PostconditionPackage,
    PostconditionScreen,
    PostconditionTextEntered,
    ScreenSpec,
    StepAction,
    WindowKind,
)
from app.db.database import get_session_factory
from app.main import app
from app.nav.importer import import_all_recipes
from app.recipes.loader import load_all_recipes, upgrade_legacy_recipe


def test_v2_postconditions_and_guidance_plan_validate() -> None:
    p_screen = PostconditionScreen(
        screen=ScreenSpec(
            package="com.whatsapp",
            window_kind=WindowKind.APPLICATION,
            title_any=["Settings"],
            must_have=[NodeMatcher(text_any=["Chats"])],
        )
    )
    p_in_place = PostconditionInPlace(
        node_state=NodeMatcher(resource_id="switch_widget", checked=True)
    )
    p_dialog = PostconditionDialog(
        screen=ScreenSpec(package="com.whatsapp", window_kind=WindowKind.DIALOG)
    )
    p_text = PostconditionTextEntered(target=NodeMatcher(role="edit_text"))
    p_any = PostconditionAnyOf(any_of=[p_screen, p_in_place])

    assert p_screen.type == "SCREEN"
    assert p_in_place.type == "IN_PLACE"
    assert p_dialog.type == "DIALOG"
    assert p_text.type == "TEXT_ENTERED"
    assert len(p_any.any_of) == 2
    assert GuidancePlan is Plan


def test_legacy_recipe_adapter_upgrades_v1_recipes() -> None:
    legacy = {
        "recipe_id": "test.legacy.v1",
        "app_package": "com.example.app",
        "steps": [
            {
                "step_id": "l1",
                "instruction_key": "tap_btn",
                "target_spec": {
                    "labels": ["Save"],
                    "view_id_hints": ["btn_save"],
                    "roles": ["button"],
                    "region_hint": "bottom_right",
                },
                "expected_after": {"package": "com.example.app"},
                "speech_text": "Tap Save.",
                "caption_text": "Save",
                "risk": "none",
            }
        ],
        "completion_check": {"package": "com.example.app"},
    }
    upgraded = upgrade_legacy_recipe(legacy)
    assert upgraded["goal_post"] == {"package": "com.example.app"}
    assert upgraded["nav_graph_ref"] == "com.example.app"
    step = upgraded["steps"][0]
    assert step["pre"]["package"] == "com.example.app"
    assert step["action"] == "TAP"
    assert step["instructions"]["en"] == "Save"
    assert step["target_spec"]["resource_id"] == "btn_save"
    assert step["target_spec"]["text_any"] == ["Save"]

    plan = _plan_from_recipe(legacy, "Save item")
    assert plan is not None
    assert plan.goal_post == PostconditionPackage(package="com.example.app")
    assert plan.steps[0].pre is not None


@pytest.mark.parametrize(
    "recipe_id",
    [
        "whatsapp.font_size.v2",
        "settings.display_font_size.v1",
        "settings.wifi.v1",
    ],
)
def test_three_migrated_recipes_have_en_ta_hi_pre_post_and_goal_post(recipe_id: str) -> None:
    recipes = load_all_recipes()
    assert recipe_id in recipes
    raw = recipes[recipe_id]
    assert raw.get("goal_post") is not None
    assert raw.get("nav_graph_ref") == raw["app_package"]
    for st in raw["steps"]:
        assert st.get("pre") is not None
        assert st.get("action") in {a.value for a in StepAction}
        instr = st.get("instructions") or {}
        assert instr.get("en"), f"{recipe_id}:{st['step_id']} missing en"
        assert instr.get("ta"), f"{recipe_id}:{st['step_id']} missing ta"
        assert instr.get("hi"), f"{recipe_id}:{st['step_id']} missing hi"

    plan = _plan_from_recipe(raw, f"Run {recipe_id}")
    assert plan is not None
    assert plan.goal_post is not None
    assert plan.plan_version >= 2


async def _register(client: AsyncClient) -> dict[str, str]:
    reg = await client.post("/v1/devices/register", json={"app_version": "0.1.0"})
    assert reg.status_code == 201
    return {"Authorization": f"Bearer {reg.json()['device_token']}"}


async def _seed_recipes() -> None:
    async with get_session_factory()() as db:
        await import_all_recipes(db)
        await db.commit()


@pytest.mark.asyncio
async def test_session_nav_graph_endpoint_returns_nodes_and_edges() -> None:
    await _seed_recipes()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        headers = await _register(client)
        sess = await client.post("/v1/sessions", headers=headers)
        assert sess.status_code == 201
        session_id = sess.json()["session_id"]

        resp = await client.get(
            f"/v1/sessions/{session_id}/nav-graph",
            params={"package": "com.whatsapp"},
            headers=headers,
        )
        assert resp.status_code == 200
        subset = NavGraphSubset.model_validate(resp.json())
        assert subset.package == "com.whatsapp"
        assert len(subset.nodes) >= 1
        assert len(subset.edges) >= 1
        assert all(n.screen_spec.package == "com.whatsapp" for n in subset.nodes)


@pytest.mark.asyncio
async def test_session_nav_graph_requires_auth_and_session_ownership() -> None:
    await _seed_recipes()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        owner = await _register(client)
        other = await _register(client)
        session_id = (await client.post("/v1/sessions", headers=owner)).json()["session_id"]
        url = f"/v1/sessions/{session_id}/nav-graph"

        no_auth = await client.get(url, params={"package": "com.whatsapp"})
        assert no_auth.status_code == 401

        foreign = await client.get(url, params={"package": "com.whatsapp"}, headers=other)
        assert foreign.status_code == 404


@pytest.mark.asyncio
async def test_deprecated_graph_subset_alias_requires_device_auth() -> None:
    await _seed_recipes()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        params = {"package": "com.whatsapp"}
        assert (await client.get("/v1/nav/graph-subset", params=params)).status_code == 401

        headers = await _register(client)
        resp = await client.get("/v1/nav/graph-subset", params=params, headers=headers)
        assert resp.status_code == 200
        assert len(NavGraphSubset.model_validate(resp.json()).nodes) >= 1


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("*", None),
        ("", None),
        (None, None),
        ("2.24.1", AppVersionRange(min="2.24.1", max=None)),
        ({"min": "2.20", "max": "2.30"}, AppVersionRange(min="2.20", max="2.30")),
    ],
)
def test_app_version_range_accepts_legacy_and_object_forms(
    raw: object, expected: AppVersionRange | None
) -> None:
    assert AppVersionRange.from_legacy(raw) == expected
    plan = Plan.model_validate(
        {
            "goal": "g",
            "app_package": "com.whatsapp",
            "app_version_range": raw,
            "steps": [
                {
                    "step_id": "s1",
                    "instruction_key": "k",
                    "speech_text": "Tap",
                    "caption_text": "Tap",
                    "target_spec": {"labels": ["Settings"]},
                    "expected_after": {"package": "com.whatsapp"},
                    "risk": "none",
                }
            ],
            "completion_check": {"package": "com.whatsapp"},
        }
    )
    assert plan.app_version_range == expected


def test_step_and_plan_accept_disabled_hint_loading_markers_and_interstitials() -> None:
    plan = Plan.model_validate(
        {
            "goal": "g",
            "app_package": "com.whatsapp",
            "interstitials": [{"package": "com.whatsapp", "title_any": ["What's new"]}],
            "steps": [
                {
                    "step_id": "s1",
                    "instruction_key": "k",
                    "speech_text": "Tap",
                    "caption_text": "Tap",
                    "target_spec": {"labels": ["Save"]},
                    "expected_after": {"package": "com.whatsapp"},
                    "risk": "none",
                    "disabled_hint": {
                        "en": "First type a name.",
                        "ta": "முதலில் பெயரை எழுதுங்கள்.",
                        "hi": "पहले नाम लिखें।",
                    },
                    "loading_markers": [{"class_any": ["android.widget.ProgressBar"]}],
                }
            ],
            "completion_check": {"package": "com.whatsapp"},
        }
    )
    step = plan.steps[0]
    assert set(step.disabled_hint) == {"en", "ta", "hi"}
    assert step.loading_markers[0].class_any == ["android.widget.ProgressBar"]
    assert plan.interstitials[0].title_any == ["What's new"]
    defaults = Plan.model_validate({**plan.model_dump(), "interstitials": []})
    assert defaults.interstitials == []


def test_migrated_recipe_plans_carry_no_coordinates() -> None:
    forbidden = {"x", "y", "bounds", "bounds_px", "coordinates", "rect"}

    def walk(node: object) -> None:
        if isinstance(node, dict):
            assert not (forbidden & set(node)), f"coordinate-like key in {sorted(node)}"
            for v in node.values():
                walk(v)
        elif isinstance(node, list):
            for v in node:
                walk(v)

    for raw in load_all_recipes().values():
        plan = _plan_from_recipe(raw, "goal")
        assert plan is not None
        walk(plan.model_dump())
