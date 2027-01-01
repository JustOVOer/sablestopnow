"""SMLibPy geometry sidecar (S3 production candidate).

Protocol: one JSON object per line on stdin/stdout.  Every request has an
``id`` and ``op``; every response has the same ``id``, ``ok`` and either a
``result`` object or a structured ``error``.  stdout is isolated before any
library import so native/Python prints cannot corrupt the protocol stream.

All coordinates crossing this boundary are in model space (blocks).  Each
handle keeps its B-rep in a canonical local frame plus an origin offset; the
kernel never sees the ~2e7 model origin during modeling.
"""

from __future__ import annotations

import json
import math
import os
import sys
import time
import traceback

# Keep the protocol on a descriptor duplicated before redirecting fd 1 and
# before importing native libraries, so import-time prints cannot corrupt it.
_PROTO_FD = os.dup(1)
os.dup2(2, 1)
_PROTO = os.fdopen(_PROTO_FD, "w", encoding="utf-8", newline="\n", buffering=1)
sys.stdout = sys.stderr

try:
    import smlibpy
    from smlibpy import (
        Axis,
        Bezier,
        CenterArc,
        Circle,
        KernelError,
        Line,
        ModelingError,
        Plane,
        Wire,
        make_face,
    )
    from smlibpy.mesh import face_meshes
except Exception as _import_error:  # pragma: no cover - reported over protocol
    _IMPORT_ERROR = _import_error
    smlibpy = None  # type: ignore[assignment]
else:
    _IMPORT_ERROR = None

PROTOCOL = 1
REQUIRED_SMLIBPY = "0.6.2"
SUPPORTED_PYTHON = ((3, 10), (3, 15))

BODIES: dict[int, dict] = {}
NEXT_HANDLE = 0
HANDSHAKEN = False
MESH_CACHE: dict[tuple, dict] = {}


class SidecarError(Exception):
    def __init__(self, code: str, message: str, *, hint: str | None = None,
                 retryable: bool = False, details: dict | None = None) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.hint = hint
        self.retryable = retryable
        self.details = details or {}


class BadRequest(SidecarError):
    def __init__(self, message: str) -> None:
        super().__init__("BAD_REQUEST", message)


class UnknownHandle(SidecarError):
    def __init__(self, handle) -> None:
        super().__init__("UNKNOWN_HANDLE", f"unknown handle: {handle!r}")


def _finite(value, name: str) -> float:
    try:
        out = float(value)
    except (TypeError, ValueError) as exc:
        raise BadRequest(f"{name} must be a number") from exc
    if not math.isfinite(out):
        raise BadRequest(f"{name} must be finite")
    return out


def _num(payload: dict, name: str, *, positive: bool = False,
         nonnegative: bool = False) -> float:
    if name not in payload:
        raise BadRequest(f"missing field: {name}")
    out = _finite(payload[name], name)
    if positive and out <= 0.0:
        raise BadRequest(f"{name} must be > 0")
    if nonnegative and out < 0.0:
        raise BadRequest(f"{name} must be >= 0")
    return out


def _vec(value, name: str, n: int) -> tuple[float, ...]:
    if not isinstance(value, (list, tuple)) or len(value) != n:
        raise BadRequest(f"{name} must be a {n}-element array")
    return tuple(_finite(v, name) for v in value)  # type: ignore[return-value]


def _vec3(value, name: str) -> tuple[float, float, float]:
    return _vec(value, name, 3)  # type: ignore[return-value]


def _add(a, b):
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])


def _sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def _mul(a, k: float):
    return (a[0] * k, a[1] * k, a[2] * k)


def _dot(a, b) -> float:
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def _length(a) -> float:
    return math.sqrt(_dot(a, a))


def _shift(v, origin) -> list[float]:
    return [float(v.x) + origin[0], float(v.y) + origin[1], float(v.z) + origin[2]]


def _to_tuple(v) -> tuple[float, float, float]:
    return (float(v.x), float(v.y), float(v.z))


def _body(handle) -> dict:
    if not isinstance(handle, int) or isinstance(handle, bool):
        if isinstance(handle, str) and handle.isdigit():
            handle = int(handle)
        else:
            raise UnknownHandle(handle)
    body = BODIES.get(handle)
    if body is None:
        raise UnknownHandle(handle)
    return body


def _store(part, origin) -> int:
    global NEXT_HANDLE
    if not part.is_valid():
        raise SidecarError("INVALID_RESULT", "new body is invalid")
    if len(part.faces()) == 0:
        raise SidecarError("EMPTY_RESULT", "new body has no faces")
    NEXT_HANDLE += 1
    handle = NEXT_HANDLE
    BODIES[handle] = {"part": part, "origin": origin}
    return handle


def _summary(handle: int) -> dict:
    body = _body(handle)
    part = body["part"]
    origin = body["origin"]
    box = part.bbox()
    return {
        "handle": handle,
        "valid": bool(part.is_valid()),
        "volume": float(part.volume),
        "area": float(part.area),
        "faces": len(part.faces()),
        "edges": len(part.edges()),
        "vertices": len(part.vertices()),
        "solids": len(part.solids()),
        "bbox": [
            float(box.min.x) + origin[0], float(box.min.y) + origin[1],
            float(box.min.z) + origin[2], float(box.max.x) + origin[0],
            float(box.max.y) + origin[1], float(box.max.z) + origin[2],
        ],
    }


def _check_handshake() -> None:
    if not HANDSHAKEN:
        raise SidecarError("BAD_REQUEST", "call hello before geometry operations")


def _check_result(part, op: str) -> None:
    if len(part.faces()) == 0:
        raise SidecarError("EMPTY_RESULT", f"{op} produced a body with no faces")
    if not part.is_valid():
        raise SidecarError("INVALID_RESULT", f"{op} produced an invalid body")


def _curve_edge(curve: dict):
    if not isinstance(curve, dict):
        raise SidecarError("INVALID_PROFILE", "curve must be an object")
    kind = curve.get("type")
    try:
        if kind == "line":
            return Line(_vec(curve["a"], "a", 2), _vec(curve["b"], "b", 2))
        if kind == "circle":
            center = _vec(curve["center"], "center", 2)
            radius = _num(curve, "radius", positive=True)
            return CenterArc(center, radius, 0.0, 360.0)
        if kind == "arc":
            center = _vec(curve["center"], "center", 2)
            radius = _num(curve, "radius", positive=True)
            start = math.degrees(_finite(curve.get("start_angle", 0.0), "start_angle"))
            sweep = math.degrees(_finite(curve.get("sweep_angle", 0.0), "sweep_angle"))
            if abs(sweep) < 1.0e-12:
                raise SidecarError("INVALID_PROFILE", "arc sweep must be non-zero")
            return CenterArc(center, radius, start, sweep)
        if kind == "bezier":
            return Bezier(_vec(curve["p0"], "p0", 2), _vec(curve["c1"], "c1", 2),
                          _vec(curve["c2"], "c2", 2), _vec(curve["p3"], "p3", 2))
    except SidecarError:
        raise
    except Exception as exc:
        raise SidecarError("INVALID_PROFILE", f"invalid {kind} curve: {exc}") from exc
    raise SidecarError("INVALID_PROFILE", f"unsupported curve type: {kind!r}")


def _wire(curves) -> Wire:
    if not isinstance(curves, list) or not curves:
        raise SidecarError("INVALID_PROFILE", "wire must be a non-empty curve array")
    edges = [_curve_edge(curve) for curve in curves]
    try:
        wire = Wire(edges)
        # Exact sketch profiles may store every boundary curve but omit an
        # explicit closing segment (the last endpoint coincides with the first).
        # make_face() requires a closed wire, so close it geometrically here.
        if not wire.is_closed:
            wire = wire.close()
        return wire
    except Exception as exc:
        raise SidecarError("INVALID_PROFILE", f"could not build wire: {exc}") from exc


def _sketch(profile: dict):
    if not isinstance(profile, dict):
        raise SidecarError("INVALID_PROFILE", "profile must be an object")
    regions = profile.get("regions")
    if not isinstance(regions, list) or not regions:
        raise SidecarError("INVALID_PROFILE", "profile must contain at least one region")
    faces = []
    for index, region in enumerate(regions):
        if not isinstance(region, dict):
            raise SidecarError("INVALID_PROFILE", f"region {index} must be an object")
        outer = _wire(region.get("outer"))
        holes = []
        for hole in region.get("holes", []):
            holes.append(_wire(hole))
        try:
            faces.append(make_face(outer, *holes))
        except Exception as exc:
            raise SidecarError("INVALID_PROFILE",
                               f"region {index} is not a valid profile: {exc}") from exc
    result = faces[0]
    for face in faces[1:]:
        result = result + face
    return result


def _frame(payload: dict, name: str = "frame"):
    frame = payload.get(name)
    if not isinstance(frame, dict):
        raise BadRequest("frame must be an object")
    origin = _vec3(frame.get("origin"), "frame.origin")
    u = _vec3(frame.get("u"), "frame.u")
    v = _vec3(frame.get("v"), "frame.v")
    n = _vec3(frame.get("n"), "frame.n")
    if _length(u) < 1.0e-9 or _length(v) < 1.0e-9 or _length(n) < 1.0e-9:
        raise BadRequest("frame axes must be non-zero")
    return origin, u, v, n


def _op_extrude(payload: dict) -> dict:
    _check_handshake()
    origin, u, v, n = _frame(payload)
    spec = payload.get("spec")
    if not isinstance(spec, dict):
        raise BadRequest("spec must be an object")
    dmin = _num(spec, "depth_min")
    dmax = _num(spec, "depth_max")
    if not (dmin < dmax):
        raise BadRequest("depth_min must be < depth_max")
    sketch = _sketch(payload.get("profile"))
    plane = Plane(_mul(n, dmin), x_dir=u, z_dir=n)
    try:
        part = sketch.on(plane).extrude(dmax - dmin)
    except Exception as exc:
        raise SidecarError("INVALID_RESULT", f"extrude failed: {exc}") from exc
    _check_result(part, "extrude")
    return _summary(_store(part, origin))


def _op_revolve(payload: dict) -> dict:
    _check_handshake()
    origin, u, v, n = _frame(payload)
    spec = payload.get("spec")
    if not isinstance(spec, dict):
        raise BadRequest("spec must be an object")
    angle = _num(spec, "angle")
    if abs(angle) > 2.0 * math.pi + 1.0e-9 or angle == 0.0:
        raise BadRequest("angle must be in [-2pi, 2pi] and non-zero")
    point2 = _vec(spec.get("axis_point"), "spec.axis_point", 2)
    dir2 = _vec(spec.get("axis_dir"), "spec.axis_dir", 2)
    axis_origin = _add(_mul(u, point2[0]), _mul(v, point2[1]))
    axis_dir = _add(_mul(u, dir2[0]), _mul(v, dir2[1]))
    if _length(axis_dir) < 1.0e-12:
        raise BadRequest("spec.axis_dir must be non-zero")
    sketch = _sketch(payload.get("profile"))
    plane = Plane((0.0, 0.0, 0.0), x_dir=u, z_dir=n)
    try:
        part = sketch.on(plane).revolve(
            Axis(axis_origin, axis_dir), math.degrees(angle))
    except Exception as exc:
        text = str(exc).lower()
        code = "AXIS_CROSSES_PROFILE" if "cross" in text or "axis" in text else "INVALID_RESULT"
        raise SidecarError(code, f"revolve failed: {exc}") from exc
    _check_result(part, "revolve")
    return _summary(_store(part, origin))


def _tools_in_target_frame(payload: dict, target: dict):
    tools = payload.get("tools")
    if not isinstance(tools, list):
        raise BadRequest("tools must be an array")
    target_origin = target["origin"]
    aligned = []
    for raw in tools:
        tool = _body(raw)
        delta = _sub(tool["origin"], target_origin)
        aligned.append(tool["part"].translate(delta[0], delta[1], delta[2]))
    return aligned


def _op_boolean(payload: dict) -> dict:
    _check_handshake()
    target = _body(payload.get("handle"))
    kind = payload.get("kind")
    if kind not in ("union", "difference", "intersection"):
        raise BadRequest("kind must be union/difference/intersection")
    tools = _tools_in_target_frame(payload, target)
    if not tools:
        raise BadRequest("tools must be non-empty")
    result = target["part"]
    try:
        for tool in tools:
            if kind == "union":
                result = result + tool
            elif kind == "difference":
                result = result - tool
            else:
                result = result & tool
    except Exception as exc:
        raise SidecarError("BOOLEAN_FAILED", f"{kind} failed: {exc}") from exc
    if len(result.faces()) == 0:
        raise SidecarError("EMPTY_RESULT", "boolean result has no faces")
    if not result.is_valid():
        raise SidecarError("INVALID_RESULT", "boolean result is invalid")
    return _summary(_store(result, target["origin"]))


def _op_transform(payload: dict) -> dict:
    _check_handshake()
    body = _body(payload.get("handle"))
    spec = payload.get("transform")
    if not isinstance(spec, dict):
        raise BadRequest("transform must be an object")
    kind = spec.get("type")
    origin = body["origin"]
    part = body["part"]
    try:
        if kind == "translate":
            offset = _vec3(spec.get("offset"), "offset")
            result = part.translate(offset[0], offset[1], offset[2])
        elif kind == "rotate":
            point = _sub(_vec3(spec.get("axis_point"), "axis_point"), origin)
            direction = _vec3(spec.get("axis_dir"), "axis_dir")
            angle = _num(spec, "angle")
            result = part.rotate(Axis(point, direction), math.degrees(angle))
        elif kind == "mirror":
            point = _sub(_vec3(spec.get("point"), "point"), origin)
            normal = _vec3(spec.get("normal"), "normal")
            result = part.mirror(Plane(point, z_dir=normal))
        elif kind == "scale":
            center = _sub(_vec3(spec.get("center"), "center"), origin)
            factor = _num(spec, "factor", positive=True)
            result = part.scale(factor, center)
        else:
            raise BadRequest(f"unknown transform type: {kind!r}")
    except SidecarError:
        raise
    except Exception as exc:
        raise SidecarError("INVALID_RESULT", f"{kind} transform failed: {exc}") from exc
    _check_result(result, f"transform:{kind}")
    return _summary(_store(result, origin))


def _edge_points(edge, count: int = 5):
    return [edge.point_at(i / (count - 1)) for i in range(count)]


def _selector_text(selector: dict, a, b, polyline) -> str:
    return (f"a={tuple(round(v, 6) for v in a)} b={tuple(round(v, 6) for v in b)} "
            f"polylinePoints={len(polyline)} role={selector.get('role')}")


def _point_polyline_distance(point, polyline) -> float:
    best = float("inf")
    for index in range(len(polyline) - 1):
        a = polyline[index]
        b = polyline[index + 1]
        abx, aby, abz = b[0] - a[0], b[1] - a[1], b[2] - a[2]
        length2 = abx * abx + aby * aby + abz * abz
        if length2 <= 1.0e-24:
            t = 0.0
        else:
            t = ((point[0] - a[0]) * abx + (point[1] - a[1]) * aby
                 + (point[2] - a[2]) * abz) / length2
            t = max(0.0, min(1.0, t))
        dx = a[0] + abx * t - point[0]
        dy = a[1] + aby * t - point[1]
        dz = a[2] + abz * t - point[2]
        distance = math.sqrt(dx * dx + dy * dy + dz * dz)
        if distance < best:
            best = distance
    return best


def _curve_match_metrics(edge, polyline, tol: float):
    """Return (maxDistance, coverage, closedEdge, closedPolyline), or None."""
    try:
        start = _to_tuple(edge.start)
        end = _to_tuple(edge.end)
        closed_edge = bool(edge.is_closed) or math.dist(start, end) <= tol
        closed_poly = (len(polyline) >= 3
                       and math.dist(polyline[0], polyline[-1]) <= max(tol, 1.0e-7))
        points = polyline[:-1] if closed_edge and closed_poly else polyline
        count = max(33, len(points) * 3)
        samples = [_to_tuple(p) for p in _edge_points(edge, count)]
        if closed_edge:
            samples.append(samples[0])
        error = 0.0
        for point in points:
            distance = _point_polyline_distance(point, samples)
            if distance > error:
                error = distance
        if closed_edge and closed_poly:
            coverage = 1.0
        else:
            i0 = min(range(len(samples)),
                     key=lambda i: math.dist(points[0], samples[i]))
            i1 = min(range(len(samples)),
                     key=lambda i: math.dist(points[-1], samples[i]))
            coverage = abs(i1 - i0) / max(1, len(samples) - 1)
        return error, coverage, closed_edge, closed_poly
    except Exception:
        return None


def _curve_edge_error(edge, polyline, tol: float) -> float | None:
    """Match a curved edge against the polyline stored in a legacy EdgeRef.

    The old mesh builder sampled a curve starting at an arbitrary seam and
    sometimes trimmed a small first/last tessellation step off the visible
    run.  SMLib stores one analytic/NURBS edge whose seam, parameterisation
    and end trims therefore need not match the saved polyline.  Match by the
    geometric distance from the selected points to a dense sample of the
    actual SMLib edge instead of the (for some B-splines unreliable) kernel
    closest-point query, and accept a high-coverage sub-span.  Closed edges
    still require essentially the complete loop.
    """
    metrics = _curve_match_metrics(edge, polyline, tol)
    if metrics is None:
        return None
    error, coverage, closed_edge, closed_poly = metrics
    if error > tol:
        return None
    # Reject tiny fragments of a much longer edge.  A legacy mesh curve maps
    # to one SMLib edge at >= 75% coverage; if it spans several SMLib edges
    # the caller must resolve the chain instead.
    if closed_edge:
        if not closed_poly and coverage < 0.98:
            return None
    elif coverage < 0.75:
        return None
    return error


def _edge_score(edge, a, b, polyline, tol: float) -> float | None:
    if polyline and len(polyline) >= 2 and edge.geom_type != "line":
        # Curved selections are matched by shape, independent of the seam or
        # sampling direction of the old mesh polyline.
        return _curve_edge_error(edge, polyline, max(tol, 2.0e-3))
    start = _to_tuple(edge.start)
    end = _to_tuple(edge.end)
    direct = max(math.dist(start, a), math.dist(end, b))
    reverse = max(math.dist(start, b), math.dist(end, a))
    if direct > tol and reverse > tol:
        return None
    return min(direct, reverse)


def _line_overlap_score(edge, a, b, tol: float) -> float | None:
    """Match a straight selector when a previous fillet shortened its edge.

    Legacy saves can reference the pre-fillet edge endpoints even after a
    neighbouring fillet trimmed one end.  The geometric line is still the
    same; accept a collinear edge whose overlap with the selected segment is
    substantial and let SMLib fillet the remaining edge.
    """
    try:
        s = _to_tuple(edge.start)
        e = _to_tuple(edge.end)
        abx, aby, abz = b[0] - a[0], b[1] - a[1], b[2] - a[2]
        sell = math.sqrt(abx * abx + aby * aby + abz * abz)
        ex, ey, ez = e[0] - s[0], e[1] - s[1], e[2] - s[2]
        elen = math.sqrt(ex * ex + ey * ey + ez * ez)
        if sell <= 1.0e-12 or elen <= 1.0e-12:
            return None
        ux, uy, uz = abx / sell, aby / sell, abz / sell
        vx, vy, vz = ex / elen, ey / elen, ez / elen

        def distance_to_line(p, o, d):
            dx, dy, dz = p[0] - o[0], p[1] - o[1], p[2] - o[2]
            t = dx * d[0] + dy * d[1] + dz * d[2]
            cx, cy, cz = dx - d[0] * t, dy - d[1] * t, dz - d[2] * t
            return math.sqrt(cx * cx + cy * cy + cz * cz)

        error = max(distance_to_line(s, a, (ux, uy, uz)),
                    distance_to_line(e, a, (ux, uy, uz)),
                    distance_to_line(a, s, (vx, vy, vz)),
                    distance_to_line(b, s, (vx, vy, vz)))
        if error > max(tol, 2.0e-3):
            return None
        ts = (s[0] - a[0]) * ux + (s[1] - a[1]) * uy + (s[2] - a[2]) * uz
        te = (e[0] - a[0]) * ux + (e[1] - a[1]) * uy + (e[2] - a[2]) * uz
        overlap = min(sell, max(ts, te)) - max(0.0, min(ts, te))
        if overlap <= 1.0e-9:
            return None
        coverage = min(overlap / sell, overlap / elen)
        if coverage < 0.5:
            return None
        return error + (1.0 - coverage)
    except Exception:
        return None


def _curve_contained_score(edge, polyline, tol: float) -> float | None:
    """Accept the reverse trim: the current SMLib edge is a sub-span of the
    saved polyline (previous fillets consumed part of the selected curve)."""
    try:
        if len(polyline) < 2:
            return None
        samples = [_to_tuple(p) for p in _edge_points(edge, 65)]
        error = max(_point_polyline_distance(p, polyline) for p in samples)
        if error > max(tol, 2.0e-3):
            return None
        return error
    except Exception:
        return None


def _resolve_edge_whole(part, selector: dict, origin, tol: float = 1.0e-4):
    if not isinstance(selector, dict):
        raise BadRequest("edge selector must be an object")
    a = _sub(_vec3(selector.get("a"), "a"), origin)
    b = _sub(_vec3(selector.get("b"), "b"), origin)
    raw_poly = selector.get("polyline", [])
    if not isinstance(raw_poly, list):
        raise BadRequest("polyline must be an array")
    polyline = [_sub(_vec3(p, "polyline"), origin) for p in raw_poly]
    candidates = []
    for edge in part.edges():
        score = _edge_score(edge, a, b, polyline, tol)
        if score is not None:
            candidates.append((score, edge))
    # A legacy "curved edge" polyline may span a tangent chain of several
    # SMLib edges (for example a hole outline made of a circular arc and a
    # Bezier).  In that case no single edge contains the whole polyline; the
    # selected endpoints still lie on one edge of the chain.  SMLib's own
    # tangent_chain() below expands the selection to the complete run.
    if not candidates and polyline and selector.get("role") == "TANGENT_CHAIN":
        chain_tol = max(tol, 2.0e-3)
        for edge in part.edges():
            if edge.geom_type == "line":
                continue
            samples = [_to_tuple(p) for p in _edge_points(edge, 65)]
            score = max(_point_polyline_distance(a, samples),
                        _point_polyline_distance(b, samples))
            if score <= chain_tol:
                candidates.append((score, edge))
    # Previous fillet features may have trimmed one or both ends of an edge
    # that an older saved feature still references at its original endpoints.
    # Fall back to a high-overlap/containment match on the current topology.
    if not candidates:
        trim_tol = max(tol, 2.0e-3)
        for edge in part.edges():
            if not polyline and edge.geom_type == "line":
                score = _line_overlap_score(edge, a, b, trim_tol)
            elif polyline and len(polyline) >= 2 and edge.geom_type != "line":
                score = _curve_contained_score(edge, polyline, trim_tol)
            else:
                continue
            if score is not None:
                candidates.append((score, edge))
    if not candidates:
        detail = ""
        if polyline and len(polyline) >= 2:
            try:
                scored = []
                for edge in part.edges():
                    if edge.geom_type == "line":
                        continue
                    metrics = _curve_match_metrics(edge, polyline, max(tol, 2.0e-3))
                    if metrics is None:
                        continue
                    error, coverage, closed_edge, _ = metrics
                    scored.append((error, edge.geom_type, closed_edge, coverage))
                scored.sort(key=lambda item: item[0])
                if scored:
                    detail = "; nearest curves=" + ", ".join(
                        f"{item[1]}(closed={item[2]},err={item[0]:.6g},cov={item[3]:.3f})"
                        for item in scored[:3])
            except Exception:
                detail = ""
        raise SidecarError("EDGE_NOT_FOUND",
                           "edge selector did not match an edge ("
                           + _selector_text(selector, a, b, polyline) + detail + ")")
    candidates.sort(key=lambda item: item[0])
    if len(candidates) > 1 and candidates[0][0] > candidates[1][0] - 1.0e-9:
        # Two edges at identical endpoints/curves can still be different face
        # loops; adjacent-face normals can disambiguate them later.
        raise SidecarError("EDGE_AMBIGUOUS",
                           "edge selector matched multiple edges ("
                           + _selector_text(selector, a, b, polyline) + ")")
    return candidates[0][1]


def _fillet_radius_attempts(radius: float):
    """Yield the requested radius, then tiny tolerance relaxations.

    Legacy saves often contain fillets whose radius sits exactly at a
    geometric limit (for example r = half plate thickness).  SMLib correctly
    rejects the mathematically degenerate exact limit, while the old CSG
    special-case silently produced a visual round.  A relative shrink of
    1e-4 is far below tessellation/save precision and lets the native SMLib
    fillet build the same geometry without a legacy fallback.
    """
    yield radius
    for delta in (1.0e-4, 5.0e-4, 1.0e-3):
        yield radius * (1.0 - delta)


def _op_fillet(payload: dict) -> dict:
    _check_handshake()
    body = _body(payload.get("handle"))
    radius = _num(payload, "radius", positive=True)
    selectors = payload.get("edges")
    if not isinstance(selectors, list) or not selectors:
        raise BadRequest("edges must be a non-empty array")
    part = body["part"]
    origin = body["origin"]
    skip_unresolved = bool(payload.get("skip_unresolved", False))
    edges = []
    skipped = []
    seen = set()
    for selector in selectors:
        try:
            edge = _resolve_edge_whole(part, selector, origin)
        except SidecarError as exc:
            if skip_unresolved and exc.code in ("EDGE_NOT_FOUND", "EDGE_AMBIGUOUS"):
                skipped.append({"code": exc.code, "message": exc.message})
                continue
            raise
        if id(edge) not in seen:
            seen.add(id(edge))
            edges.append(edge)
        if isinstance(selector, dict) and selector.get("role") == "TANGENT_CHAIN":
            # Let SMLib itself expand a clicked curved run: the native
            # tangent_chain() also covers neighbouring tangent-continuing
            # edges.  Straight ONE_EDGE selections stay single edges.
            try:
                for other in edge.tangent_chain():
                    if id(other) not in seen:
                        seen.add(id(other))
                        edges.append(other)
            except Exception:
                pass
    # Legacy saves can contain a fillet referencing an edge that an earlier
    # feature has since removed (for example a curve cut away later).  The
    # Java backend opts into skipping such stale references so the rest of
    # the body still evaluates on SMLib; diagnostics are returned in
    # "warnings" and logged by the Java side.
    if not edges:
        summary = _summary(_store(part, origin))
        if skipped:
            summary["warnings"] = skipped
        return summary
    # All tangent propagation is now explicit through SMLib's tangent_chain();
    # pass propagate=False so a straight edge in the same feature is not
    # silently extended into unrelated tangent neighbours.
    last_error = None
    for attempt_radius in _fillet_radius_attempts(radius):
        try:
            result = part.fillet(edges, attempt_radius, propagate=False)
            break
        except (ModelingError, KernelError) as exc:
            last_error = exc
            # Only near-limit/numeric failures are worth a tolerance retry.
            if "radius may be too large" not in str(exc) and "fillet failed" not in str(exc):
                break
        except Exception as exc:
            raise SidecarError("FILLET_FAILED", f"fillet failed: {exc}") from exc
    else:
        result = None
    if result is None:
        raise SidecarError("FILLET_FAILED", f"fillet failed: {last_error}") from last_error
    if len(result.faces()) == 0:
        raise SidecarError("EMPTY_RESULT", "fillet result has no faces")
    if not result.is_valid():
        raise SidecarError("INVALID_RESULT", "fillet result is invalid")
    summary = _summary(_store(result, origin))
    if skipped:
        summary["warnings"] = skipped
    return summary


def _topology(part, origin) -> dict:
    faces = list(part.faces())
    edges = list(part.edges())
    edge_ids = {edge: index for index, edge in enumerate(edges)}
    face_ids_by_edge: dict[int, list[int]] = {index: [] for index in range(len(edges))}
    face_loops = []
    for face_index, face in enumerate(faces):
        outer_edges = list(face.outer_wire().edges())
        outer_ids = [edge_ids[e] for e in outer_edges if e in edge_ids]
        inner_ids = []
        for wire in face.inner_wires():
            inner = [edge_ids[e] for e in wire.edges() if e in edge_ids]
            inner_ids.append(inner)
        face_loops.append((outer_ids, inner_ids))
        for eid in outer_ids:
            face_ids_by_edge[eid].append(face_index)
        for loop in inner_ids:
            for eid in loop:
                face_ids_by_edge[eid].append(face_index)
    face_items = []
    for face_index, face in enumerate(faces):
        outer_ids, inner_ids = face_loops[face_index]
        kind = face.geom_type
        item = {
            "id": face_index,
            "kind": kind,
            "area": float(face.area),
            "interior_point": _shift(face.interior_point(), origin),
            "planar": bool(face.is_planar),
            "outer_loop": outer_ids,
            "inner_loops": inner_ids,
        }
        if face.is_planar:
            try:
                plane = face.plane
                n = plane.normal
                item["plane"] = {
                    "point": _shift(face.interior_point(), origin),
                    "normal": [float(n.x), float(n.y), float(n.z)],
                }
            except Exception:
                pass
        else:
            try:
                axis = face.axis
                item["axis"] = {
                    "origin": _shift(axis.origin, origin),
                    "direction": [float(axis.direction.x), float(axis.direction.y),
                                  float(axis.direction.z)],
                }
            except Exception:
                pass
        for attr in ("radius", "major_radius", "cone_angle"):
            try:
                item[attr] = float(getattr(face, attr))
            except Exception:
                pass
        face_items.append(item)
    edge_items = []
    for edge_index, edge in enumerate(edges):
        geom = edge.geom_type
        item = {
            "id": edge_index,
            "kind": geom,
            "start": _shift(edge.start, origin),
            "end": _shift(edge.end, origin),
            "length": float(edge.length),
            "closed": bool(edge.is_closed),
            "convexity": str(edge.convexity).lower(),
            "adjacent_faces": sorted(set(face_ids_by_edge.get(edge_index, []))),
        }
        if geom == "line":
            poly = [edge.start, edge.end]
        else:
            try:
                poly = _edge_points(edge, 17)
            except Exception:
                poly = [edge.start, edge.end]
        item["polyline"] = [_shift(p, origin) for p in poly]
        if geom == "circle":
            try:
                item["arc"] = {
                    "center": _shift(edge.arc_center, origin),
                    "radius": float(edge.radius),
                }
            except Exception:
                pass
        edge_items.append(item)
    vertices = []
    for vertex_index, vertex in enumerate(part.vertices()):
        vertices.append({
            "id": vertex_index,
            "position": _shift(vertex.point, origin),
        })
    return {
        "faces": face_items,
        "edges": edge_items,
        "vertices": vertices,
    }


def _measure(part, origin) -> dict:
    box = part.bbox()
    center = None
    try:
        c = part.center()
        center = _shift(c, origin)
    except Exception:
        pass
    return {
        "volume": float(part.volume),
        "area": float(part.area),
        "bbox": {
            "min": [float(box.min.x) + origin[0], float(box.min.y) + origin[1],
                    float(box.min.z) + origin[2]],
            "max": [float(box.max.x) + origin[0], float(box.max.y) + origin[1],
                    float(box.max.z) + origin[2]],
        },
        "center": center,
        "solid_count": len(part.solids()),
    }


def _tessellate(part, origin, tess: dict) -> dict:
    tolerance = _num(tess, "chord_tolerance", positive=True)
    angle = _num(tess, "angle_deg", positive=True)
    include_normals = bool(tess.get("include_normals", True))
    include_face_ids = bool(tess.get("include_face_ids", True))
    timings = [time.perf_counter()]
    meshes = face_meshes(part, tolerance, angle)
    timings.append(time.perf_counter())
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
            if include_face_ids:
                face_ids.append(face_index)
        if include_normals:
            if mesh.normals is None:
                normals = []
                include_normals = False
            else:
                normals.extend(float(x) for x in mesh.normals.reshape(-1))
        vertex_base += vertex_count
    timings.append(time.perf_counter())
    return {
        "positions": positions,
        "indices": indices,
        "normals": normals if include_normals else None,
        "triangle_face_ids": face_ids if include_face_ids else None,
        "face_ranges": None,
        "triangle_count": len(indices) // 3,
        "vertex_count": vertex_base,
        "ms_tessellate": (timings[1] - timings[0]) * 1000.0,
        "ms_pack": (timings[2] - timings[1]) * 1000.0,
    }


def _cache_key(handle: int, tess: dict, topology: bool, measures: bool) -> tuple:
    return (
        handle,
        float(tess.get("chord_tolerance", 0.0)),
        float(tess.get("angle_deg", 0.0)),
        bool(tess.get("include_normals", True)),
        bool(tess.get("include_face_ids", True)),
        bool(topology),
        bool(measures),
    )


def _op_bake(payload: dict) -> dict:
    _check_handshake()
    body = _body(payload.get("handle"))
    spec = payload.get("spec")
    if not isinstance(spec, dict):
        raise BadRequest("spec must be an object")
    part = body["part"]
    origin = body["origin"]
    want_tess = spec.get("tessellation")
    if want_tess is not None and not isinstance(want_tess, dict):
        raise BadRequest("tessellation must be an object")
    tess = want_tess if want_tess is not None else {"chord_tolerance": 0.002, "angle_deg": 15.0}
    key = _cache_key(payload.get("handle"), tess, bool(spec.get("topology", True)),
                     bool(spec.get("measures", True)))
    cached = MESH_CACHE.get(key)
    if cached is not None:
        return cached
    result = {}
    if spec.get("topology", False):
        result["topology"] = _topology(part, origin)
    if want_tess is not None:
        result["mesh"] = _tessellate(part, origin, tess)
    if spec.get("measures", False):
        result["measures"] = _measure(part, origin)
    MESH_CACHE[key] = result
    return result


def _op_measure(payload: dict) -> dict:
    _check_handshake()
    body = _body(payload.get("handle"))
    return _measure(body["part"], body["origin"])


def _op_release(payload: dict) -> dict:
    _check_handshake()
    handle = payload.get("handle")
    _body(handle)
    handle = int(handle)
    del BODIES[handle]
    for key in [key for key in MESH_CACHE if key[0] == handle]:
        del MESH_CACHE[key]
    return {"released": handle}


def _op_hello(payload: dict) -> dict:
    global HANDSHAKEN
    if smlibpy is None:
        raise SidecarError("UNSUPPORTED", f"smlibpy import failed: {_IMPORT_ERROR}")
    requested = payload.get("protocol")
    if requested is not None and int(requested) != PROTOCOL:
        raise SidecarError("UNSUPPORTED", f"protocol {requested!r} != {PROTOCOL}")
    requested_version = payload.get("smlibpy")
    if requested_version is not None and str(requested_version) != REQUIRED_SMLIBPY:
        raise SidecarError("UNSUPPORTED",
                           f"smlibpy {requested_version!r} != {REQUIRED_SMLIBPY}")
    python_version = sys.version_info[:2]
    if not (SUPPORTED_PYTHON[0] <= python_version <= SUPPORTED_PYTHON[1]):
        raise SidecarError("UNSUPPORTED", f"python {sys.version.split()[0]} is not supported")
    if requested and "python" in payload:
        raw = str(payload["python"]).split(".")
        try:
            their = (int(raw[0]), int(raw[1]))
        except (IndexError, ValueError) as exc:
            raise SidecarError("UNSUPPORTED", "python version field is malformed") from exc
        if their != python_version:
            raise SidecarError("UNSUPPORTED",
                               f"client python {their} != sidecar {python_version}")
    HANDSHAKEN = True
    return {
        "protocol": PROTOCOL,
        "backend": "smlibpy",
        "version": smlibpy.__version__,
        "python": sys.version.split()[0],
        "capabilities": [
            "extrude", "revolve", "boolean", "fillet", "transform",
            "bake", "topology", "tessellate", "measure", "release",
        ],
        "features": ["canonical_local_frame", "exact_profiles", "multi_solid", "empty_result"],
    }


def _op_ping(payload: dict) -> dict:
    return {"pong": True}


def _op_stdout_noise(payload: dict) -> dict:
    print("python stdout noise")
    os.write(1, b"native fd1 noise\n")
    return {"noise_was_isolated": True}


def _op_shutdown(payload: dict) -> dict:
    return {"shutdown": True}


HANDLERS = {
    "hello": _op_hello,
    "ping": _op_ping,
    "extrude": _op_extrude,
    "revolve": _op_revolve,
    "boolean": _op_boolean,
    "transform": _op_transform,
    "fillet": _op_fillet,
    "bake": _op_bake,
    "measure": _op_measure,
    "release": _op_release,
    "stdout_noise": _op_stdout_noise,
    "shutdown": _op_shutdown,
}


def dispatch(payload: dict, request_id) -> dict:
    op = payload.get("op")
    if not isinstance(op, str):
        raise BadRequest("op must be a string")
    handler = HANDLERS.get(op)
    if handler is None:
        raise BadRequest(f"unknown op: {op!r}")
    return handler(payload)


def error_payload(request_id, error: SidecarError | BaseException, op: str) -> dict:
    if isinstance(error, SidecarError):
        code, message = error.code, error.message
        hint, retryable, details = error.hint, error.retryable, error.details
    elif isinstance(error, UnknownHandle):
        code, message = "UNKNOWN_HANDLE", str(error)
        hint, retryable, details = None, False, {}
    elif isinstance(error, BadRequest):
        code, message = "BAD_REQUEST", str(error)
        hint, retryable, details = None, False, {}
    elif isinstance(error, (ModelingError, KernelError)):
        code, message = "INVALID_RESULT", str(error)
        hint, retryable, details = None, False, {}
    else:
        code, message = "INTERNAL", str(error)
        hint, retryable, details = None, False, {"trace": traceback.format_exc(limit=4)}
    return {
        "id": request_id,
        "ok": False,
        "error": {
            "code": code,
            "op": op,
            "message": message,
            "hint": hint,
            "retryable": retryable,
            "details": details,
        },
    }


def main() -> int:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        request_id = None
        op = ""
        shutdown = False
        try:
            payload = json.loads(line)
            if not isinstance(payload, dict):
                raise BadRequest("request must be a JSON object")
            if "id" not in payload:
                raise BadRequest("missing field: id")
            request_id = payload["id"]
            op = payload.get("op", "")
            result = dispatch(payload, request_id)
            response = {"id": request_id, "ok": True, "result": result}
            shutdown = op == "shutdown"
        except SidecarError as error:
            response = error_payload(request_id, error, op)
        except BaseException as error:  # keep the sidecar alive
            response = error_payload(request_id, error, op)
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
