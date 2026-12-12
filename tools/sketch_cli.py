#!/usr/bin/env python3
"""Sketch debug CLI (M5).

Talks to the in-game loopback HTTP server started with
    -Dsablestopnow.sketchMcp=true

The token is read from run/sablestopnow/sketch-mcp.token by default.
No third-party packages: standard library only.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path


DEFAULT_URL = "http://127.0.0.1:38765"
TOKEN_FILE = Path("run") / "sablestopnow" / "sketch-mcp.token"
SNAPSHOT_FILE = Path("run") / "sablestopnow" / "sketch-state.json"


def read_token(explicit: str | None) -> str:
    if explicit:
        return explicit.strip()
    env = os.environ.get("SKETCH_MCP_TOKEN")
    if env:
        return env.strip()
    if TOKEN_FILE.exists():
        return TOKEN_FILE.read_text(encoding="utf-8").strip()
    raise SystemExit(f"token not found: {TOKEN_FILE} (start the game with -Dsablestopnow.sketchMcp=true)")


def request(url: str, token: str, method: str, path: str, body: dict | None) -> dict:
    data = None
    headers = {"Authorization": f"Bearer {token}"}
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    req = urllib.request.Request(url.rstrip("/") + path, data=data, headers=headers, method=method)
    # Loopback only: never let an HTTP proxy intercept the debug channel.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(req, timeout=10) as resp:
            raw = resp.read().decode("utf-8")
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            payload = json.loads(raw)
        except json.JSONDecodeError:
            payload = {"ok": False, "error": f"HTTP {exc.code}: {raw}"}
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        raise SystemExit(1)
    except urllib.error.URLError as exc:
        raise SystemExit(f"cannot reach {url}: {exc}")
    try:
        return json.loads(raw)
    except json.JSONDecodeError:
        raise SystemExit(f"non-JSON response: {raw}")


def print_snapshot() -> None:
    if not SNAPSHOT_FILE.exists():
        raise SystemExit(f"snapshot not found: {SNAPSHOT_FILE}")
    payload = json.loads(SNAPSHOT_FILE.read_text(encoding="utf-8"))
    payload["stale"] = True
    payload["snapshotFile"] = str(SNAPSHOT_FILE)
    payload["snapshotMtime"] = SNAPSHOT_FILE.stat().st_mtime
    print(json.dumps(payload, ensure_ascii=False, indent=2))


def main() -> int:
    parser = argparse.ArgumentParser(description="Sketch debug CLI")
    parser.add_argument("--url", default=os.environ.get("SKETCH_MCP_URL", DEFAULT_URL))
    parser.add_argument("--token", default=None)
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("state")
    sub.add_parser("sketches")
    sub.add_parser("snapshot")
    sub.add_parser("solve")
    sub.add_parser("undo")
    sub.add_parser("redo")
    sub.add_parser("save")
    sub.add_parser("finish")
    sub.add_parser("cancel")

    p = sub.add_parser("sketch")
    p.add_argument("uuid")

    p = sub.add_parser("tool")
    p.add_argument("tool")

    p = sub.add_parser("select")
    p.add_argument("entity", type=int)
    p.add_argument("--additive", action="store_true")

    p = sub.add_parser("click")
    p.add_argument("u", type=float)
    p.add_argument("v", type=float)

    p = sub.add_parser("var")
    p.add_argument("index", type=int)
    p.add_argument("value", type=float)

    p = sub.add_parser("constraint-add")
    p.add_argument("kind", type=int)
    p.add_argument("value", type=float)
    p.add_argument("operands", nargs="+", type=int)

    p = sub.add_parser("constraint-remove")
    p.add_argument("index", type=int)

    p = sub.add_parser("constraint-set")
    p.add_argument("index", type=int)
    p.add_argument("value", type=float)

    p = sub.add_parser("drag-start")
    p.add_argument("entity", type=int)
    p.add_argument("u", type=float)
    p.add_argument("v", type=float)

    p = sub.add_parser("drag-move")
    p.add_argument("u", type=float)
    p.add_argument("v", type=float)

    sub.add_parser("drag-end")

    args = parser.parse_args()
    if args.command == "snapshot":
        print_snapshot()
        return 0

    token = read_token(args.token)
    url = args.url
    get_paths = {
        "state": "/v1/state",
        "sketches": "/v1/sketches",
    }
    if args.command in get_paths:
        payload = request(url, token, "GET", get_paths[args.command], None)
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        return 0

    if args.command == "sketch":
        payload = request(url, token, "GET", f"/v1/sketch/{args.uuid}", None)
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        return 0

    if args.command == "tool":
        body = {"tool": args.tool}
        path = "/v1/tool"
    elif args.command == "select":
        body = {"entity": args.entity, "additive": args.additive}
        path = "/v1/select"
    elif args.command == "click":
        body = {"uv": {"u": args.u, "v": args.v}}
        path = "/v1/click"
    elif args.command == "var":
        body = {"index": args.index, "value": args.value}
        path = "/v1/variable"
    elif args.command == "constraint-add":
        body = {"kind": args.kind, "value": args.value, "operands": args.operands}
        path = "/v1/constraint/add"
    elif args.command == "constraint-remove":
        body = {"index": args.index}
        path = "/v1/constraint/remove"
    elif args.command == "constraint-set":
        body = {"index": args.index, "value": args.value}
        path = "/v1/constraint/set"
    elif args.command == "drag-start":
        body = {"entity": args.entity, "u": args.u, "v": args.v}
        path = "/v1/drag/start"
    elif args.command == "drag-move":
        body = {"u": args.u, "v": args.v}
        path = "/v1/drag/move"
    elif args.command == "drag-end":
        body = {}
        path = "/v1/drag/end"
    else:
        body = {}
        path = f"/v1/{args.command}"

    payload = request(url, token, "POST", path, body)
    print(json.dumps(payload, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
