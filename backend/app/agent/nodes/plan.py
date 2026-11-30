"""Plan generation and intent-confirmation nodes (P6)."""
from __future__ import annotations

import re
import uuid
from typing import Any

from app.agent.intent_fidelity import (
    extract_direction,
    is_candidate_compatible,
    resolve_literal_package,
    resolve_priority_override_package,
    strip_leading_correction,
)
from app.agent.nodes.grounded_plan import (
    build_grounded_confirm_chips,
    build_grounded_confirm_speech,
    fetch_grounded_high_level_plan,
)
from app.agent.prompts.system_v1 import SYSTEM_PROMPT_V1
from app.agent.schemas import (
    AppVersionRange,
    AskDirective,
    AssistSpec,
    ConfirmIntentDirective,
    GuideStepDirective,
    Plan,
    PostconditionPackage,
    ProposeActionDirective,
    SpeakDirective,
    StepSpec,
    TargetSpec,
)
from app.agent.state import SessionState
from app.core.config import get_settings
from app.db.database import get_session_factory
from app.integrations.groq_client import call_groq_structured
from app.nav.fallbacks import (
    get_quick_settings_tile_hints,
    get_seed_hints_for_live_agent,
    get_settings_search_fallback_hints,
)
from app.nav.app_map import has_app_map, plan_from_app_map
from app.nav.memory import (
    plan_from_subtask_graph,
    search_task_memory,
    task_memory_to_plan,
)
from app.nav.planner import plan_from_nav_kb
from app.recipes.loader import find_recipe, upgrade_legacy_recipe

_SYSTEM_SETTING_KEYWORDS: tuple[str, ...] = (
    "bluetooth",
    "wi-fi",
    "wifi",
    "hotspot",
    "tether",
    "airplane",
    "flight mode",
    "brightness",
    "dark mode",
    "night light",
    "battery",
    "volume",
    "sound",
    "ringtone",
    "vibrate",
    "do not disturb",
    "dnd",
    "storage",
    "location",
    "gps",
    "accessibility",
    "talkback",
    "privacy",
    "security",
    "fingerprint",
    "screen lock",
    "mobile data",
    "sim",
    "date",
    "time zone",
    "language",
    "keyboard",
    "font size",
    "text size",
    "display size",
    "screen timeout",
    "sleep",
    "auto rotate",
    "rotation",
    "wallpaper",
    "theme",
    "data usage",
    "data saver",
    "roaming",
    "notification",
    "permissions",
    "app info",
    "clear cache",
    "default app",
    "developer options",
    "cast",
    "flashlight",
    "torch",
    "eye comfort",
    "blue light",
)

_IMPLICIT_APP_ALIASES: tuple[tuple[tuple[str, ...], list[str], str], ...] = (
    (
        (
            "selfie",
            "take a photo",
            "take photo",
            "take a picture",
            "take picture",
            "record video",
            "record a video",
        ),
        ["Camera"],
        "com.android.camera2",
    ),
    (
        ("gallery", "my photos", "view photos", "see photos"),
        ["Gallery", "Photos"],
        "com.google.android.apps.photos",
    ),
    (
        ("alarm", "timer", "stopwatch", "wake me up"),
        ["Clock"],
        "com.google.android.deskclock",
    ),
    (
        ("calculator", "calculate"),
        ["Calculator"],
        "com.google.android.calculator",
    ),
    (
        ("my files", "file manager", "downloads", "downloaded file"),
        ["My Files", "Files"],
        "com.google.android.apps.nbu.files",
    ),
    (
        ("contacts", "save a contact", "save contact", "add contact", "add a contact"),
        ["Contacts"],
        "com.google.android.contacts",
    ),
)


def _has_system_setting_keyword(text: str | None) -> bool:
    lower = (text or "").lower()
    if not lower:
        return False
    return any(
        re.search(rf"(^|[^a-z0-9]){re.escape(kw)}([^a-z0-9]|$)", lower)
        for kw in _SYSTEM_SETTING_KEYWORDS
    )


def _match_implicit_device_app(
    candidates: list[str],
    device_apps: list[dict[str, str]] | None,
) -> str | None:
    for triggers, preferred_labels, default_pkg in _IMPLICIT_APP_ALIASES:
        if any(
            re.search(rf"(^|[^a-z0-9]){re.escape(trig)}([^a-z0-9]|$)", cand)
            for cand in candidates
            for trig in triggers
        ):
            if device_apps:
                for pref in preferred_labels:
                    for item in device_apps:
                        lbl = str(item.get("label", "")).strip().lower()
                        pkg = str(item.get("package_name", "")).strip()
                        if lbl == pref.lower() and pkg:
                            return pkg
            return default_pkg
    return None


def _resolve_installed_package(
    app: str | None,
    transcript: str | None = None,
    device_apps: list[dict[str, str]] | None = None,
) -> str | None:
    """Resolve package from priority literal overrides, installed apps, aliases, or Settings."""
    priority = resolve_priority_override_package(app) or resolve_priority_override_package(
        transcript
    )
    if priority is not None:
        return priority
    candidates = [
        strip_leading_correction(c).lower()
        for c in (app, transcript)
        if c and c.strip()
    ]
    if device_apps and candidates:
        sorted_apps = sorted(
            device_apps,
            key=lambda item: len(str(item.get("label", ""))),
            reverse=True,
        )
        for app_item in sorted_apps:
            lbl = str(app_item.get("label", "")).strip().lower()
            pkg = str(
                app_item.get("package_name") or app_item.get("packageName") or ""
            ).strip()
            if len(lbl) < 2 or not pkg:
                continue
            pat = re.compile(rf"(^|[^\w]){re.escape(lbl)}([^\w]|$)")
            if any(cand == lbl or pat.search(cand) for cand in candidates):
                return pkg

    implicit = _match_implicit_device_app(candidates, device_apps)
    if implicit is not None:
        return implicit
    if app:
        known = _app_to_package(app)
        if known is not None:
            return known
    if transcript:
        known_from_text = _app_to_package(transcript)
        if known_from_text is not None:
            return known_from_text
    if any(_has_system_setting_keyword(c) for c in candidates):
        return "com.android.settings"
    return None


def _app_to_package(app: str | None) -> str | None:
    if not app:
        return None
    literal = resolve_literal_package(app)
    if literal is not None:
        return literal
    lower = app.lower()
    if "whatsapp business" in lower or "wa business" in lower:
        return "com.whatsapp.w4b"
    if "whatsapp" in lower or re.search(r"\bwa\b", lower):
        return "com.whatsapp"
    if "youtube music" in lower or "yt music" in lower:
        return "com.google.android.apps.youtube.music"
    if "instagram" in lower or re.search(r"\binsta\b", lower):
        return "com.instagram.android"
    if "threads" in lower:
        return "com.instagram.barcelona"
    if "spotify" in lower:
        return "com.spotify.music"
    if "telegram" in lower:
        return "org.telegram.messenger"
    if "flipkart" in lower:
        return "com.flipkart.android"
    if "amazon" in lower:
        return "in.amazon.mShop.android.shopping"
    if "swiggy" in lower:
        return "in.swiggy.android"
    if "zomato" in lower:
        return "com.application.zomato"
    if re.search(r"\buber\b", lower):
        return "com.ubercab"
    if "rapido" in lower:
        return "com.rapido.passenger"
    if "linkedin" in lower:
        return "com.linkedin.android"
    if "discord" in lower:
        return "com.discord"
    if "reddit" in lower:
        return "com.reddit.frontpage"
    if "notion" in lower:
        return "notion.id"
    if "twitter" in lower or lower.strip() == "x" or re.search(r"\bon x\b|\bin x\b", lower):
        return "com.twitter.android"
    if "setting" in lower:
        return "com.android.settings"
    if "chrome" in lower or "browser" in lower:
        return "com.android.chrome"
    if "youtube" in lower:
        return "com.google.android.youtube"
    if "gmail" in lower or "mail" in lower or "email" in lower:
        return "com.google.android.gm"
    if "map" in lower:
        return "com.google.android.apps.maps"
    if "camera" in lower or "selfie" in lower or "take a photo" in lower:
        return "com.android.camera2"
    if "photo" in lower or "gallery" in lower:
        return "com.google.android.apps.photos"
    if "phone" in lower or "dialer" in lower or "call" in lower:
        return "com.google.android.dialer"
    if re.search(r"\bsms\b", lower) or "messages app" in lower or lower.strip() == "messages":
        return "com.google.android.apps.messaging"
    if "clock" in lower or "alarm" in lower or "timer" in lower or "stopwatch" in lower:
        return "com.google.android.deskclock"
    if "calculator" in lower or "calculate" in lower:
        return "com.google.android.calculator"
    if "my files" in lower or "file manager" in lower:
        return "com.google.android.apps.nbu.files"
    if "contact" in lower:
        return "com.google.android.contacts"
    if "calendar" in lower:
        return "com.google.android.calendar"
    if "play store" in lower or "playstore" in lower:
        return "com.android.vending"
    return None


_DEVICE_SHORTCUT_RULES: tuple[tuple[tuple[str, ...], str], ...] = (
    (("app info", "clear cache", "app permissions", "force stop"), "Apps & App info"),
    (("bluetooth",), "Bluetooth settings"),
    (("wi-fi", "wifi"), "Wi-Fi settings"),
    (("hotspot", "tether"), "Hotspot & tethering"),
    (("airplane", "flight mode"), "Airplane mode settings"),
    (("battery saver", "battery usage"), "Battery settings"),
    (("storage",), "Storage settings"),
    (("location", "gps"), "Location settings"),
    (("accessibility", "talkback"), "Accessibility settings"),
    (("date", "time zone"), "Date & time settings"),
)


def _plan_from_recipe(recipe: dict[str, Any], goal_text: str) -> Plan | None:
    """Build a schema-validated Plan deterministically from a local YAML/JSON recipe."""
    try:
        upgraded = upgrade_legacy_recipe(recipe)
        return Plan(
            plan_id=f"plan_{uuid.uuid4().hex[:12]}",
            recipe_id=str(upgraded.get("recipe_id") or "recipe.local"),
            plan_version=int(upgraded.get("plan_version") or 1),
            goal=goal_text or str(upgraded.get("recipe_id") or "Task"),
            app_package=str(upgraded["app_package"]),
            app_version_range=AppVersionRange.from_legacy(upgraded.get("app_version_range")),
            steps=upgraded["steps"],
            completion_check=upgraded["completion_check"],
            goal_post=upgraded.get("goal_post") or upgraded["completion_check"],
            nav_graph_ref=upgraded.get("nav_graph_ref") or str(upgraded["app_package"]),
        )
    except Exception:
        return None


def _resolve_device_shortcut(
    queries: list[str],
    app_pkg: str | None,
    goal_text: str,
) -> Plan | None:
    """Layer 1: Direct OS Settings / App Info shortcut (zero LLM calls)."""
    if app_pkg not in (None, "com.android.settings"):
        return None
    joined = " ".join(queries).lower()
    if not joined:
        return None
    req_dir = extract_direction(joined)
    for kws, label in _DEVICE_SHORTCUT_RULES:
        if any(
            re.search(rf"(^|[^a-z0-9]){re.escape(kw)}([^a-z0-9]|$)", joined)
            for kw in kws
        ):
            action_tail = f" to turn it {req_dir}" if req_dir in ("on", "off") else ""
            step = StepSpec(
                step_id="l1_settings",
                instruction_key="open_settings_shortcut",
                target_spec=TargetSpec(labels=["Settings"], package="com.android.settings"),
                speech_text=f"Opening {label}{action_tail}.",
                caption_text=f"Open {label}{action_tail}",
                expected_after=PostconditionPackage(package="com.android.settings"),
                assist=AssistSpec(type="OPEN_APP", package="com.android.settings"),
            )
            return Plan(
                plan_id=f"plan_{uuid.uuid4().hex[:12]}",
                recipe_id="device_shortcut.settings",
                plan_version=1,
                goal=goal_text or label,
                app_package="com.android.settings",
                steps=[step],
                completion_check=PostconditionPackage(package="com.android.settings"),
            )
    return None


async def plan_node(state: SessionState) -> dict[str, Any]:
    """
    Generate a validated Plan via 5-layer cascade:
    1. Device shortcuts -> 2. Task Memory + Nav KB -> 3. Sub-task Graph ->
    4. Live Agent / Grounded Plan -> 5. Opt-in Vision Fallback.
    """
    if state.directive is not None:
        return {}

    app_pkg = _resolve_installed_package(
        state.app, state.transcript, state.device_apps
    )
    snap = state.snapshot or {}
    raw_transcript = strip_leading_correction((state.transcript or "").strip())
    raw_goal = state.goal.replace("_", " ").strip() if state.goal else ""
    query_candidates = [q for q in dict.fromkeys([raw_transcript, raw_goal]) if q]
    goal_text = (raw_transcript or raw_goal or "Task").strip()

    # Layer 1: Device shortcuts (zero LLM calls)
    shortcut_plan = _resolve_device_shortcut(query_candidates, app_pkg, goal_text)
    if shortcut_plan is not None:
        return {
            "plan": shortcut_plan.model_dump(),
            "plan_version": shortcut_plan.plan_version,
            "plan_ahead": True,
            "plan_confidence": 1.0,
            "plan_layer": "device_shortcut",
            "live_agent_active": False,
            "high_level_plan": [],
            "current_step": 0,
            "gemini_calls": state.gemini_calls,
        }

    # Layer 1.5: Crawled app map (real controls of the real app; route computed, not guessed)
    if app_pkg is not None and goal_text and has_app_map(app_pkg):
        map_result = await plan_from_app_map(
            package=app_pkg,
            goal=goal_text,
            current_package=snap.get("package"),
        )
        if map_result is not None:
            map_plan, map_conf = map_result
            return {
                "plan": map_plan.model_dump(),
                "plan_version": map_plan.plan_version,
                "plan_ahead": True,
                "plan_confidence": map_conf,
                "plan_layer": "app_map",
                "live_agent_active": False,
                "high_level_plan": [],
                "current_step": 0,
                "nav_destination_id": map_plan.recipe_id,
                "gemini_calls": state.gemini_calls + 1,
            }

    # Layer 2: Task Memory + Nav KB (calibrated thresholds)
    kb_result = None
    kb_score = 0.0
    mem_hit = None
    settings = get_settings()
    if query_candidates:
        try:
            from app.nav.search import normalize_search_lang, search_destinations

            async with get_session_factory()() as db:
                for q_text in query_candidates:
                    mem_hits = await search_task_memory(
                        db,
                        query=q_text,
                        app_package=app_pkg,
                        language=state.prefs.language,
                        oem=state.oem,
                        app_version=state.app_version,
                        top_k=1,
                        fallback_on_rate_limit=True,
                    )
                    if (
                        mem_hits
                        and mem_hits[0].score >= settings.confirm_threshold
                        and (mem_hit is None or mem_hits[0].score > mem_hit.score)
                    ):
                        mem_hit = mem_hits[0]

                    kb_result = await plan_from_nav_kb(
                        db,
                        query=q_text,
                        app_package=app_pkg,
                        from_signature=snap.get("screen_signature"),
                        current_package=snap.get("package"),
                        language=state.prefs.language,
                        oem=state.oem,
                        system_lang=state.ui_locale,
                        min_score=settings.confirm_threshold,
                    )
                    if kb_result is not None:
                        hits = await search_destinations(
                            db,
                            q_text,
                            app_package=app_pkg,
                            language=normalize_search_lang(state.prefs.language, q_text),
                            oem=state.oem,
                            top_k=1,
                            fallback_on_rate_limit=True,
                        )
                        if hits:
                            kb_score = hits[0].score
                        break
        except Exception:
            kb_result = None
            mem_hit = None

    if mem_hit is not None and not is_candidate_compatible(
        transcript=raw_transcript,
        goal=raw_goal,
        candidate_goal=mem_hit.task.goal,
        candidate_package=mem_hit.task.package,
        recipe_id=mem_hit.task.task_id,
    ):
        mem_hit = None

    if kb_result is not None and not is_candidate_compatible(
        transcript=raw_transcript,
        goal=raw_goal,
        candidate_goal=kb_result[0].goal,
        candidate_package=kb_result[0].app_package,
        recipe_id=kb_result[0].recipe_id,
    ):
        kb_result = None

    if mem_hit is not None and (kb_result is None or mem_hit.score >= kb_score):
        mem_plan = task_memory_to_plan(mem_hit, current_package=snap.get("package"))
        return {
            "plan": mem_plan.model_dump(),
            "plan_version": mem_plan.plan_version,
            "plan_ahead": True,
            "plan_confidence": mem_hit.score,
            "plan_layer": "task_memory",
            "live_agent_active": False,
            "high_level_plan": [],
            "current_step": 0,
            "nav_destination_id": mem_hit.task.task_id,
            "gemini_calls": state.gemini_calls,
        }

    if kb_result is not None:
        kb_plan, kb_dest = kb_result
        return {
            "plan": kb_plan.model_dump(),
            "plan_version": kb_plan.plan_version,
            "plan_ahead": True,
            "plan_confidence": kb_score,
            "plan_layer": "nav_kb_auto"
            if kb_score >= settings.auto_plan_threshold
            else "nav_kb_confirm",
            "live_agent_active": False,
            "high_level_plan": [],
            "current_step": 0,
            "nav_destination_id": kb_dest.id,
            "gemini_calls": state.gemini_calls,
        }

    # Layer 3: Sub-task graph planner (FAST LLM over compact <=1.5k token summary)
    # Also enrich live-agent hints from unverified web_seed or universal fallbacks
    # (never Plan-Ahead).
    subtask_hints: list[str] = []
    if app_pkg is not None and goal_text:
        try:
            async with get_session_factory()() as db:
                sg_outcome = await plan_from_subtask_graph(
                    db,
                    package=app_pkg,
                    goal=goal_text,
                    language=state.prefs.language,
                    current_package=snap.get("package"),
                )
                if sg_outcome.plan is not None and is_candidate_compatible(
                    transcript=raw_transcript,
                    goal=raw_goal,
                    candidate_goal=sg_outcome.plan.goal,
                    candidate_package=sg_outcome.plan.app_package,
                    recipe_id=sg_outcome.plan.recipe_id,
                ):
                    return {
                        "plan": sg_outcome.plan.model_dump(),
                        "plan_version": sg_outcome.plan.plan_version,
                        "plan_ahead": True,
                        "plan_confidence": sg_outcome.confidence,
                        "plan_layer": "subtask_graph",
                        "live_agent_active": False,
                        "high_level_plan": [],
                        "current_step": 0,
                        "nav_destination_id": sg_outcome.plan.recipe_id,
                        "gemini_calls": state.gemini_calls + 1,
                    }
                if sg_outcome.high_level_hints:
                    subtask_hints = sg_outcome.high_level_hints
                else:
                    subtask_hints = await get_seed_hints_for_live_agent(
                        db,
                        query=goal_text,
                        app_package=app_pkg,
                        language=state.prefs.language,
                        oem=state.oem,
                    )
        except Exception:
            subtask_hints = []
    if not subtask_hints:
        tile_hints = get_quick_settings_tile_hints(goal_text, oem=state.oem)
        if tile_hints and all(
            is_candidate_compatible(
                transcript=raw_transcript,
                goal=raw_goal,
                candidate_goal=h,
                candidate_package=app_pkg,
            )
            for h in tile_hints
        ):
            subtask_hints = tile_hints
        elif app_pkg == "com.android.settings":
            subtask_hints = get_settings_search_fallback_hints(goal_text)

    keywords = (state.transcript or "").split() + ([state.goal] if state.goal else [])
    recipe = find_recipe(keywords, app_package=app_pkg)
    if recipe is not None and not is_candidate_compatible(
        transcript=raw_transcript,
        goal=raw_goal,
        candidate_goal=str(recipe.get("goal") or recipe.get("recipe_id") or ""),
        candidate_package=str(recipe.get("app_package") or ""),
        recipe_id=str(recipe.get("recipe_id") or ""),
    ):
        recipe = None
    if recipe is None:
        combined_hints = list(state.high_level_plan) or subtask_hints
        if state.snapshot is not None:
            return {
                "live_agent_active": True,
                "plan": None,
                "plan_layer": "live_agent",
                "high_level_plan": combined_hints,
                "grounding_source_urls": list(state.grounding_source_urls),
                "gemini_calls": state.gemini_calls,
            }

        grounded_steps = combined_hints
        grounded_urls = list(state.grounding_source_urls)
        gemini_calls = state.gemini_calls
        if not grounded_steps:
            grounded_steps, grounded_urls = await fetch_grounded_high_level_plan(
                goal_text,
                state.app,
                state.prefs.language,
                transcript=raw_transcript,
            )
            if grounded_steps or grounded_urls:
                gemini_calls += 1

        if grounded_steps:
            speech_txt, cap_txt = build_grounded_confirm_speech(
                goal_text, len(grounded_steps), state.prefs.language
            )
            return {
                "phase": "confirming",
                "live_agent_active": True,
                "plan": None,
                "plan_layer": "live_agent",
                "high_level_plan": grounded_steps,
                "grounding_source_urls": grounded_urls,
                "gemini_calls": gemini_calls,
                "directive": ConfirmIntentDirective(
                    speech_text=speech_txt,
                    caption_text=cap_txt,
                    chips=build_grounded_confirm_chips(state.prefs.language),
                ).model_dump(),
            }

        # When the target app/Settings package is known and no recipe/LLM plan came back,
        # start live screen mode right away instead of burning a second timeout call.
        goal_text = (state.goal or state.transcript or "").strip()
        if state.current_step == 0 and app_pkg is not None and goal_text:
            target_label = state.app or (
                "Settings" if app_pkg == "com.android.settings" else "the app"
            )
            dynamic_steps = [
                f"Open {target_label}",
                f"Look for {goal_text}",
            ]
            speech_txt, cap_txt = build_grounded_confirm_speech(
                goal_text, len(dynamic_steps), state.prefs.language
            )
            return {
                "phase": "confirming",
                "live_agent_active": True,
                "plan": None,
                "high_level_plan": dynamic_steps,
                "gemini_calls": gemini_calls,
                "directive": ConfirmIntentDirective(
                    speech_text=speech_txt,
                    caption_text=cap_txt,
                    chips=build_grounded_confirm_chips(state.prefs.language),
                ).model_dump(),
            }

    prompt = (
        f"Create a step-by-step Plan JSON for the user's task.\n"
        f"Goal: {state.goal or state.transcript}\n"
        f"App package: {app_pkg or 'unknown'}\n"
        f"Current screen snapshot: {state.snapshot}\n"
        f"Recipe prior (if any, live screen wins): {recipe}\n"
        f"Return valid Plan JSON."
    )

    raw = await call_groq_structured(
        prompt,
        Plan.model_json_schema(),
        timeout_seconds=settings.llm_plan_timeout_seconds,
        tier="reasoning",
        reasoning_effort="medium",
        system_prefix=SYSTEM_PROMPT_V1,
        schema_name="plan",
    )
    gemini_calls = state.gemini_calls + 1

    if raw is None:
        if recipe is not None:
            fallback_plan = _plan_from_recipe(recipe, goal_text)
            if fallback_plan is not None:
                return {
                    "plan": fallback_plan.model_dump(),
                    "plan_version": fallback_plan.plan_version,
                    "plan_ahead": True,
                    "plan_layer": "recipe_fallback",
                    "live_agent_active": False,
                    "high_level_plan": [],
                    "current_step": 0,
                    "gemini_calls": gemini_calls,
                }
        # If target app/Settings is known before opening, enter live screen mode immediately
        # so the live agent reads the actual UI once opened instead of failing blind.
        goal_text = (state.goal or state.transcript or "").strip()
        if (
            state.current_step == 0
            and not state.plan
            and state.snapshot is None
            and app_pkg is not None
            and goal_text
        ):
            target_label = state.app or (
                "Settings" if app_pkg == "com.android.settings" else "the app"
            )
            dynamic_steps = [
                f"Open {target_label}",
                f"Look for {goal_text}",
            ]
            speech_txt, cap_txt = build_grounded_confirm_speech(
                goal_text, len(dynamic_steps), state.prefs.language
            )
            return {
                "phase": "confirming",
                "live_agent_active": True,
                "high_level_plan": dynamic_steps,
                "gemini_calls": gemini_calls,
                "directive": ConfirmIntentDirective(
                    speech_text=speech_txt,
                    caption_text=cap_txt,
                    chips=build_grounded_confirm_chips(state.prefs.language),
                ).model_dump(),
            }

        # Timeout / invalid JSON fallback (H3/H4) — preserve state
        return {
            "gemini_calls": gemini_calls,
            "directive": SpeakDirective(
                speech_text=(
                    "Mannikkavum, ippo plan panna mudiyala. "
                    "Konjam kalichu muyarchi pannunga."
                ),
                caption_text="Sorry, I couldn't plan that right now. Please try again.",
            ).model_dump(),
        }

    try:
        plan = Plan.model_validate(raw)
        if not plan.plan_id:
            plan.plan_id = f"plan_{uuid.uuid4().hex[:12]}"
    except Exception:
        if recipe is not None:
            fallback_plan = _plan_from_recipe(recipe, goal_text)
            if fallback_plan is not None:
                return {
                    "plan": fallback_plan.model_dump(),
                    "plan_version": fallback_plan.plan_version,
                    "plan_ahead": True,
                    "plan_layer": "recipe_fallback",
                    "live_agent_active": False,
                    "high_level_plan": [],
                    "current_step": 0,
                    "gemini_calls": gemini_calls,
                }
        return {
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Idha sariya purinjikala. Konjam theliva sollunga.",
                caption_text="I didn't quite catch that. Could you rephrase?",
                chips=["Open Settings", "Help with an app"],
            ).model_dump(),
        }

    return {
        "plan": plan.model_dump(),
        "plan_version": plan.plan_version,
        "current_step": 0,
        "gemini_calls": gemini_calls,
    }


def _readable_goal(intent_goal: str | None, plan_goal: str) -> str:
    """User-facing goal: the intent's goal ('increase font size'), never a menu breadcrumb."""
    goal = (intent_goal or "").replace("_", " ").strip()
    if not goal or ">" in goal:
        if ">" in plan_goal:
            # Breadcrumb ("WhatsApp > Settings > Chats > Font size"): its last item is a noun.
            return f"change the {plan_goal.split('>')[-1].strip().lower()}"
        goal = plan_goal.strip()
    goal = goal.rstrip(" ?.!")
    for prefix in ("how to ", "how do i ", "how can i "):
        if goal.lower().startswith(prefix):
            goal = goal[len(prefix):]
    return goal[:1].lower() + goal[1:] if goal else "do this"


def _app_display_name(app: str | None, plan: Plan) -> str:
    if app:
        return app
    pkg = plan.app_package or ""
    return {"com.whatsapp": "WhatsApp", "com.android.settings": "Settings"}.get(
        pkg, pkg.rsplit(".", 1)[-1].title()
    )


def _natural_confirm_text(lang: str, goal: str, app: str, steps: int) -> str:
    """A warm one-line confirmation: what we'll do, where, and how long it takes."""
    in_app = "" if app.lower() in goal.lower() or not app else f" in {app}"
    if lang == "ta":
        return f"சரி, {app}-ல் இதைச் செய்ய உதவுகிறேன்: {goal}. {steps} எளிய படிகள் மட்டுமே."
    if lang == "hi":
        return f"ठीक है, मैं {app} में यह करने में मदद करूँगा: {goal}। बस {steps} आसान कदम।"
    return f"Sure, I'll help you {goal}{in_app}. It takes {steps} quick steps."


async def confirm_node(state: SessionState) -> dict[str, Any]:
    """
    Emit CONFIRM_INTENT for tasks with >= 2 steps when echo_enabled=True.
    Skip echo for single-step tasks or when echo_enabled=False.
    """
    if state.directive is not None or state.plan is None:
        return {}

    plan = Plan.model_validate(state.plan)
    should_echo = state.prefs.echo_enabled and len(plan.steps) >= 2

    if should_echo:
        # Intent echo <= 15 words, single active language
        lang = state.prefs.language
        echo_caption = _natural_confirm_text(
            lang, _readable_goal(state.goal, plan.goal), _app_display_name(state.app, plan), len(plan.steps)
        )
        echo_speech = echo_caption
        chips = {
            "ta": ["ஆம்", "இல்லை"],
            "hi": ["हाँ", "नहीं"],
            "ta_mixed": ["Aama", "Illa"],
        }.get(lang, ["Yes", "No"])
        return {
            "phase": "confirming",
            "directive": ConfirmIntentDirective(
                speech_text=echo_speech,
                caption_text=echo_caption,
                chips=chips,
            ).model_dump(),
        }

    # Skip echo -> guide first step immediately
    step = plan.steps[0]
    if step.assist and step.assist.type == "OPEN_APP":
        return {
            "phase": "guiding",
            "directive": ProposeActionDirective(
                action_type="OPEN_APP",
                package=step.assist.package,
                speech_text=step.speech_text,
                caption_text=step.caption_text,
            ).model_dump(),
        }

    snap_id = (state.snapshot or {}).get("snapshot_id", "snap_0")
    return {
        "phase": "guiding",
        "directive": GuideStepDirective(
            snapshot_id=snap_id,
            step_id=step.step_id,
            step_index=1,
            step_total=len(plan.steps),
            target_id=None,
            speech_text=step.speech_text,
            caption_text=step.caption_text,
            plan_version=plan.plan_version,
        ).model_dump(),
    }
