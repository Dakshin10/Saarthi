"""Per-app navigation graph loading and Dijkstra path-finding (Phase 1)."""
from __future__ import annotations

import heapq
import json
from dataclasses import dataclass, field
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import (
    NavAction,
    NavApp,
    NavDescriptions,
    NavDestination,
    NavEdge,
    NavEdgeStatus,
    NavElement,
    NavGraphEdge,
    NavGraphNode,
    NavGraphSubset,
    NavScreen,
    NavSource,
    ScreenSpec,
    StepAction,
    TargetSpec,
    WindowKind,
)
from app.core.config import get_settings
from app.db.models import NavAppRow, NavDestinationRow, NavEdgeRow, NavScreenRow
from app.nav.fingerprint import compute_fuzzy_fingerprint, jaccard_similarity


@dataclass
class NavPathStep:
    step_index: int
    action: str
    target: NavElement
    from_signature: str
    to_signature: str | None
    caption: str
    speech_text: str | None = None
    is_terminal_control: bool = False


@dataclass
class NavPathResult:
    app: NavApp
    destination: NavDestination
    from_signature: str
    edges: list[NavEdge]
    target_control: NavElement | None
    total_cost: float
    steps: list[NavPathStep] = field(default_factory=list)


@dataclass
class AppNavGraph:
    app: NavApp
    app_id: int
    screens: dict[str, NavScreen]
    edges_by_from: dict[str, list[NavEdge]]
    destinations: dict[str, NavDestination]
    screen_fuzzy_fps: dict[str, str] = field(default_factory=dict)

    def match_screen(
        self,
        screen_signature: str | None,
        elements: list[Any],
        threshold: float | None = None,
    ) -> str | None:
        """Match exact screen_signature first, then fuzzy Jaccard >= threshold."""
        if screen_signature and screen_signature in self.screens:
            return screen_signature
        thresh = (
            threshold if threshold is not None else get_settings().fuzzy_fingerprint_threshold
        )
        snap_fp = compute_fuzzy_fingerprint(elements)
        best_sig: str | None = None
        best_score = 0.0
        for sig, stored_fp in self.screen_fuzzy_fps.items():
            if not stored_fp:
                continue
            score = jaccard_similarity(snap_fp, stored_fp)
            if score >= thresh and score > best_score:
                best_score = score
                best_sig = sig
        return best_sig

    def default_entry_signature(self) -> str | None:
        recipe_entry = f"recipe:{self.app.package}:entry"
        if recipe_entry in self.screens:
            return recipe_entry
        if self.screens:
            # Ignore toolbar back/up edges when identifying root entry screens
            forward_targets = {
                e.to_signature
                for edge_list in self.edges_by_from.values()
                for e in edge_list
                if (e.target.content_desc or "").strip().lower()
                not in {"navigate up", "back", "collapse"}
            }
            root_candidates = [sig for sig in self.screens if sig not in forward_targets]
            if root_candidates:
                return max(
                    root_candidates,
                    key=lambda sig: len(self.edges_by_from.get(sig, ())),
                )
            return max(
                self.screens.keys(),
                key=lambda sig: len(self.edges_by_from.get(sig, ())),
            )
        return None


def edge_cost(edge: NavEdge) -> float:
    """
    Compute traversal cost for Dijkstra:
      cost = 1 + low verified_count penalty + fail_count penalty.
    Edges with higher verified_count cost slightly less than unverified edges;
    failing edges carry a large penalty.
    """
    verified_penalty = 1.0 / max(edge.verified_count, 1)
    fail_penalty = 2.0 * edge.fail_count
    return 1.0 + verified_penalty + fail_penalty


def _row_to_app(row: NavAppRow) -> NavApp:
    return NavApp(
        package=row.package,
        display_name=row.display_name,
        version_range=row.version_range,
        oem=row.oem,
        system_lang=row.system_lang,
    )


def _describe_element(el: NavElement) -> str:
    if el.text.en:
        return el.text.en
    if el.text.ta:
        return el.text.ta
    if el.text.hi:
        return el.text.hi
    if el.content_desc:
        return el.content_desc
    if el.resource_id:
        return el.resource_id
    return el.class_name or "control"


async def resolve_nav_app(
    db: AsyncSession,
    package: str,
    *,
    version_range: str | None = None,
    oem: str | None = None,
    system_lang: str | None = None,
    destination_id: str | None = None,
) -> NavAppRow | None:
    """Resolve the best matching NavAppRow for package + optional key constraints."""
    stmt = select(NavAppRow).where(NavAppRow.package == package)
    if destination_id is not None:
        stmt = stmt.join(NavDestinationRow, NavDestinationRow.app_id == NavAppRow.id).where(
            NavDestinationRow.id == destination_id
        )
    if version_range and version_range != "*":
        stmt = stmt.where(NavAppRow.version_range == version_range)
    if oem:
        stmt = stmt.where(NavAppRow.oem == oem)
    if system_lang:
        stmt = stmt.where(NavAppRow.system_lang == system_lang)
    res = await db.execute(stmt.order_by(NavAppRow.id.asc()))
    rows = list(res.scalars().all())
    if rows:
        return rows[0]

    # Relaxed lookup if caller requested wildcard or a specific oem/lang missed
    fallback_stmt = select(NavAppRow).where(NavAppRow.package == package)
    if destination_id is not None:
        fallback_stmt = fallback_stmt.join(
            NavDestinationRow, NavDestinationRow.app_id == NavAppRow.id
        ).where(NavDestinationRow.id == destination_id)
    res_pkg = await db.execute(fallback_stmt.order_by(NavAppRow.id.asc()))
    fallback_rows = list(res_pkg.scalars().all())
    return fallback_rows[0] if fallback_rows else None


async def load_app_graph(
    db: AsyncSession,
    package: str,
    *,
    version_range: str | None = None,
    oem: str | None = None,
    system_lang: str | None = None,
    destination_id: str | None = None,
) -> AppNavGraph | None:
    """Load screens, edges, and destinations for one keyed app into memory."""
    app_row = await resolve_nav_app(
        db,
        package,
        version_range=version_range,
        oem=oem,
        system_lang=system_lang,
        destination_id=destination_id,
    )
    if app_row is None:
        return None
    app = _row_to_app(app_row)

    scr_res = await db.execute(
        select(NavScreenRow)
        .where(NavScreenRow.app_id == app_row.id)
        .order_by(NavScreenRow.id.asc())
    )
    screens: dict[str, NavScreen] = {}
    screen_fuzzy_fps: dict[str, str] = {}
    for sr in scr_res.scalars().all():
        if sr.fuzzy_fingerprint:
            screen_fuzzy_fps[sr.signature] = sr.fuzzy_fingerprint
        screens[sr.signature] = NavScreen(
            signature=sr.signature,
            app=app,
            breadcrumb=sr.breadcrumb,
            window_class=sr.window_class,
            is_sensitive=sr.is_sensitive,
            first_seen=sr.first_seen.isoformat() if sr.first_seen else None,
            last_verified=sr.last_verified.isoformat() if sr.last_verified else None,
            source=NavSource(sr.source),
            elements=[],
        )

    edge_res = await db.execute(select(NavEdgeRow).where(NavEdgeRow.app_id == app_row.id))
    edges_by_from: dict[str, list[NavEdge]] = {}
    for er in edge_res.scalars().all():
        if er.status == NavEdgeStatus.seed.value or er.source == NavSource.web_seed.value:
            continue
        edge = NavEdge(
            app=app,
            from_signature=er.from_signature,
            to_signature=er.to_signature,
            target=NavElement.model_validate_json(er.target_json),
            action=NavAction(er.action),
            source=NavSource(er.source),
            verified_count=er.verified_count,
            fail_count=er.fail_count,
            last_verified=er.last_verified.isoformat() if er.last_verified else None,
            status=NavEdgeStatus(er.status),
            step_caption=er.step_caption,
            speech_text=er.speech_text,
            locale_independent=bool(getattr(er, "locale_independent", False)),
        )
        edges_by_from.setdefault(edge.from_signature, []).append(edge)

    dest_res = await db.execute(
        select(NavDestinationRow).where(NavDestinationRow.app_id == app_row.id)
    )
    destinations: dict[str, NavDestination] = {}
    for dr in dest_res.scalars().all():
        target_ctrl = (
            NavElement.model_validate_json(dr.target_control_json)
            if dr.target_control_json
            else None
        )
        descs = NavDescriptions.model_validate(json.loads(dr.descriptions_json))
        destinations[dr.id] = NavDestination(
            id=dr.id,
            app=app,
            screen_signature=dr.screen_signature,
            target_control=target_ctrl,
            breadcrumb=dr.breadcrumb,
            descriptions=descs,
            sensitive=dr.sensitive,
            source=NavSource(dr.source),
            needs_review=dr.needs_review,
        )

    return AppNavGraph(
        app=app,
        app_id=app_row.id,
        screens=screens,
        edges_by_from=edges_by_from,
        destinations=destinations,
        screen_fuzzy_fps=screen_fuzzy_fps,
    )


def dijkstra_path(
    graph: AppNavGraph,
    from_signature: str,
    destination_id: str,
) -> NavPathResult | None:
    """
    Find lowest-cost path from `from_signature` to `destination_id` in `graph`.
    Skips edges with status == 'stale'. Appends destination.target_control as the
    terminal step if present.
    """
    dest = graph.destinations.get(destination_id)
    if dest is None:
        return None
    target_sig = dest.screen_signature

    dist: dict[str, float] = {from_signature: 0.0}
    prev: dict[str, tuple[str, NavEdge]] = {}
    counter = 0
    heap: list[tuple[float, int, str]] = [(0.0, counter, from_signature)]

    while heap:
        cur_cost, _, cur_sig = heapq.heappop(heap)
        if cur_cost > dist.get(cur_sig, float("inf")):
            continue
        if cur_sig == target_sig:
            break
        for edge in graph.edges_by_from.get(cur_sig, ()):
            if edge.status in (NavEdgeStatus.stale, NavEdgeStatus.seed):
                continue
            cand_cost = cur_cost + edge_cost(edge)
            if cand_cost < dist.get(edge.to_signature, float("inf")):
                dist[edge.to_signature] = cand_cost
                prev[edge.to_signature] = (cur_sig, edge)
                counter += 1
                heapq.heappush(heap, (cand_cost, counter, edge.to_signature))

    if target_sig not in dist:
        return None

    edges: list[NavEdge] = []
    cursor = target_sig
    while cursor != from_signature:
        parent_sig, edge = prev[cursor]
        edges.append(edge)
        cursor = parent_sig
    edges.reverse()

    steps: list[NavPathStep] = []
    for idx, e in enumerate(edges, start=1):
        steps.append(
            NavPathStep(
                step_index=idx,
                action=e.action.value,
                target=e.target,
                from_signature=e.from_signature,
                to_signature=e.to_signature,
                caption=e.step_caption or _describe_element(e.target),
                speech_text=e.speech_text,
                is_terminal_control=False,
            )
        )
    if dest.target_control is not None:
        steps.append(
            NavPathStep(
                step_index=len(steps) + 1,
                action="click",
                target=dest.target_control,
                from_signature=target_sig,
                to_signature=None,
                caption=_describe_element(dest.target_control),
                speech_text=None,
                is_terminal_control=True,
            )
        )

    return NavPathResult(
        app=graph.app,
        destination=dest,
        from_signature=from_signature,
        edges=edges,
        target_control=dest.target_control,
        total_cost=dist[target_sig],
        steps=steps,
    )


async def find_path(
    db: AsyncSession,
    *,
    package: str,
    destination_id: str,
    from_signature: str | None = None,
    elements: list[Any] | None = None,
    version_range: str | None = None,
    oem: str | None = None,
    system_lang: str | None = None,
) -> NavPathResult | None:
    """Load app graph from DB and solve shortest path with Dijkstra (with fuzzy start match)."""
    graph = await load_app_graph(
        db,
        package,
        version_range=version_range,
        oem=oem,
        system_lang=system_lang,
        destination_id=destination_id,
    )
    if graph is None:
        return None
    matched_start = (
        graph.match_screen(from_signature, elements or [])
        if (from_signature or elements)
        else None
    )
    start_sig = matched_start or from_signature or graph.default_entry_signature()
    if start_sig is None:
        return None
    return dijkstra_path(graph, start_sig, destination_id)


async def build_nav_graph_subset(
    db: AsyncSession,
    *,
    package: str,
    version_range: str | None = None,
    oem: str | None = None,
    system_lang: str | None = None,
) -> NavGraphSubset | None:
    """Export an app's screens and active edges as a compact NavGraphSubset for local rerouting."""
    graph = await load_app_graph(
        db,
        package,
        version_range=version_range,
        oem=oem,
        system_lang=system_lang,
    )
    if graph is None:
        return None

    terminal_sigs = {d.screen_signature for d in graph.destinations.values()}
    nodes: list[NavGraphNode] = []
    for sig, scr in graph.screens.items():
        fp = (
            graph.screen_fuzzy_fps.get(sig, "").split(",")
            if graph.screen_fuzzy_fps.get(sig)
            else []
        )
        title_candidates = [scr.breadcrumb.rsplit(">", 1)[-1].strip()] if scr.breadcrumb else []
        nodes.append(
            NavGraphNode(
                signature=sig,
                screen_spec=ScreenSpec(
                    package=package,
                    window_kind=WindowKind.APPLICATION,
                    activity_hint=scr.window_class,
                    title_any=title_candidates,
                    fingerprint=[tok for tok in fp if tok],
                ),
                breadcrumb=scr.breadcrumb,
                is_terminal=sig in terminal_sigs,
            )
        )

    edges: list[NavGraphEdge] = []
    for edge_list in graph.edges_by_from.values():
        for e in edge_list:
            if e.status in (NavEdgeStatus.stale, NavEdgeStatus.seed):
                continue
            labels = [
                lbl
                for lbl in (
                    e.target.text.en,
                    e.target.text.ta,
                    e.target.text.hi,
                    e.target.content_desc,
                )
                if lbl and lbl.strip()
            ]
            hints = [e.target.resource_id] if e.target.resource_id else []
            instr: dict[str, str] = {}
            if e.step_caption:
                instr["en"] = e.step_caption
            elif labels:
                instr["en"] = f"Tap {labels[0]}"
            edges.append(
                NavGraphEdge(
                    from_signature=e.from_signature,
                    to_signature=e.to_signature,
                    target=TargetSpec(
                        labels=labels,
                        text_any=labels,
                        view_id_hints=hints,
                        resource_id=e.target.resource_id,
                        package=package,
                    ),
                    action=(
                        StepAction.LONG_PRESS
                        if e.action == NavAction.long_click
                        else StepAction.TAP
                    ),
                    instructions=instr,
                    cost=edge_cost(e),
                )
            )

    return NavGraphSubset(
        package=graph.app.package,
        version_range=graph.app.version_range,
        nodes=nodes,
        edges=edges,
    )
