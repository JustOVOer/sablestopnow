"""Contract tests for the test-only stdio sidecar prototype.

The prototype validates the parts of the middle layer that are easy to get
wrong before writing Java: clean stdio framing, model-space coordinates over a
canonical local kernel frame, session-scoped handles, typed errors, bulk
tessellation transfer, and recovery after a restart.

Run together with test_capabilities.py via unittest discovery.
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
SERVER = HERE / "sidecar_prototype.py"
OFFSET = [20481031.0, 20481031.0, 20481033.0]


class Sidecar:
    def __init__(self) -> None:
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

    def call_raw(self, payload: dict, timeout: float = 30.0) -> dict:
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
        return response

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


class BridgeContractTests(unittest.TestCase):
    def setUp(self) -> None:
        self.started_at = time.perf_counter()
        self.server = Sidecar()
        self.hello = self.server.call("hello")
        self.startup_ms = (time.perf_counter() - self.started_at) * 1000.0

    def tearDown(self) -> None:
        self.server.close()

    def test_01_handshake_and_versions(self) -> None:
        self.assertEqual(self.hello["protocol"], 1)
        self.assertEqual(self.hello["backend"], "smlibpy")
        self.assertTrue(self.hello["version"].startswith("0.6."))
        self.assertGreaterEqual(tuple(int(x) for x in self.hello["python"].split(".")[:2]), (3, 10))
        self.assertIn("tessellate", self.hello["capabilities"])
        self.assertIn("concave_fillet", self.hello["features"])
        self.assertIsInstance(self.hello["protocol"], int)

    def test_02_large_origin_and_tiny_fillet_through_the_bridge(self) -> None:
        plate = self.server.call(
            "create_plate_hole",
            width=10, height=8, depth=4, radius=2, origin=OFFSET,
        )
        expected = 10 * 8 * 4 - math.pi * 2.0 * 2.0 * 4
        self.assertTrue(plate["valid"])
        self.assertAlmostEqual(plate["volume"], expected, places=6)
        self.assertEqual(plate["faces"], 7)
        self.assertEqual(plate["solids"], 1)
        self.assertEqual(plate["bbox"], [
            OFFSET[0] - 5, OFFSET[1] - 4, OFFSET[2],
            OFFSET[0] + 5, OFFSET[1] + 4, OFFSET[2] + 4,
        ])
        # 0.05 blocks at ~2e7 model-space coordinates: the adapter must run
        # this in a canonical local frame and translate the result back.
        rounded = self.server.call("fillet_top_rim", handle=plate["handle"], radius=0.05)
        self.assertTrue(rounded["valid"])
        self.assertLess(rounded["volume"], plate["volume"])
        self.assertEqual(rounded["faces"], 8)
        self.assertEqual(rounded["bbox"], plate["bbox"])

    def test_03_tessellation_bulk_transfer_and_face_ids(self) -> None:
        plate = self.server.call(
            "create_plate_hole",
            width=10, height=8, depth=4, radius=2, origin=OFFSET,
        )
        mesh = self.server.call(
            "tessellate", handle=plate["handle"], tolerance=0.01, angle=15.0,
        )
        self.assertEqual(mesh["handle"], plate["handle"])
        self.assertEqual(mesh["faces"], 7)
        self.assertEqual(mesh["triangle_count"], len(mesh["indices"]) // 3)
        self.assertEqual(len(mesh["face_ids"]), mesh["triangle_count"])
        self.assertEqual(len(mesh["normals"]), mesh["triangle_count"] * 9)
        self.assertEqual(mesh["vertex_count"], len(mesh["positions"]) // 3)
        self.assertGreater(mesh["triangle_count"], 100)
        self.assertEqual(set(mesh["face_ids"]), set(range(7)))
        self.assertTrue(all(math.isfinite(x) for x in mesh["positions"]))
        # Coordinates crossed the bridge in model space, not local space.
        xs = mesh["positions"][0::3]
        ys = mesh["positions"][1::3]
        zs = mesh["positions"][2::3]
        self.assertGreater(min(xs), 20481000.0)
        self.assertGreater(min(ys), 20481000.0)
        self.assertGreater(min(zs), 20481000.0)
        self.assertLess(abs(min(xs) - plate["bbox"][0]), 0.01)
        self.assertLess(abs(max(xs) - plate["bbox"][3]), 0.01)
        self.assertLess(abs(min(ys) - plate["bbox"][1]), 0.01)
        self.assertLess(abs(max(ys) - plate["bbox"][4]), 0.01)
        self.assertGreater(mesh["ms_tessellate"], 0.0)
        print(f"\n[bridge] tessellation: tris={mesh['triangle_count']} "
              f"verts={mesh['vertex_count']} tessellate_ms={mesh['ms_tessellate']:.1f} "
              f"pack_ms={mesh['ms_pack']:.1f}")

    def test_04_topology_fields_for_picking_and_mates(self) -> None:
        plate = self.server.call(
            "create_plate_hole",
            width=10, height=8, depth=4, radius=2, origin=OFFSET,
        )
        topo = self.server.call("topology", handle=plate["handle"])
        self.assertEqual(len(topo["faces"]), 7)
        self.assertEqual(topo["edge_count"], 14)
        self.assertEqual(topo["faces"][0]["id"], 0)
        types = [f["type"] for f in topo["faces"]]
        self.assertEqual(types.count("plane"), 6)
        self.assertEqual(types.count("cylinder"), 1)
        walls = [f for f in topo["faces"] if f["type"] == "cylinder"]
        self.assertEqual(len(walls), 1)
        wall = walls[0]
        self.assertAlmostEqual(wall["area"], 2 * math.pi * 2.0 * 4.0, places=6)
        self.assertAlmostEqual(wall["radius"], 2.0, places=9)
        self.assertEqual(wall["axis_direction"], [0.0, 0.0, 1.0])
        self.assertAlmostEqual(wall["axis_origin"][0], OFFSET[0], places=6)
        self.assertAlmostEqual(wall["axis_origin"][1], OFFSET[1], places=6)
        self.assertGreater(min(f["center"][0] for f in topo["faces"]), 20481000.0)
        circles = [e for e in topo["edges"] if e["type"] == "circle"]
        self.assertEqual(len(circles), 2)
        for circle in circles:
            self.assertAlmostEqual(circle["radius"], 2.0, places=9)
            self.assertAlmostEqual(circle["length"], 4 * math.pi, places=6)
            self.assertEqual(circle["convexity"], "convex")
            self.assertGreater(circle["arc_center"][0], 20481000.0)
            # arc_center is the true center; start/end lie on the circle.
            d = math.dist(circle["arc_center"], circle["start"])
            self.assertAlmostEqual(d, 2.0, places=7)

    def test_05_typed_errors_do_not_kill_the_bridge(self) -> None:
        err = self.server.call_error("tessellate", handle="missing", tolerance=0.1, angle=15)
        self.assertEqual(err["code"], "UNKNOWN_HANDLE")
        plate = self.server.call(
            "create_plate_hole", width=10, height=8, depth=4, radius=2,
            origin=OFFSET,
        )
        err = self.server.call_error("fillet_top_rim", handle=plate["handle"], radius=1000.0)
        self.assertIn(err["code"], ("MODELING_ERROR", "BAD_REQUEST"))
        self.assertIn("fillet", (err["type"] + " " + err["message"]).lower())
        err = self.server.call_error("create_plate_hole", width=-1, height=8, depth=4, radius=2)
        self.assertEqual(err["code"], "BAD_REQUEST")
        err = self.server.call_error("tessellate", handle=plate["handle"], tolerance=0)
        self.assertEqual(err["code"], "BAD_REQUEST")
        # The process is still alive and holds the handle.
        self.assertTrue(self.server.call("ping")["pong"])
        self.assertEqual(self.server.call("measure", handle=plate["handle"])["faces"], 7)
        # Release really removes the handle.
        self.server.call("release", handle=plate["handle"])
        err = self.server.call_error("measure", handle=plate["handle"])
        self.assertEqual(err["code"], "UNKNOWN_HANDLE")

    def test_06_restart_invalidates_session_handles(self) -> None:
        plate = self.server.call(
            "create_plate_hole", width=10, height=8, depth=4, radius=2,
            origin=OFFSET,
        )
        handle = plate["handle"]
        self.assertEqual(self.server.call("measure", handle=handle)["faces"], 7)
        self.server.close()
        self.server = Sidecar()
        hello = self.server.call("hello")
        self.assertEqual(hello["backend"], "smlibpy")
        err = self.server.call_error("measure", handle=handle)
        self.assertEqual(err["code"], "UNKNOWN_HANDLE")
        # Stateless recovery: the client only needs the saved feature model.
        again = self.server.call(
            "create_plate_hole", width=10, height=8, depth=4, radius=2,
            origin=OFFSET,
        )
        self.assertAlmostEqual(again["volume"], plate["volume"], places=6)

    def test_07_stdout_noise_does_not_corrupt_frames(self) -> None:
        noise = self.server.call("stdout_noise")
        self.assertTrue(noise["noise_was_isolated"])
        # The next frame must parse normally; protocol output stayed clean.
        self.assertEqual(self.server.call("hello")["backend"], "smlibpy")
        # Wait briefly for the stderr pump, then confirm the noise went there.
        deadline = time.perf_counter() + 2.0
        while time.perf_counter() < deadline and not any(
                "noise" in line for line in self.server._errors):
            time.sleep(0.01)
        self.assertTrue(any("python stdout noise" in line for line in self.server._errors))
        self.assertTrue(any("native fd1 noise" in line for line in self.server._errors))

    def test_08_round_trip_latency_and_session_scope(self) -> None:
        times = []
        for _ in range(20):
            t0 = time.perf_counter()
            self.assertTrue(self.server.call("ping")["pong"])
            times.append((time.perf_counter() - t0) * 1000.0)
        times.sort()
        median = times[len(times) // 2]
        print(f"\n[bridge] startup_ms={self.startup_ms:.1f} ping_median_ms={median:.3f} "
              f"ping_max_ms={times[-1]:.3f}")
        self.assertLess(self.startup_ms, 15000.0, "sidecar startup should be a one-off cost")
        self.assertLess(median, 200.0, "control round trip must not be on the frame path")


if __name__ == "__main__":
    unittest.main(verbosity=2)
