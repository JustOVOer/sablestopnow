#!/usr/bin/env python3
"""Test-only slow SMLib sidecar: answers hello, then hangs on all geometry ops.

Used by tools/SmlibTimeoutCheck.java to verify SmlibKernelClient kills the sidecar
after a request timeout. Never packaged into the player runtime.
"""
import json
import sys
import time


def respond(obj):
    sys.stdout.write(json.dumps(obj) + "\n")
    sys.stdout.flush()


for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    try:
        req = json.loads(line)
    except Exception:
        continue
    req_id = req.get("id")
    op = req.get("op")
    if op == "hello":
        respond({
            "id": req_id,
            "ok": True,
            "result": {
                "backend": "smlibpy",
                "protocol": 1,
                "version": "0.6.2",
                "python": sys.version,
            },
        })
    elif op == "shutdown":
        respond({"id": req_id, "ok": True, "result": {}})
        break
    else:
        time.sleep(60.0)
        respond({"id": req_id, "ok": True, "result": {}})
