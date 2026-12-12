#!/usr/bin/env python3
"""Minimal MCP stdio adapter for the sketch debug server (M5).

The game must be running with -Dsablestopnow.sketchMcp=true.
This process only proxies JSON-RPC tool calls to the loopback HTTP API;
it never touches the game process directly.

Environment:
    SKETCH_MCP_URL    default http://127.0.0.1:38765
    SKETCH_MCP_TOKEN  default read from run/sablestopnow/sketch-mcp.token
"""

from __future__ import annotations

import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

DEFAULT_URL = "http://127.0.0.1:38765"
TOKEN_FILE = Path("run") / "sablestopnow" / "sketch-mcp.token"
PROTOCOL_VERSION = "2024-11-05"


def token() -> str:
    value = os.environ.get("SKETCH_MCP_TOKEN", "").strip()
    if value:
        return value
    if TOKEN_FILE.exists():
        return TOKEN_FILE.read_text(encoding="utf-8").strip()
    raise RuntimeError(f"token not found: {TOKEN_FILE}")


def http(method: str, path: str, body: dict | None = None) -> dict:
    url = os.environ.get("SKETCH_MCP_URL", DEFAULT_URL).rstrip("/") + path
    data = None
    headers = {"Authorization": f"Bearer {token()}"}
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    # Loopback only: never let an HTTP proxy intercept the debug channel.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(req, timeout=15) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            return json.loads(raw)
        except json.JSONDecodeError:
            return {"ok": False, "error": f"HTTP {exc.code}: {raw}"}
    except urllib.error.URLError as exc:
        return {"ok": False, "error": f"cannot reach {url}: {exc}"}


TOOLS = [
    {
        "name": "sketch_state",
        "description": "Read the current sketch editing state, variables, entities, constraints and solver status.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "sketch_list",
        "description": "List sketches in the current dimension.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "sketch_get",
        "description": "Read one sketch by UUID.",
        "inputSchema": {
            "type": "object",
            "properties": {"uuid": {"type": "string"}},
            "required": ["uuid"],
        },
    },
    {
        "name": "sketch_set_tool",
        "description": "Switch the sketch tool. One of SELECT/LINE/RECTANGLE/CIRCLE/ARC/BEZIER/TEXT/DIMENSION.",
        "inputSchema": {
            "type": "object",
            "properties": {"tool": {"type": "string"}},
            "required": ["tool"],
        },
    },
    {
        "name": "sketch_select",
        "description": "Select an entity by index.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "entity": {"type": "integer"},
                "additive": {"type": "boolean"},
            },
            "required": ["entity"],
        },
    },
    {
        "name": "sketch_click",
        "description": "Click at a sketch-plane uv position.",
        "inputSchema": {
            "type": "object",
            "properties": {"u": {"type": "number"}, "v": {"type": "number"}},
            "required": ["u", "v"],
        },
    },
    {
        "name": "sketch_drag_start",
        "description": "Start dragging an entity at a uv grab point.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "entity": {"type": "integer"},
                "u": {"type": "number"},
                "v": {"type": "number"},
            },
            "required": ["entity", "u", "v"],
        },
    },
    {
        "name": "sketch_drag_move",
        "description": "Move the active sketch drag to a uv position.",
        "inputSchema": {
            "type": "object",
            "properties": {"u": {"type": "number"}, "v": {"type": "number"}},
            "required": ["u", "v"],
        },
    },
    {
        "name": "sketch_drag_end",
        "description": "Finish the active sketch drag.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "sketch_set_variable",
        "description": "Set one sketch variable value.",
        "inputSchema": {
            "type": "object",
            "properties": {"index": {"type": "integer"}, "value": {"type": "number"}},
            "required": ["index", "value"],
        },
    },
    {
        "name": "sketch_add_constraint",
        "description": "Add a constraint (kind/value/operands).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "kind": {"type": "integer"},
                "value": {"type": "number"},
                "operands": {"type": "array", "items": {"type": "integer"}},
            },
            "required": ["kind", "operands"],
        },
    },
    {
        "name": "sketch_remove_constraint",
        "description": "Remove a constraint by index.",
        "inputSchema": {
            "type": "object",
            "properties": {"index": {"type": "integer"}},
            "required": ["index"],
        },
    },
    {
        "name": "sketch_set_constraint",
        "description": "Set the constant value of an existing dimension constraint.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "index": {"type": "integer"},
                "value": {"type": "number"},
            },
            "required": ["index", "value"],
        },
    },
    {
        "name": "sketch_solve",
        "description": "Solve the current sketch.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "sketch_undo",
        "description": "Undo one sketch action.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "sketch_redo",
        "description": "Redo one sketch action.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "sketch_save",
        "description": "Send the current sketch to the server now.",
        "inputSchema": {"type": "object", "properties": {}},
    },
    {
        "name": "sketch_finish",
        "description": "Finish editing and save the sketch.",
        "inputSchema": {"type": "object", "properties": {}},
    },
]


def call_tool(name: str, args: dict) -> dict:
    if name == "sketch_state":
        return http("GET", "/v1/state")
    if name == "sketch_list":
        return http("GET", "/v1/sketches")
    if name == "sketch_get":
        return http("GET", f"/v1/sketch/{args['uuid']}")
    if name == "sketch_set_tool":
        return http("POST", "/v1/tool", {"tool": args["tool"]})
    if name == "sketch_select":
        return http("POST", "/v1/select", {
            "entity": args["entity"], "additive": bool(args.get("additive", False)),
        })
    if name == "sketch_click":
        return http("POST", "/v1/click", {"uv": {"u": args["u"], "v": args["v"]}})
    if name == "sketch_drag_start":
        return http("POST", "/v1/drag/start", {
            "entity": args["entity"], "u": args["u"], "v": args["v"],
        })
    if name == "sketch_drag_move":
        return http("POST", "/v1/drag/move", {"u": args["u"], "v": args["v"]})
    if name == "sketch_drag_end":
        return http("POST", "/v1/drag/end", {})
    if name == "sketch_set_variable":
        return http("POST", "/v1/variable", {
            "index": args["index"], "value": args["value"],
        })
    if name == "sketch_add_constraint":
        return http("POST", "/v1/constraint/add", {
            "kind": args["kind"], "value": float(args.get("value", 0.0)),
            "operands": args["operands"],
        })
    if name == "sketch_remove_constraint":
        return http("POST", "/v1/constraint/remove", {"index": args["index"]})
    if name == "sketch_set_constraint":
        return http("POST", "/v1/constraint/set", {
            "index": args["index"], "value": args["value"],
        })
    if name == "sketch_solve":
        return http("POST", "/v1/solve", {})
    if name == "sketch_undo":
        return http("POST", "/v1/undo", {})
    if name == "sketch_redo":
        return http("POST", "/v1/redo", {})
    if name == "sketch_save":
        return http("POST", "/v1/save", {})
    if name == "sketch_finish":
        return http("POST", "/v1/finish", {})
    return {"ok": False, "error": f"unknown tool {name}"}


def reply(request_id, result=None, error=None) -> None:
    payload = {"jsonrpc": "2.0", "id": request_id}
    if error is not None:
        payload["error"] = error
    else:
        payload["result"] = result
    sys.stdout.write(json.dumps(payload, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def handle(message: dict) -> None:
    method = message.get("method")
    request_id = message.get("id")
    if method == "initialize":
        reply(request_id, {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "sablestopnow-sketch", "version": "1.0"},
        })
        return
    if method == "notifications/initialized":
        return
    if method == "tools/list":
        reply(request_id, {"tools": TOOLS})
        return
    if method == "tools/call":
        params = message.get("params", {})
        name = params.get("name", "")
        args = params.get("arguments", {}) or {}
        try:
            result = call_tool(name, args)
        except Exception as exc:  # noqa: BLE001 - must return a JSON-RPC error, not crash
            reply(request_id, error={"code": -32000, "message": str(exc)})
            return
        text = json.dumps(result, ensure_ascii=False, indent=2)
        reply(request_id, {
            "content": [{"type": "text", "text": text}],
            "isError": not bool(result.get("ok", False)),
        })
        return
    if request_id is not None:
        reply(request_id, error={"code": -32601, "message": f"method not found: {method}"})


def main() -> int:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except json.JSONDecodeError:
            continue
        if isinstance(message, dict):
            handle(message)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
