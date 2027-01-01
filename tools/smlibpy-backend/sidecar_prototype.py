"""Test-only sidecar prototype for the proposed intermediate layer.

This is NOT production code and is not loaded by the mod.  It exists to prove
that the proposed boundary can be crossed in practice:

* stdio stays a clean protocol stream even if native code writes to stdout;
* requests carry model-space coordinates while the kernel works in a local
  canonical frame (recentering is required at ~2e7 coordinates);
* handles are session-scoped and can be rebuilt after a server restart;
* bulk geometry (tessellation) can be returned as JSON arrays with face ids;
* failures come back as typed errors without killing the client.

Protocol: one JSON object per line, one response per line.  The first request is
``{"op":"hello"}``.  See README.md.
"""

from __future__ import annotations

import json
import math
import os
import sys
import time
import traceback

import smlibpy
from smlibpy import (
    Circle,
    ModelingError,
    Rectangle,
)
from smlibpy.mesh import face_meshes

# Keep the protocol on a duplicated descriptor and send every C-level stdout
# write to stderr.  This is the failure mode a naive sidecar gets wrong: one
# stray native printf corrupts the next frame.
_PROTO_FD = os.dup(1)
os.dup2(2, 1)
_PROTO = os.fdopen(_PROTO_FD, "w", encoding="utf-8", newline="\n", buffering=1)
sys.stdout = sys.stderr

VERSION = smlibpy.__version__
PROTOCOL = 1
BODIES: dict[str, dict] = {}
NEXT_HANDLE = 0


class BadRequest(Exception):
    pass


def _require(payload: dict, *names: str):
    for name in names:
        if name not in payload:
            raise BadRequest(f"missing field: {name}")


def _num(payload: dict, name: str, *, positive: bool = False) -> float:
    _require(payload, name)
    try:
        value = float(payload[name])
    except (TypeError, ValueError) as exc:
        raise BadRequest(f"{name} must be a number") from exc
    if not math.isfinite(value) or (positive and value <= 0.0):
        raise BadRequest(f"{name} must be a finite{' positive' if positive else ''} number")
    return value


def _origin(payload: dict) -> tuple[float, float, float]:
    raw = payload.get("origin", (0.0, 0.0, 0.0))
    if not isinstance(raw, (list, tuple)) or len(raw) != 3:
        raise BadRequest("origin must be [x, y, z]")
    vals = tuple(float(v) for v in raw)
    if not all(math.isfinite(v) for v in vals):
        raise BadRequest("origin must be finite")
    return vals  # type: ignore[return-value]


def _shift(v: smlibpy.Vector, origin) -> list[float]:
    return [float(v.x) + origin[0], float(v.y) + origin[1], float(v.z) + origin[2]]


def _body(handle: str) -> dict:
    body = BODIES.get(handle)
    if body is None:
        raise UnknownHandle(handle)
    return body


class UnknownHandle(Exception):
    pass


def _store(part, origin) -> str:
    global NEXT_HANDLE
    NEXT_HANDLE += 1
    handle = f"h{NEXT_HANDLE}"
    BODIES[handle] = {"part": part, "origin": origin}
    return handle


def _summary(handle: str) -> dict:
    body = _body(handle)
    part = body["part"]
    origin = body["origin"]
    box = part.bbox()
    return {
        "handle": handle,
        "valid": bool(part.is_valid()),
        "volume": float(part.volume),
        "faces": len(part.faces()),
        "edges": len(part.edges()),
        "vertices": len(part.vertices()),
        "solids": len(part.solids()),
        "bbox": [
            float(box.min.x) + origin[0], float(box.min.y) + origin[1], float(box.min.z) + origin[2],
            float(box.max.x) + origin[0], float(box.max.y) + origin[1], float(box.max.z) + origin[2],
        ],
    }


def _make_plate_hole(width: float, height: float, depth: float, radius: float):
    plate = Rectangle(width, height).extrude(depth)
    if radius > 0.0:
        # Extend the cutter beyond both faces so the call exercises a
        # through-hole rather than a coincident-face special case.
        plate = plate - Circle(radius).translate(0, 0, -1).extrude(depth + 2)
    return plate


def op_hello(payload: dict) -> dict:
    return {
        "protocol": PROTOCOL,
        "backend": "smlibpy",
        "version": VERSION,
        "python": sys.version.split()[0],
        "capabilities": [
            "extrude", "revolve", "boolean", "fillet", "transform",
            "tessellate", "topology", "measure", "serialize", "raycast",
        ],
        "features": ["concave_fillet", "multi_solid_boolean", "nurbs_faces"],
    }


def op_create_plate_hole(payload: dict) -> dict:
    width = _num(payload, "width", positive=True)
    height = _num(payload, "height", positive=True)
    depth = _num(payload, "depth", positive=True)
    radius = _num(payload, "radius")
    if radius < 0.0:
        raise BadRequest("radius must be >= 0")
    origin = _origin(payload)
    part = _make_plate_hole(width, height, depth, radius)
    if not part.is_valid():
        raise ModelingError("plate-hole construction returned an invalid body")
    handle = _store(part, origin)
    return _summary(handle)


def op_fillet_top_rim(payload: dict) -> dict:
    _require(payload, "handle")
    handle = str(payload["handle"])
    body = _body(handle)
    part = body["part"]
    origin = body["origin"]
    radius = _num(payload, "radius", positive=True)
    circles = [e for e in part.edges().circles()
               if abs(float(e.arc_center.z)) >= 0.0]
    if not circles:
        raise ModelingError("no circular rim found on the body")
    # The plate-hole body's hole rims are the two circles.  The cutter was
    # built at z < 0, so the top rim is the one with the larger arc_center.z.
    rim = max(circles, key=lambda e: float(e.arc_center.z))
    rounded = part.fillet(rim, radius)
    if not rounded.is_valid():
        raise ModelingError("fillet returned an invalid body")
    new_handle = _store(rounded, origin)
    return _summary(new_handle)


def op_tessellate(payload: dict) -> dict:
    _require(payload, "handle")
    handle = str(payload["handle"])
    body = _body(handle)
    part = body["part"]
    origin = body["origin"]
    tolerance = _num(payload, "tolerance", positive=True)
    angle = _num(payload, "angle", positive=True)
    include_normals = bool(payload.get("normals", True))

    timings = {}
    t0 = time.perf_counter()
    meshes = face_meshes(part, tolerance, angle)
    t1 = time.perf_counter()
    positions: list[float] = []
    indices: list[int] = []
    face_ids: list[int] = []
    normals: list[float] = []
    vertex_base = 0
    for face_index, mesh in enumerate(meshes):
        vertex_count = len(mesh.vertices)
        for v in mesh.vertices:
            positions.extend((float(v[0]) + origin[0], float(v[1]) + origin[1],
                              float(v[2]) + origin[2]))
        for tri in mesh.triangles:
            indices.extend((int(tri[0]) + vertex_base, int(tri[1]) + vertex_base,
                            int(tri[2]) + vertex_base))
            face_ids.append(face_index)
        if include_normals:
            if mesh.normals is None:
                normals = []
                include_normals = False
            else:
                normals.extend(float(x) for x in mesh.normals.reshape(-1))
        vertex_base += vertex_count
    t2 = time.perf_counter()
    return {
        "handle": handle,
        "tolerance": tolerance,
        "angle": angle,
        "faces": len(meshes),
        "triangle_count": len(indices) // 3,
        "vertex_count": vertex_base,
        "positions": positions,
        "indices": indices,
        "face_ids": face_ids,
        "normals": normals if include_normals else None,
        "ms_tessellate": (t1 - t0) * 1000.0,
        "ms_pack": (t2 - t1) * 1000.0,
    }


def op_topology(payload: dict) -> dict:
    _require(payload, "handle")
    handle = str(payload["handle"])
    body = _body(handle)
    part = body["part"]
    origin = body["origin"]
    faces = []
    for fi, face in enumerate(part.faces()):
        item = {
            "id": fi,
            "type": face.geom_type,
            "area": float(face.area),
            "center": _shift(face.interior_point(), origin),
            "outer_edges": len(face.outer_wire().edges()),
            "inner_wires": len(face.inner_wires()),
            "planar": bool(face.is_planar),
        }
        if face.geom_type == "plane":
            item["normal"] = [float(v) for v in face.normal_at().to_tuple()]
        if face.geom_type in ("cylinder", "cone", "sphere", "torus"):
            axis = face.axis
            item["axis_origin"] = _shift(axis.origin, origin)
            item["axis_direction"] = [float(v) for v in axis.direction.to_tuple()]
            if hasattr(face, "radius"):
                item["radius"] = float(face.radius)
        faces.append(item)
    edges = []
    for ei, edge in enumerate(part.edges()):
        item = {
            "id": ei,
            "type": edge.geom_type,
            "length": float(edge.length),
            "convexity": edge.convexity,
            "start": _shift(edge.start, origin),
            "end": _shift(edge.end, origin),
        }
        if edge.geom_type == "circle":
            item["arc_center"] = _shift(edge.arc_center, origin)
            item["radius"] = float(edge.radius)
        edges.append(item)
    return {
        "handle": handle,
        "faces": faces,
        "edges": edges,
        "vertex_count": len(part.vertices()),
        "solid_count": len(part.solids()),
        "edge_count": len(edges),
    }


def _handle(payload: dict) -> str:
    _require(payload, "handle")
    return str(payload["handle"])


def dispatch(payload: dict) -> dict:
    op = payload.get("op")
    if op == "hello":
        return op_hello(payload)
    if op == "create_plate_hole":
        return op_create_plate_hole(payload)
    if op == "fillet_top_rim":
        return op_fillet_top_rim(payload)
    if op == "tessellate":
        return op_tessellate(payload)
    if op == "topology":
        return op_topology(payload)
    if op == "measure":
        handle = _handle(payload)
        summary = _summary(handle)
        return {"handle": handle, "volume": summary["volume"], "bbox": summary["bbox"],
                "faces": summary["faces"]}
    if op == "release":
        handle = _handle(payload)
        _body(handle)
        del BODIES[handle]
        return {"released": handle}
    if op == "ping":
        return {"pong": True}
    if op == "stdout_noise":
        # Test that noise written to fd 1 / Python stdout cannot corrupt the
        # protocol: both are redirected to stderr by the prototype startup.
        print("python stdout noise")
        os.write(1, b"native fd1 noise\n")
        return {"noise_was_isolated": True}
    if op == "shutdown":
        return {"shutdown": True}
    raise BadRequest(f"unknown op: {op!r}")


def error_payload(exc: BaseException) -> dict:
    if isinstance(exc, UnknownHandle):
        code, type_name = "UNKNOWN_HANDLE", type(exc).__name__
    elif isinstance(exc, ModelingError):
        code, type_name = "MODELING_ERROR", type(exc).__name__
    elif isinstance(exc, BadRequest):
        code, type_name = "BAD_REQUEST", type(exc).__name__
    else:
        code, type_name = "INTERNAL", type(exc).__name__
    obj = {
        "ok": False,
        "error": {
            "code": code,
            "type": type_name,
            "message": str(exc),
        },
    }
    if code == "INTERNAL":
        obj["error"]["trace"] = traceback.format_exc(limit=4)
    return obj


def main() -> int:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        request_id = None
        shutdown = False
        try:
            payload = json.loads(line)
            if not isinstance(payload, dict):
                raise BadRequest("request must be a JSON object")
            request_id = payload.get("id")
            result = dispatch(payload)
            response = {"id": request_id, "ok": True}
            response.update(result)
            shutdown = payload.get("op") == "shutdown"
        except BaseException as exc:  # noqa: BLE001 - the sidecar must stay alive
            response = {"id": request_id}
            response.update(error_payload(exc))
        _PROTO.write(json.dumps(response, separators=(",", ":"), ensure_ascii=True) + "\n")
        _PROTO.flush()
        if shutdown:
            break
    try:
        _PROTO.close()
    except Exception:
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
