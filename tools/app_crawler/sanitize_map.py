"""
Removes personal content and crawl noise from an app map produced by crawl_app.py.

Drops pages reached through content (starred messages, events, channels, keypad digits,
"Back" re-visits, help articles, linked-device rows) and controls whose label is user content
(phone numbers, URLs, "Start audio call with <name>", reactions, follow buttons, status text).

Usage:
  python -I tools/app_crawler/sanitize_map.py backend/app/nav/app_maps/com.whatsapp.json
"""
from __future__ import annotations

import json
import re
import sys

DROP_PATH_SEGMENTS = re.compile(
    r"^(back|navigate up|close|learn more|starred|events|explore|keypad|enlarge photo|"
    r"see all|follow|android.*|windows.*|end-to-end encrypted|cse-f.*)$",
    re.IGNORECASE,
)
DROP_CONTROL = re.compile(
    r"(https?://|\+\d[\d ]{6,}|start (audio|video) call with|react with|^reaction$|^follow|"
    r"^following$|^forward|^you$|song on repeat|^\d$|^\d,|^star$|^pound$|"
    r"filter, |minimise call|drag handle|these chats stay)",
    re.IGNORECASE,
)
# On these list pages the middle region is people/groups: keep only navigation controls there.
LIST_PAGES_KEEP = {"calls": {"call", "schedule", "keypad"}}


def _keep_page(path: list[str]) -> bool:
    return not any(DROP_PATH_SEGMENTS.match(seg.split(",")[0].strip()) for seg in path)


def sanitize(data: dict) -> dict:
    pages = {pid: p for pid, p in data["pages"].items() if _keep_page(p.get("path", []))}
    for p in pages.values():
        title = (p.get("path") or ["home"])[-1].split(",")[0].strip().lower()
        controls = [c for c in p["controls"] if not DROP_CONTROL.search(c["label"])]
        keep = LIST_PAGES_KEEP.get(title)
        if keep is not None:
            controls = [
                c for c in controls
                if not str(c.get("region", "")).startswith("middle") or c["label"].lower() in keep
            ]
        p["controls"] = controls
    labels_by_page = {pid: {c["label"] for c in p["controls"]} for pid, p in pages.items()}
    edges = [
        e for e in data["edges"]
        if e["from"] in pages and e["to"] in pages and e["label"] in labels_by_page[e["from"]]
    ]
    targets = {e["to"] for e in edges} | {"home"}
    pages = {pid: p for pid, p in pages.items() if pid in targets}
    edges = [e for e in edges if e["from"] in pages and e["to"] in pages]
    for p in pages.values():
        for c in p["controls"]:
            if "leads_to" in c and c["leads_to"] not in pages:
                del c["leads_to"]
    out = {**data, "pages": pages, "edges": edges}
    if data.get("package") == "com.whatsapp":
        out.setdefault("app_label", "WhatsApp")
    return out


def main() -> None:
    path = sys.argv[1]
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    clean = sanitize(data)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(clean, f, ensure_ascii=False, indent=1)
    print("pages", len(clean["pages"]), "edges", len(clean["edges"]))


if __name__ == "__main__":
    main()
