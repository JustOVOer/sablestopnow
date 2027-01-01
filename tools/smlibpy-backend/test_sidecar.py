"""Contract tests for the S3 production-candidate SMLibPy sidecar.

These tests drive the real Python sidecar over its JSON-lines protocol and
cover handshake, exact profiles, canonical local frames, booleans, fillet
selector matching, transforms, bake (topology + mesh + measures), error
codes and session-scoped handles.
"""

from __future__ import annotations

import json
import math
import os
import queue
import subprocess
import sys
import threading
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SERVER = HERE / "sidecar.py"
OFFSET = [20481031.0, 20481031.0, 20481033.0]


class Sidecar:
    def __init__(self, *, handshake: bool = True) -> None:
        env = dict(os.environ)
        env["PYTHONUNBUFFERED"] = "1"
        self.proc = subprocess.Popen(
            [sys.executable, str(SERVER)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            env=env,
        )
        self._messages: queue.Queue[str | None] = queue.Queue()
        self._errors: list[str] = []
        self._next_id = 1
        self._stdout_thread = threading.Thread(target=self._pump_stdout, daemon=True)
        self._stderr_thread = threading.Thread(target=self._pump_stderr, daemon=True)
        self._stdout_thread.start()
        self._stderr_thread.start()
        if handshake:
            result = self.call("hello", protocol=1, smlibpy="0.6.2")
            assert result["protocol"] == 1, result

    def _pump_stdout(self) -> None:
        assert self.proc.stdout is not None
        for line in self.proc.stdout:
            self._messages.put(line)
        self._messages.put(None)

    def _pump_stderr(self) -> None:
        assert self.proc.stderr is not None
        for line in self.proc.stderr:
            if len(self._errors) < 200:
                self._errors.append(line.rstrip("\n"))

    def call_raw(self, payload: dict, timeout: float = 60.0) -> dict:
        assert self.proc.stdin is not None
        payload = dict(payload)
        payload.setdefault("id", self._next_id)
        self._next_id = max(self._next_id, int(payload["id"]) + 1)
        self.proc.stdin.write(json.dumps(payload, separators=(",", ":")) + "\n")
        self.proc.stdin.flush()
        try:
            line = self._messages.get(timeout=timeout)
        except queue.Empty as exc:
            raise TimeoutError(f"sidecar did not answer {payload.get('op')}; "
                               f"stderr={self._errors[-5:]}") from exc
        if line is None:
            self.proc.wait(timeout=5)
            raise RuntimeError(f"sidecar closed stdout; rc={self.proc.returncode}; "
                               f"stderr={self._errors[-10:]}")
        response = json.loads(line)
        if response.get("id") != payload["id"]:
            raise AssertionError(f"response id mismatch: {response.get('id')} != {payload['id']}")
        return response

    def call(self, op: str, **fields) -> dict:
        response = self.call_raw({"op": op, **fields})
        if not response.get("ok"):
            raise AssertionError(f"{op} failed: {response.get('error')}")
        return response["result"]

    def call_error(self, op: str, **fields) -> dict:
        response = self.call_raw({"op": op, **fields})
        if response.get("ok"):
            raise AssertionError(f"{op} unexpectedly succeeded: {response}")
        return response["error"]

    def close(self) -> None:
        if self.proc.poll() is None:
            try:
                self.call_raw({"op": "shutdown"}, timeout=5.0)
            except Exception:
                pass
            try:
                self.proc.wait(timeout=5.0)
            except subprocess.TimeoutExpired:
                self.proc.terminate()
                try:
                    self.proc.wait(timeout=3.0)
                except subprocess.TimeoutExpired:
                    self.proc.kill()
                    self.proc.wait(timeout=3.0)
        for pipe in (self.proc.stdin, self.proc.stdout, self.proc.stderr):
            try:
                if pipe is not None:
                    pipe.close()
            except Exception:
                pass


def frame(origin=(0.0, 0.0, 0.0), u=(1.0, 0.0, 0.0), v=(0.0, 1.0, 0.0),
          n=(0.0, 0.0, 1.0)) -> dict:
    return {"origin": list(origin), "u": list(u), "v": list(v), "n": list(n)}


def line(a, b) -> dict:
    return {"type": "line", "a": list(a), "b": list(b)}


def circle(center, radius) -> dict:
    return {"type": "circle", "center": list(center), "radius": radius}


def rectangle(w: float, h: float) -> list[dict]:
    x, y = w / 2.0, h / 2.0
    return [line((-x, -y), (x, -y)), line((x, -y), (x, y)),
            line((x, y), (-x, y)), line((-x, y), (-x, -y))]


def plate_profile(w: float, h: float, hole_radius: float | None = None) -> dict:
    region = {"outer": rectangle(w, h), "holes": []}
    if hole_radius and hole_radius > 0:
        region["holes"].append([circle((0, 0), hole_radius)])
    return {"regions": [region]}


def rectangle_section(x0: float, y0: float, x1: float, y1: float) -> dict:
    return {
        "regions": [{
            "outer": [line((x0, y0), (x1, y0)), line((x1, y0), (x1, y1)),
                      line((x1, y1), (x0, y1)), line((x0, y1), (x0, y0))],
            "holes": [],
        }]
    }


class SidecarProductionTests(unittest.TestCase):
    def setUp(self) -> None:
        self.server = Sidecar()

    def tearDown(self) -> None:
        self.server.close()

    def test_01_handshake_and_operation_gate(self) -> None:
        plain = Sidecar(handshake=False)
        try:
            err = plain.call_error("measure", handle=1)
            self.assertEqual(err["code"], "BAD_REQUEST")
            hello = plain.call("hello", protocol=1, smlibpy="0.6.2")
            self.assertEqual(hello["backend"], "smlibpy")
            self.assertTrue(hello["version"].startswith("0.6."))
            self.assertGreaterEqual(len(hello["capabilities"]), 8)
        finally:
            plain.close()
        err = self.server.call_error("hello", protocol=99, smlibpy="0.6.2")
        self.assertEqual(err["code"], "UNSUPPORTED")

    def test_02_extrude_exact_profile_with_hole_at_large_origin(self) -> None:
        body = self.server.call(
            "extrude", profile=plate_profile(10, 8, 2), frame=frame(OFFSET),
            spec={"depth_min": 0.0, "depth_max": 4.0},
        )
        self.assertTrue(body["valid"])
        self.assertAlmostEqual(body["volume"], 10 * 8 * 4 - math.pi * 4 * 4, places=6)
        self.assertEqual(body["faces"], 7)
        self.assertEqual(body["solids"], 1)
        self.assertAlmostEqual(body["bbox"][0], OFFSET[0] - 5, places=6)
        self.assertAlmostEqual(body["bbox"][3], OFFSET[0] + 5, places=6)
        self.assertAlmostEqual(body["bbox"][1], OFFSET[1] - 4, places=6)
        self.assertAlmostEqual(body["bbox"][4], OFFSET[1] + 4, places=6)
        self.assertAlmostEqual(body["bbox"][2], OFFSET[2], places=6)
        self.assertAlmostEqual(body["bbox"][5], OFFSET[2] + 4, places=6)

    def test_03_revolve_uses_frame_axes_and_axis(self) -> None:
        # Plane (u,v) = world (X,Z); n = u x v = -Y. Axis is the plane's v axis.
        f = frame(u=(1, 0, 0), v=(0, 0, 1), n=(0, -1, 0))
        body = self.server.call(
            "revolve", profile=rectangle_section(2, 0, 4, 5), frame=f,
            spec={"axis_point": [0.0, 0.0], "axis_dir": [0.0, 1.0], "angle": 2 * math.pi},
        )
        self.assertTrue(body["valid"])
        self.assertAlmostEqual(body["volume"], 60 * math.pi, places=5)
        self.assertEqual(body["solids"], 1)
        self.assertAlmostEqual(body["bbox"][0], -4.0, places=6)
        self.assertAlmostEqual(body["bbox"][3], 4.0, places=6)
        self.assertAlmostEqual(body["bbox"][2], 0.0, places=6)
        self.assertAlmostEqual(body["bbox"][5], 5.0, places=6)

    def test_04_boolean_difference_and_empty_result(self) -> None:
        f = frame(OFFSET)
        plate = self.server.call(
            "extrude", profile=plate_profile(10, 8, None), frame=f,
            spec={"depth_min": 0.0, "depth_max": 4.0},
        )
        # Two disjoint circular cutters exercise multi-tool subtraction without
        # one cutter swallowing the other.
        circle_cutter = self.server.call(
            "extrude", profile={"regions": [{"outer": [circle((0, 0), 2)],
                                              "holes": []}]},
            frame=f, spec={"depth_min": -1.0, "depth_max": 5.0},
        )
        small_cutter = self.server.call(
            "extrude", profile={"regions": [{"outer": [circle((3, 0), 1)],
                                              "holes": []}]},
            frame=f, spec={"depth_min": -1.0, "depth_max": 5.0},
        )
        out = self.server.call(
            "boolean", kind="difference", handle=plate["handle"],
            tools=[circle_cutter["handle"], small_cutter["handle"]],
        )
        self.assertTrue(out["valid"])
        self.assertAlmostEqual(out["volume"], 10 * 8 * 4 - math.pi * 4 * 4 - math.pi * 4,
                               places=6)
        self.assertEqual(out["solids"], 1)
        # Cut everything → structured EMPTY_RESULT, original handle still usable.
        big = self.server.call(
            "extrude", profile=plate_profile(100, 100, None), frame=f,
            spec={"depth_min": -10.0, "depth_max": 20.0},
        )
        err = self.server.call_error("boolean", kind="difference", handle=plate["handle"],
                                     tools=[big["handle"]])
        self.assertEqual(err["code"], "EMPTY_RESULT")
        still = self.server.call("measure", handle=plate["handle"])
        self.assertAlmostEqual(still["volume"], 320.0, places=6)

    def test_05_transform_translate_rotate_scale_mirror(self) -> None:
        body = self.server.call(
            "extrude", profile=rectangle_section(0, 0, 2, 1), frame=frame(),
            spec={"depth_min": 0.0, "depth_max": 1.0},
        )
        moved = self.server.call("transform", handle=body["handle"],
                                 transform={"type": "translate", "offset": [10, 0, 0]})
        self.assertEqual(moved["bbox"], [10.0, 0.0, 0.0, 12.0, 1.0, 1.0])
        scaled = self.server.call("transform", handle=body["handle"],
                                  transform={"type": "scale", "center": [0, 0, 0], "factor": 2.0})
        self.assertEqual(scaled["bbox"], [0.0, 0.0, 0.0, 4.0, 2.0, 2.0])
        mirrored = self.server.call(
            "transform", handle=body["handle"],
            transform={"type": "mirror", "point": [0, 0, 0], "normal": [1, 0, 0]},
        )
        self.assertEqual(mirrored["bbox"], [-2.0, 0.0, 0.0, 0.0, 1.0, 1.0])
        rotated = self.server.call(
            "transform", handle=body["handle"],
            transform={"type": "rotate", "axis_point": [0, 0, 0], "axis_dir": [0, 0, 1],
                       "angle": math.pi / 2},
        )
        self.assertAlmostEqual(rotated["bbox"][0], -1.0, places=6)
        self.assertAlmostEqual(rotated["bbox"][1], 0.0, places=6)
        self.assertAlmostEqual(rotated["bbox"][3], 0.0, places=6)
        self.assertAlmostEqual(rotated["bbox"][4], 2.0, places=6)

    def test_06_fillet_selector_and_bake(self) -> None:
        f = frame(OFFSET)
        plate = self.server.call(
            "extrude", profile=plate_profile(2, 2, None), frame=f,
            spec={"depth_min": 0.0, "depth_max": 1.0},
        )
        selector = {"a": [OFFSET[0] + 1, OFFSET[1] - 1, OFFSET[2] + 1],
                    "b": [OFFSET[0] + 1, OFFSET[1] + 1, OFFSET[2] + 1],
                    "polyline": [], "face_normal1": [0, 0, 0],
                    "face_normal2": [0, 0, 0], "role": "ONE_EDGE"}
        rounded = self.server.call("fillet", handle=plate["handle"], edges=[selector],
                                   radius=0.2)
        self.assertTrue(rounded["valid"])
        self.assertLess(rounded["volume"], plate["volume"])
        self.assertGreater(rounded["faces"], plate["faces"])
        err = self.server.call_error("fillet", handle=plate["handle"],
                                     edges=[{**selector, "a": [0, 0, 0], "b": [9, 9, 9]}],
                                     radius=0.2)
        self.assertEqual(err["code"], "EDGE_NOT_FOUND")

        spec = {"tessellation": {"chord_tolerance": 0.01, "angle_deg": 15.0,
                                 "include_normals": True, "include_face_ids": True},
                "topology": True, "measures": True}
        baked = self.server.call("bake", handle=plate["handle"], spec=spec)
        self.assertEqual(len(baked["topology"]["faces"]), plate["faces"])
        self.assertEqual(len(baked["topology"]["edges"]), plate["edges"])
        self.assertEqual(len(baked["topology"]["vertices"]), plate["vertices"])
        self.assertTrue(any(e["adjacent_faces"] for e in baked["topology"]["edges"]))
        self.assertTrue(all(f["outer_loop"] for f in baked["topology"]["faces"]))
        mesh = baked["mesh"]
        self.assertEqual(len(mesh["triangle_face_ids"]), mesh["triangle_count"])
        self.assertEqual(len(mesh["normals"]), mesh["triangle_count"] * 9)
        self.assertEqual(len(mesh["positions"]), mesh["vertex_count"] * 3)
        self.assertAlmostEqual(baked["measures"]["volume"], plate["volume"], places=7)
        self.assertEqual(baked["measures"]["solid_count"], 1)

    def test_08_exact_arc_and_bezier_profiles(self) -> None:
        half_disk = {
            "regions": [{
                "outer": [
                    line((-1, 0), (1, 0)),
                    {"type": "arc", "center": [0, 0], "radius": 1.0,
                     "start_angle": 0.0, "sweep_angle": math.pi},
                ],
                "holes": [],
            }]
        }
        arc_body = self.server.call(
            "extrude", profile=half_disk, frame=frame(),
            spec={"depth_min": 0.0, "depth_max": 2.0},
        )
        self.assertTrue(arc_body["valid"])
        self.assertAlmostEqual(arc_body["volume"], math.pi, places=6)
        bezier_profile = {
            "regions": [{
                "outer": [
                    line((2, -1), (-2, -1)),
                    {"type": "bezier", "p0": [-2, -1], "c1": [-2, 2],
                     "c2": [2, 2], "p3": [2, -1]},
                ],
                "holes": [],
            }]
        }
        bezier_body = self.server.call(
            "extrude", profile=bezier_profile, frame=frame(),
            spec={"depth_min": 0.0, "depth_max": 4.0},
        )
        self.assertTrue(bezier_body["valid"])
        self.assertAlmostEqual(bezier_body["volume"], 28.8, places=6)

    def test_09_open_region_wire_is_closed_geometrically(self) -> None:
        # The exact profile layer may omit the final closing segment; a wire
        # whose endpoints coincide must still become a valid face.
        outer = [line((0, 0), (2, 0)), line((2, 0), (2, 1)), line((2, 1), (0, 1))]
        body = self.server.call(
            "extrude", profile={"regions": [{"outer": outer, "holes": []}]},
            frame=frame(), spec={"depth_min": 0.0, "depth_max": 1.0},
        )
        self.assertTrue(body["valid"])
        self.assertAlmostEqual(body["volume"], 2.0, places=6)

    def test_10_combined_near_limit_fillet(self) -> None:
        f = frame(OFFSET)
        body = self.server.call(
            "extrude", profile=rectangle_section(-0.5, -0.5, 0.5, 0.5), frame=f,
            spec={"depth_min": 0.0, "depth_max": 0.2},
        )

        def w(x: float, y: float, z: float) -> list[float]:
            return [OFFSET[0] + x, OFFSET[1] + y, OFFSET[2] + z]

        segments = [
            (w(-0.5, -0.5, 0.2), w(0.5, -0.5, 0.2)),
            (w(-0.5, -0.5, 0.2), w(-0.5, -0.5, 0.0)),
            (w(-0.5, -0.5, 0.0), w(0.5, -0.5, 0.0)),
            (w(0.5, -0.5, 0.2), w(0.5, -0.5, 0.0)),
        ]
        selectors = [{"a": a, "b": b, "polyline": [], "face_normal1": [0, 0, 0],
                      "face_normal2": [0, 0, 0], "role": "ONE_EDGE"} for a, b in segments]
        # r = 0.1 is exactly half the plate thickness; SMLib correctly rejects
        # the degenerate exact limit.  The sidecar's 1e-4 tolerance relaxes it
        # so the old save's combined four-edge fillet still uses SMLib.
        rounded = self.server.call("fillet", handle=body["handle"], edges=selectors,
                                   radius=0.1)
        self.assertTrue(rounded["valid"])
        self.assertLess(rounded["volume"], body["volume"])
        self.assertGreater(rounded["faces"], body["faces"])

    def test_11_mixed_convex_concave_fillet_in_one_call(self) -> None:
        points = [(-4, -4), (4, -4), (4, 0), (0, 0), (0, 4), (-4, 4)]
        outer = [line(points[i], points[(i + 1) % len(points)])
                 for i in range(len(points))]
        body = self.server.call(
            "extrude", profile={"regions": [{"outer": outer, "holes": []}]},
            frame=frame(), spec={"depth_min": 0.0, "depth_max": 5.0},
        )
        selectors = [
            {"a": [-4, -4, 0], "b": [-4, -4, 5], "polyline": [],
             "face_normal1": [0, 0, 0], "face_normal2": [0, 0, 0],
             "role": "ONE_EDGE"},
            {"a": [0, 0, 0], "b": [0, 0, 5], "polyline": [],
             "face_normal1": [0, 0, 0], "face_normal2": [0, 0, 0],
             "role": "ONE_EDGE"},
        ]
        rounded = self.server.call("fillet", handle=body["handle"], edges=selectors,
                                   radius=0.5)
        self.assertTrue(rounded["valid"])
        self.assertGreater(rounded["faces"], body["faces"])
        # A convex and a concave equal-length round at the same radius remove
        # and add the same volume, so the total stays unchanged.
        self.assertAlmostEqual(rounded["volume"], body["volume"], places=6)

    def test_12_closed_curve_selector_ignores_seam(self) -> None:
        f = frame(OFFSET)
        body = self.server.call(
            "extrude", profile=plate_profile(4, 4, 1.0), frame=f,
            spec={"depth_min": 0.0, "depth_max": 1.0},
        )
        seam = 0.7
        points = [[OFFSET[0] + math.cos(seam + i * 2 * math.pi / 8),
                   OFFSET[1] + math.sin(seam + i * 2 * math.pi / 8),
                   OFFSET[2] + 1.0] for i in range(9)]
        selector = {"a": points[0], "b": points[0], "polyline": points,
                    "face_normal1": [0, 0, 0], "face_normal2": [0, 0, 0],
                    "role": "TANGENT_CHAIN"}
        rounded = self.server.call("fillet", handle=body["handle"], edges=[selector],
                                   radius=0.1)
        self.assertTrue(rounded["valid"])
        self.assertGreater(rounded["faces"], body["faces"])
        self.assertLess(rounded["volume"], body["volume"])

    def test_13_skip_unresolved_fillet_selector(self) -> None:
        body = self.server.call(
            "extrude", profile=rectangle_section(0, 0, 2, 2), frame=frame(),
            spec={"depth_min": 0.0, "depth_max": 2.0},
        )
        stale = {"a": [99, 99, 99], "b": [100, 100, 100], "polyline": [],
                 "face_normal1": [0, 0, 0], "face_normal2": [0, 0, 0],
                 "role": "ONE_EDGE"}
        # Strict callers still get EDGE_NOT_FOUND.
        err = self.server.call_error("fillet", handle=body["handle"], edges=[stale],
                                     radius=0.2)
        self.assertEqual(err["code"], "EDGE_NOT_FOUND")
        # The Java backend opts into legacy-save tolerance: the stale selector is
        # skipped, the original geometry is returned, and a warning is reported.
        out = self.server.call("fillet", handle=body["handle"], edges=[stale],
                               radius=0.2, skip_unresolved=True)
        self.assertTrue(out["valid"])
        self.assertAlmostEqual(out["volume"], 8.0, places=6)
        self.assertEqual(len(out["warnings"]), 1)
        self.assertEqual(out["warnings"][0]["code"], "EDGE_NOT_FOUND")

    def test_07_errors_release_and_stdout_isolation(self) -> None:
        err = self.server.call_error("measure", handle=99999)
        self.assertEqual(err["code"], "UNKNOWN_HANDLE")
        err = self.server.call_error("extrude", profile={"regions": [{"outer": [line((0, 0), (1, 0))], "holes": []}]},
                                     frame=frame(), spec={"depth_min": 0, "depth_max": 1})
        self.assertIn(err["code"], ("INVALID_PROFILE", "INVALID_RESULT"))
        err = self.server.call_error("extrude", profile=plate_profile(1, 1, None),
                                     frame=frame(), spec={"depth_min": 1, "depth_max": 1})
        self.assertEqual(err["code"], "BAD_REQUEST")
        body = self.server.call("extrude", profile=plate_profile(1, 1, None), frame=frame(),
                                spec={"depth_min": 0, "depth_max": 1})
        noise = self.server.call("stdout_noise")
        self.assertTrue(noise["noise_was_isolated"])
        self.assertTrue(self.server.call("ping")["pong"])
        self.assertEqual(self.server.call("measure", handle=body["handle"])["solid_count"], 1)
        self.server.call("release", handle=body["handle"])
        err = self.server.call_error("measure", handle=body["handle"])
        self.assertEqual(err["code"], "UNKNOWN_HANDLE")


if __name__ == "__main__":
    unittest.main(verbosity=2)
