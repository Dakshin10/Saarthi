"""Navigation Knowledge Base -> Plan generator (Phase 3)."""
from __future__ import annotations

import re
import uuid

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.nodes.respond import lint_speech_text
from app.agent.schemas import (
    AppVersionRange,
    AssistSpec,
    NavDestination,
    NavElement,
    NavRegionHint,
    NodeMatcher,
    Plan,
    Postcondition,
    PostconditionAnyOfLabels,
    PostconditionPackage,
    ScreenRegion,
    ScreenSpec,
    SelectorKind,
    StepAction,
    StepSpec,
    TargetSpec,
)
from app.core.config import get_settings
from app.db.models import NavElementRow
from app.integrations.tts import resolve_voice_for_language, tts_cache_key
from app.nav.graph import (
    NavPathResult,
    NavPathStep,
    dijkstra_path,
    load_app_graph,
)
from app.nav.search import (
    canonical_oem_candidates,
    normalize_ui_locale,
    search_destinations,
)
from app.safety.policy import compute_risk_tier

_VALID_TARGET_ROLES: frozenset[str] = frozenset({
    "button",
    "text",
    "edit_text",
    "image",
    "image_button",
    "checkbox",
    "switch",
    "radio",
    "link_or_row",
    "list_item",
    "scroll_view",
    "other",
    "unlabeled",
})

_CLASS_ROLE_MAP: dict[str, str] = {
    "imagebutton": "image_button",
    "button": "button",
    "edittext": "edit_text",
    "radiobutton": "radio",
    "checkbox": "checkbox",
    "switch": "switch",
    "switchcompat": "switch",
    "materialswitch": "switch",
    "textview": "text",
    "imageview": "image",
    "linearlayout": "list_item",
    "relativelayout": "list_item",
}


def infer_oem_from_device_model(device_model: str | None) -> str | None:
    if not device_model:
        return None
    low = device_model.lower()
    if "samsung" in low or low.startswith("sm-"):
        return "samsung"
    if any(tok in low for tok in ("xiaomi", "redmi", "poco")):
        return "xiaomi"
    if any(tok in low for tok in ("oppo", "realme", "oneplus")):
        return "oppo_realme"
    if any(tok in low for tok in ("vivo", "iqoo")):
        return "vivo"
    if any(tok in low for tok in ("pixel", "sdk", "emulator", "gphone", "aosp")):
        return "aosp"
    return None


def _normalize_plan_language(language: str | None) -> str:
    if not language:
        return "en"
    low = language.lower()
    if low == "ta_mixed":
        return "ta_mixed"
    if low.startswith("ta"):
        return "ta"
    if low.startswith("hi"):
        return "hi"
    return "en"


def _map_nav_region(hint: NavRegionHint | None) -> str | None:
    if hint is None:
        return None
    return {
        NavRegionHint.overflow_menu: ScreenRegion.top_right.value,
        NavRegionHint.top_bar: ScreenRegion.top_center.value,
        NavRegionHint.bottom_bar: ScreenRegion.bottom_center.value,
        NavRegionHint.upper_half: ScreenRegion.middle_left.value,
        NavRegionHint.lower_half: ScreenRegion.bottom_left.value,
    }.get(hint)


def _map_class_to_roles(class_name: str | None) -> list[str]:
    if not class_name:
        return []
    simple = class_name.lower().rsplit(".", 1)[-1]
    if simple in _VALID_TARGET_ROLES:
        return [simple]
    mapped = _CLASS_ROLE_MAP.get(simple)
    if mapped:
        return [mapped]
    for k, v in _CLASS_ROLE_MAP.items():
        if k in simple:
            return [v]
    return ["other"]


def _element_to_target_spec(el: NavElement, package: str | None) -> TargetSpec:
    labels: list[str] = []
    view_id_hints: list[str] = []
    roles: list[str] = []

    def _add_label(val: str | None) -> None:
        if val and val.strip() and val.strip() not in labels:
            labels.append(val.strip())

    def _add_hint(val: str | None) -> None:
        if val and val.strip() and val.strip() not in view_id_hints:
            view_id_hints.append(val.strip())

    _add_hint(el.resource_id)
    _add_label(el.text.en)
    _add_label(el.text.ta)
    _add_label(el.text.hi)
    _add_label(el.content_desc)

    for sel in el.selectors:
        if sel.kind == SelectorKind.resource_id:
            _add_hint(sel.value)
        elif sel.kind in (SelectorKind.text, SelectorKind.content_desc):
            _add_label(sel.value)
            if sel.text is not None:
                _add_label(sel.text.en)
                _add_label(sel.text.ta)
                _add_label(sel.text.hi)
        elif sel.kind == SelectorKind.class_name:
            for r in _map_class_to_roles(sel.value):
                if r not in roles:
                    roles.append(r)

    if not roles:
        roles = _map_class_to_roles(el.class_name)

    return TargetSpec(
        labels=labels,
        view_id_hints=view_id_hints,
        roles=roles,
        region_hint=_map_nav_region(el.region_hint),
        package=package,
    )


def _best_label_for_lang(el: NavElement, lang: str, fallback: str) -> str:
    if lang == "ta":
        return el.text.ta or el.text.en or el.content_desc or fallback
    if lang == "hi":
        return el.text.hi or el.text.en or el.content_desc or fallback
    return el.text.en or el.content_desc or el.text.ta or el.text.hi or fallback


def _format_step_copy(
    label: str,
    lang: str,
    *,
    is_open_app: bool = False,
    is_terminal: bool = False,
    control_kind: str | None = None,
    recipe_speech: str | None = None,
    recipe_caption: str | None = None,
) -> tuple[str, str]:
    clean = label.strip() or "Next"
    if lang == "ta_mixed" and recipe_speech and recipe_caption:
        return lint_speech_text(recipe_speech), recipe_caption

    if is_open_app:
        speech = {
            "en": f"Tap {clean} to open it.",
            "ta": f"{clean}-ஐத் திறக்கவும்.",
            "hi": f"{clean} खोलने के लिए दबाएँ।",
            "ta_mixed": f"{clean}-ai thiravum.",
        }[lang]
        caption = {
            "en": f"Open {clean}",
            "ta": f"{clean}-ஐத் திறக்கவும்",
            "hi": f"{clean} खोलें",
            "ta_mixed": f"Open {clean}",
        }[lang]
        return lint_speech_text(speech), caption

    if is_terminal and control_kind == "radio":
        speech = {
            "en": f"Select {clean}.",
            "ta": f"{clean}-ஐத் தேர்ந்தெடுக்கவும்.",
            "hi": f"{clean} चुनें।",
            "ta_mixed": f"{clean}-ai thodunga.",
        }[lang]
    elif is_terminal and control_kind in ("switch", "checkbox"):
        speech = {
            "en": f"Tap {clean} switch.",
            "ta": f"{clean} சுவிட்சைத் தட்டவும்.",
            "hi": f"{clean} स्विच दबाएँ।",
            "ta_mixed": f"{clean} switch-ai thodunga.",
        }[lang]
    else:
        speech = {
            "en": f"Tap on {clean}.",
            "ta": f"{clean}-ஐத் தட்டவும்.",
            "hi": f"{clean} पर दबाएँ।",
            "ta_mixed": f"{clean}-ai thodunga.",
        }[lang]

    caption = clean if lang == "en" else speech.rstrip(".।")
    if recipe_caption and "⋮" in recipe_caption and lang in ("en", "ta_mixed"):
        caption = recipe_caption
    return lint_speech_text(speech), caption


def _is_open_app_step(step: NavPathStep, display_name: str) -> bool:
    cap = step.caption.lower()
    return (
        step.from_signature.endswith(":entry")
        or cap == f"open {display_name.lower()}"
        or cap == display_name.lower()
    )


async def _load_screen_labels(
    db: AsyncSession, app_id: int
) -> dict[str, list[str]]:
    rows = list(
        (
            await db.execute(
                select(NavElementRow).where(NavElementRow.app_id == app_id)
            )
        )
        .scalars()
        .all()
    )
    by_sig: dict[str, list[str]] = {}
    for row in rows:
        if row.structural_only:
            continue
        lbl = row.text_en or row.content_desc or row.text_ta or row.text_hi
        if lbl and lbl.strip():
            bucket = by_sig.setdefault(row.signature, [])
            if lbl.strip() not in bucket:
                bucket.append(lbl.strip())
    return by_sig


def _postcondition_for_step(
    package: str,
    step: NavPathStep,
    screen_labels_by_sig: dict[str, list[str]],
    *,
    is_open_app: bool,
) -> Postcondition:
    if is_open_app:
        return PostconditionPackage(package=package)
    if step.to_signature:
        labels = screen_labels_by_sig.get(step.to_signature, [])
        if labels:
            return PostconditionAnyOfLabels(any_of_labels=labels[:6], package=package)
    return PostconditionPackage(package=package)


def nav_path_to_plan(
    path: NavPathResult,
    *,
    language: str = "en",
    current_package: str | None = None,
    screen_labels_by_sig: dict[str, list[str]] | None = None,
    goal: str | None = None,
) -> Plan:
    """Convert a solved Navigation KB Dijkstra path into a validated Plan."""
    lang = _normalize_plan_language(language)
    labels_map = screen_labels_by_sig or {}
    pkg = path.app.package
    display_name = path.app.display_name
    steps: list[StepSpec] = []

    needs_open_prefix = bool(
        current_package != pkg
        and (
            not path.steps
            or not _is_open_app_step(path.steps[0], display_name)
        )
    )

    settings = get_settings()
    _, tts_voice = resolve_voice_for_language(lang)
    cdn_base = settings.tts_cdn_base_url.rstrip("/")

    if needs_open_prefix:
        speech, caption = _format_step_copy(display_name, lang, is_open_app=True)
        by_lang = {
            l_code: _format_step_copy(display_name, l_code, is_open_app=True)[0]
            for l_code in ("en", "ta", "hi", "ta_mixed")
        }
        steps.append(
            StepSpec(
                step_id="k0",
                instruction_key=f"open_{re.sub(r'[^a-z0-9]+', '_', pkg.lower()).strip('_')}",
                target_spec=TargetSpec(
                    labels=[display_name],
                    roles=["link_or_row", "image_button"],
                    package="com.android.launcher",
                ),
                expected_after=PostconditionPackage(package=pkg),
                speech_text=speech,
                caption_text=caption,
                risk="none",
                instructions_by_lang=by_lang,
                tts_audio_url=f"{cdn_base}/{tts_cache_key(lang, tts_voice, speech)}.mp3",
                assist=AssistSpec(type="OPEN_APP", package=pkg),
            )
        )

    for idx, nav_step in enumerate(path.steps, start=1):
        is_open = _is_open_app_step(nav_step, display_name)
        label = _best_label_for_lang(nav_step.target, lang, nav_step.caption)
        speech, caption = _format_step_copy(
            label,
            lang,
            is_open_app=is_open,
            is_terminal=nav_step.is_terminal_control,
            control_kind=nav_step.target.control_kind,
            recipe_speech=nav_step.speech_text,
            recipe_caption=nav_step.caption,
        )
        by_lang = {
            l_code: _format_step_copy(
                _best_label_for_lang(nav_step.target, l_code, nav_step.caption),
                l_code,
                is_open_app=is_open,
                is_terminal=nav_step.is_terminal_control,
                control_kind=nav_step.target.control_kind,
                recipe_speech=nav_step.speech_text,
                recipe_caption=nav_step.caption,
            )[0]
            for l_code in ("en", "ta", "hi", "ta_mixed")
        }
        key_slug = re.sub(r"[^a-z0-9]+", "_", nav_step.caption.lower()).strip("_")[:32] or "step"
        risk = compute_risk_tier(nav_step.caption, None, pkg)
        if path.destination.sensitive:
            risk = "high"

        t_spec = _element_to_target_spec(
            nav_step.target,
            "com.android.launcher" if is_open else pkg,
        )
        pre_pkg = "com.android.launcher" if is_open else pkg
        pre_matchers = (
            [NodeMatcher(text_any=t_spec.labels[:4])]
            if t_spec.labels
            else (
                [NodeMatcher(resource_id=t_spec.view_id_hints[0])]
                if t_spec.view_id_hints
                else []
            )
        )
        action = (
            StepAction.TOGGLE
            if nav_step.target.control_kind in ("switch", "checkbox")
            else StepAction.TAP
        )
        steps.append(
            StepSpec(
                step_id=f"k{idx}",
                instruction_key=f"tap_{key_slug}" if not is_open else "open_app",
                instructions={k: v for k, v in by_lang.items() if k in ("en", "ta", "hi")},
                pre=ScreenSpec(package=pre_pkg, must_have=pre_matchers),
                target_spec=t_spec,
                action=action,
                expected_after=_postcondition_for_step(
                    pkg, nav_step, labels_map, is_open_app=is_open
                ),
                speech_text=speech,
                caption_text=caption,
                risk=risk,
                target_selector=nav_step.target,
                instructions_by_lang=by_lang,
                tts_audio_url=f"{cdn_base}/{tts_cache_key(lang, tts_voice, speech)}.mp3",
                expected_after_signature=nav_step.to_signature,
                assist=AssistSpec(type="OPEN_APP", package=pkg) if is_open else None,
            )
        )

    dest_labels = labels_map.get(path.destination.screen_signature, [])
    completion_check: Postcondition = (
        PostconditionAnyOfLabels(any_of_labels=dest_labels[:6], package=pkg)
        if dest_labels
        else PostconditionPackage(package=pkg)
    )

    return Plan(
        plan_id=f"plan_{uuid.uuid4().hex[:12]}",
        recipe_id=path.destination.id,
        plan_version=1,
        goal=goal or path.destination.breadcrumb,
        app_package=pkg,
        app_version_range=AppVersionRange.from_legacy(path.app.version_range),
        steps=steps,
        completion_check=completion_check,
        goal_post=completion_check,
        nav_graph_ref=pkg,
    )


async def _solve_kb_candidate(
    db: AsyncSession,
    *,
    clean_query: str,
    app_package: str | None,
    from_signature: str | None,
    current_package: str | None,
    language: str,
    search_lang: str,
    oem: str | None,
    system_lang: str | None,
    min_score: float,
    require_locale_independent: bool = False,
) -> tuple[Plan, NavDestination] | None:
    matches = await search_destinations(
        db,
        clean_query,
        app_package=app_package,
        language=search_lang,
        oem=oem,
        system_lang=system_lang,
        top_k=5,
        fallback_on_rate_limit=True,
    )
    if not matches or matches[0].score < min_score:
        return None

    dest = matches[0].destination
    graph = await load_app_graph(
        db,
        dest.app.package,
        version_range=dest.app.version_range,
        oem=dest.app.oem,
        system_lang=dest.app.system_lang,
        destination_id=dest.id,
    )
    if graph is None:
        return None

    path: NavPathResult | None = None
    if from_signature and from_signature in graph.screens and current_package == dest.app.package:
        cand_path = dijkstra_path(graph, from_signature, dest.id)
        if cand_path is not None and cand_path.steps:
            path = cand_path

    if path is None:
        entry_sig = graph.default_entry_signature()
        if entry_sig is None:
            return None
        path = dijkstra_path(graph, entry_sig, dest.id)

    if path is None or not path.steps:
        return None

    if require_locale_independent and (
        not path.edges or any(not edge.locale_independent for edge in path.edges)
    ):
        return None

    labels_by_sig = await _load_screen_labels(db, graph.app_id)
    plan = nav_path_to_plan(
        path,
        language=language,
        current_package=current_package,
        screen_labels_by_sig=labels_by_sig,
        goal=dest.breadcrumb,
    )
    return plan, dest


async def plan_from_nav_kb(
    db: AsyncSession,
    *,
    query: str,
    app_package: str | None = None,
    from_signature: str | None = None,
    current_package: str | None = None,
    language: str = "en",
    oem: str | None = None,
    system_lang: str | None = None,
    min_score: float = 0.45,
) -> tuple[Plan, NavDestination] | None:
    """
    Search NavDestinations and solve shortest path from current screen signature
    (or app entry screen) using Dijkstra. Filters by `(package, oem, system_lang)` and
    only falls back across locales on the same OEM when every edge is locale-independent.
    """
    clean_query = query.strip()
    if not clean_query:
        return None

    search_lang = (
        "ta" if language.startswith("ta") else ("hi" if language.startswith("hi") else "en")
    )
    oem_candidates: list[str | None] = (
        [*canonical_oem_candidates(oem), None] if oem else [None]
    )
    target_sys_lang = normalize_ui_locale(system_lang) if system_lang else None

    # 1. Exact OEM/alias + system_lang match (or all locales when system_lang omitted)
    for cand_oem in oem_candidates:
        result = await _solve_kb_candidate(
            db,
            clean_query=clean_query,
            app_package=app_package,
            from_signature=from_signature,
            current_package=current_package,
            language=language,
            search_lang=search_lang,
            oem=cand_oem,
            system_lang=target_sys_lang,
            min_score=min_score,
            require_locale_independent=False,
        )
        if result is not None:
            return result

    # 2. Cross-locale fallback on matching OEM ONLY when every edge is locale-independent
    if target_sys_lang is not None:
        for cand_oem in oem_candidates:
            result = await _solve_kb_candidate(
                db,
                clean_query=clean_query,
                app_package=app_package,
                from_signature=from_signature,
                current_package=current_package,
                language=language,
                search_lang=search_lang,
                oem=cand_oem,
                system_lang=None,
                min_score=min_score,
                require_locale_independent=True,
            )
            if result is not None:
                return result

    return None
