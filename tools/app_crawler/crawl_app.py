"""
Read-only app navigation crawler (ADB + uiautomator).

Explores an Android app breadth-first from its home screen and records, per page, the
tappable controls (label, resource-id suffix, region) and which page each control leads to.
Output is an "app map" JSON consumed by the backend planner (backend/app/nav/app_maps/).

Safety:
  * Never taps switches/checkboxes, text inputs, or controls whose label matches DENY words
    (calls, delete, block, logout, payments, send, ...).
  * Never taps list rows that look like personal content (chat/contact rows) and never records
    their text: only control labels are stored.

Usage:
  python -I tools/app_crawler/crawl_app.py com.whatsapp backend/app/nav/app_maps/com.whatsapp.json
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from collections import deque
from dataclasses import dataclass, field

ADB = os.environ.get("ADB", "adb")
DUMP_REMOTE = "/sdcard/_crawl_ui.xml"
MAX_DEPTH = int(os.environ.get("CRAWL_DEPTH", "3"))
MAX_PAGES = int(os.environ.get("CRAWL_MAX_PAGES", "90"))
SETTLE_S = float(os.environ.get("CRAWL_SETTLE", "1.3"))

DENY_WORDS = re.compile(
    r"\b(call|video|voice|delete|clear|block|report|log ?out|sign ?out|exit|leave|"
    r"pay|payments?|send|transfer|change number|deactivate|uninstall|reset|disconnect|unlink|"
    r"camera|record|share|invite|export|backup|archive|mute|forward|buy|subscribe|"
    r"verify|request|remove|new|add|create|contacts?|link a device|scan|qr|read all|mark|schedule|unread|pin|star|lock|edit|select)\b",
    re.IGNORECASE,
)
# Navigation-only labels that look denied but are safe destinations.
ALLOW_EXACT = {"calls", "privacy", "notifications", "storage and data", "chats", "account",
               "linked devices", "settings", "help", "app language", "accessibility",
               "favourites", "lists", "avatar", "updates", "communities", "starred",
               "help and feedback", "channels", "more options", "chat history"}
PERSONAL_ID = re.compile(r"(row|contact|picker|msg_|profile_info|status|message|mention|"
                         r"search_src|photo|name|date|thumb)", re.I)


def adb(*args: str, timeout: float = 25) -> str:
    res = subprocess.run([ADB, *args], capture_output=True, text=True, timeout=timeout,
                         encoding="utf-8", errors="replace",
                         env={**os.environ, "MSYS_NO_PATHCONV": "1"})
    return res.stdout


@dataclass
class Control:
    label: str
    rid: str
    cls: str
    bounds: tuple[int, int, int, int]
    region: str
    checkable: bool
    editable: bool
    selected: bool


@dataclass
class Page:
    page_id: str
    title: str
    path: list[str]
    controls: list[dict] = field(default_factory=list)


def _bounds(s: str) -> tuple[int, int, int, int]:
    n = [int(x) for x in re.findall(r"\d+", s)]
    return (n[0], n[1], n[2], n[3]) if len(n) == 4 else (0, 0, 0, 0)


def _subtree_text(node: ET.Element) -> str:
    parts: list[str] = []
    for n in node.iter("node"):
        t = (n.get("text") or n.get("content-desc") or "").strip()
        if t and t not in parts:
            parts.append(t)
    return parts[0] if parts else ""


def dump(pkg: str, screen: tuple[int, int]) -> list[Control] | None:
    adb("shell", "uiautomator", "dump", DUMP_REMOTE)
    xml = adb("shell", "cat", DUMP_REMOTE)
    if "<hierarchy" not in xml:
        return None
    root = ET.fromstring(xml[xml.index("<hierarchy"):])
    w, h = screen
    out: list[Control] = []
    for n in root.iter("node"):
        if n.get("package") != pkg:
            continue
        clickable = n.get("clickable") == "true"
        selected = n.get("selected") == "true" and n.get("class", "").endswith("FrameLayout")
        if not (clickable or selected):
            continue
        label = (n.get("content-desc") or n.get("text") or "").strip() or _subtree_text(n)
        label = re.sub(r"\s+", " ", label)[:80]
        if not label:
            continue
        b = _bounds(n.get("bounds", ""))
        cy = (b[1] + b[3]) / 2 / max(h, 1)
        cx = (b[0] + b[2]) / 2 / max(w, 1)
        region = ("top" if cy < 0.15 else "bottom" if cy > 0.85 else "middle") + "_" + (
            "left" if cx < 0.33 else "right" if cx > 0.66 else "center")
        out.append(Control(
            label=label,
            rid=(n.get("resource-id") or "").split("/")[-1],
            cls=(n.get("class") or "").split(".")[-1],
            bounds=b,
            region=region,
            checkable=n.get("checkable") == "true",
            editable="EditText" in (n.get("class") or ""),
            selected=selected,
        ))
    return out


def is_personal(c: Control) -> bool:
    return bool(PERSONAL_ID.search(c.rid)) and not c.rid.startswith("navigation_bar")


def signature(controls: list[Control]) -> str:
    return "|".join(sorted({c.label.lower() for c in controls if not is_personal(c)}))[:600]


def looks_like_person_row(c: Control, screen_w: int = 1080) -> bool:
    """Full-width list rows in the middle of the screen are content (people/chats), not navigation."""
    width = c.bounds[2] - c.bounds[0]
    return width >= 0.8 * screen_w and c.region.startswith("middle") and c.cls in (
        "LinearLayout", "RelativeLayout", "FrameLayout", "ViewGroup")


def safe_to_tap(c: Control) -> bool:
    low = c.label.lower().split(",")[0].strip()
    if c.checkable or c.editable or is_personal(c):
        return False
    if low in ALLOW_EXACT:
        return True
    return not DENY_WORDS.search(c.label)


def tap(c: Control) -> None:
    x = (c.bounds[0] + c.bounds[2]) // 2
    y = (c.bounds[1] + c.bounds[3]) // 2
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(SETTLE_S)


HOME_MARKERS = [m.strip().lower() for m in os.environ.get("CRAWL_HOME_MARKERS", "chats,calls").split(",")]


def _at_home(controls: list[Control] | None) -> bool:
    if not controls:
        return False
    heads = {c.label.lower().split(",")[0].strip() for c in controls}
    return all(m in heads for m in HOME_MARKERS)


def go_home(pkg: str, home_activity: str, screen: tuple[int, int] = (1080, 2340)) -> None:
    """Return to the app's home with Back presses (no force-stop: keeps App Lock unlocked)."""
    for _ in range(8):
        controls = dump(pkg, screen)
        if _at_home(controls):
            first_tab = next((c for c in controls or [] if c.label.lower().startswith(HOME_MARKERS[0])), None)
            if first_tab is not None and not first_tab.selected:
                tap(first_tab)
            return
        if not controls:
            adb("shell", "am", "start", "-n", f"{pkg}/{home_activity}")
            time.sleep(SETTLE_S + 0.5)
            continue
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.8)
    raise RuntimeError("could not return to app home (is the app locked?)")


def find(controls: list[Control], label: str) -> Control | None:
    for c in controls:
        if c.label == label:
            return c
    head = label.lower().split(",")[0]
    for c in controls:
        if c.label.lower().split(",")[0] == head:
            return c
    return None


def replay(pkg: str, home_activity: str, path: list[str],
           screen: tuple[int, int]) -> list[Control] | None:
    go_home(pkg, home_activity, screen)
    controls = dump(pkg, screen)
    for lbl in path:
        if controls is None:
            return None
        c = find(controls, lbl)
        if c is None:
            return None
        tap(c)
        controls = dump(pkg, screen)
    return controls


SKIP_LABELS = re.compile(r"(filter|search|assistant|meta ai|ask meta)", re.IGNORECASE)
REPLAY_RETRIES = 2
RETRY_WAIT_S = 6.0


def _to_map(pkg: str, home_activity: str, screen: tuple[int, int], pages: dict[str, Page]) -> dict:
    edges: list[dict] = []
    path_to_id = {tuple(p.path): p.page_id for p in pages.values()}
    for p in pages.values():
        for ctrl in p.controls:
            child = path_to_id.get((*p.path, ctrl["label"]))
            if child:
                ctrl["leads_to"] = child
                edges.append({"from": p.page_id, "label": ctrl["label"], "to": child})
    return {
        "package": pkg,
        "home_activity": home_activity,
        "screen": list(screen),
        "crawled_at": time.strftime("%Y-%m-%d"),
        "pages": {pid: {"title": p.title, "path": p.path, "controls": p.controls}
                  for pid, p in pages.items()},
        "edges": edges,
    }


def _save(out: str, data: dict) -> None:
    os.makedirs(os.path.dirname(out), exist_ok=True)
    tmp = out + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
    for _ in range(5):
        try:
            os.replace(tmp, out)
            return
        except PermissionError:  # Windows: file watched by the dev server / indexer
            time.sleep(0.4)
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)


def _replay_with_retry(pkg: str, home_activity: str, path: list[str],
                       screen: tuple[int, int]) -> list[Control] | None:
    for attempt in range(REPLAY_RETRIES + 1):
        try:
            return replay(pkg, home_activity, path, screen)
        except RuntimeError as exc:
            print("home_unreachable", attempt, exc, flush=True)
            time.sleep(RETRY_WAIT_S)
    raise RuntimeError("app home unreachable; stopping crawl")


def crawl(pkg: str, home_activity: str, out: str) -> dict:
    """BFS crawl; saves the map after every page so an interruption keeps progress."""
    size = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))
    screen = (int(size[-1][0]), int(size[-1][1])) if size else (1080, 2340)
    pages: dict[str, Page] = {}
    sig_to_id: dict[str, str] = {}
    home_labels: set[str] = set()
    queue: deque[tuple[list[str], int]] = deque([([], 0)])

    while queue and len(pages) < MAX_PAGES:
        path, depth = queue.popleft()
        try:
            controls = _replay_with_retry(pkg, home_activity, path, screen)
        except RuntimeError as exc:
            print("stopped:", exc, flush=True)
            break
        if controls is None:
            print("replay_failed", path, flush=True)
            continue
        sig = signature(controls)
        if sig in sig_to_id:
            continue
        pid = "home" if not path else f"p{len(pages)}"
        page = Page(page_id=pid, title=path[-1] if path else "Home", path=path)
        pages[pid] = page
        sig_to_id[sig] = pid
        print(f"page {pid} depth={depth} path={path} controls={len(controls)}", flush=True)
        if not path:
            home_labels = {x.label.split(",")[0].strip().lower() for x in controls}

        for c in controls:
            if is_personal(c) or (path and looks_like_person_row(c, screen[0])):
                continue
            page.controls.append({
                "label": c.label, "rid": c.rid, "class": c.cls, "region": c.region,
                "toggle": c.checkable, "selected": c.selected,
            })
        _save(out, _to_map(pkg, home_activity, screen, pages))
        if depth >= MAX_DEPTH:
            continue
        seen: set[str] = set()
        for c in controls:
            head = c.label.split(",")[0].strip().lower()
            if (not safe_to_tap(c) or c.label in seen or c.selected or SKIP_LABELS.search(c.label)
                    or (path and looks_like_person_row(c, screen[0]))):
                continue
            # Controls repeated from home (tabs, toolbar) lead to pages already explored from home.
            if path and head in home_labels:
                continue
            seen.add(c.label)
            queue.append(([*path, c.label], depth + 1))

    data = _to_map(pkg, home_activity, screen, pages)
    _save(out, data)
    return data


def main() -> None:
    pkg = sys.argv[1]
    out = sys.argv[2]
    home = sys.argv[3] if len(sys.argv) > 3 else ".home.ui.HomeActivity"
    data = crawl(pkg, home, out)
    print("wrote", out, "pages", len(data["pages"]), "edges", len(data["edges"]))


if __name__ == "__main__":
    main()
