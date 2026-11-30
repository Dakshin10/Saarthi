"""
Post-pass for crawl_app.py: discover the page behind a "pick one" list row (e.g. a chat).

Opens the first personal list row on the home page, records ONLY top-bar controls of the page
it opens (e.g. voice/video call icons) - never row text or message content - and adds it to
the map as page "<page_id>" reached from home through a runtime "list_item" edge.

Usage:
  python -I tools/app_crawler/probe_rows.py com.whatsapp backend/app/nav/app_maps/com.whatsapp.json chat
"""
from __future__ import annotations

import json
import os
import sys

sys.path.insert(0, os.path.dirname(__file__))
import crawl_app as c  # noqa: E402

ROW_MIN_WIDTH_FRAC = 0.8
ROW_TOP_FRAC = 0.2


def main() -> None:
    pkg, out, page_id = sys.argv[1], sys.argv[2], sys.argv[3]
    home = sys.argv[4] if len(sys.argv) > 4 else ".home.ui.HomeActivity"
    with open(out, encoding="utf-8") as f:
        data = json.load(f)
    w, h = data.get("screen", [1080, 2340])
    controls = c.replay(pkg, home, [], (w, h)) or []
    rows = [
        x for x in controls
        if c.is_personal(x)
        and (x.bounds[2] - x.bounds[0]) >= w * ROW_MIN_WIDTH_FRAC
        and x.bounds[1] >= h * ROW_TOP_FRAC
        and x.region.startswith("middle")
    ]
    if not rows:
        raise SystemExit("no list row found on home")
    row = min(rows, key=lambda x: x.bounds[1])
    c.tap(row)
    opened = c.dump(pkg, (w, h)) or []
    top = [
        {"label": x.label, "rid": x.rid, "class": x.cls, "region": x.region,
         "toggle": x.checkable, "selected": False}
        for x in opened
        if x.region.startswith("top") and not c.is_personal(x)
    ]
    c.adb("shell", "input", "keyevent", "KEYCODE_BACK")
    data["pages"][page_id] = {"title": page_id.title(), "path": ["<list item>"], "controls": top}
    data["edges"] = [e for e in data["edges"] if e.get("to") != page_id]
    data["edges"].append({"from": "home", "label": "", "to": page_id, "runtime": "list_item"})
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
    print("added page", page_id, [t["label"] for t in top])


if __name__ == "__main__":
    main()
