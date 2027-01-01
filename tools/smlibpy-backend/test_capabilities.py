"""Capability checks for the proposed SMLibPy geometry backend.

These tests are not part of the Gradle build and do not touch production code.
They pin smlibpy 0.6.2 and exercise every surface/feature type that the
current sablestopnow solid feature set needs, plus the data the front end
needs for rendering, topology, picking, collision and animation.

Run:
    <venv-python> -m unittest discover -s tools/smlibpy-backend -p "test_*.py" -v
"""

from __future__ import annotations

import math
import os
import sys
import time
import unittest
import warnings
from importlib import metadata

import smlibpy
from smlibpy import (
    Axis,
    Bezier,
    Box,
    CenterArc,
    Circle,
    Cone,
    Cylinder,
    Line,
    ModelingError,
    Plane,
    Polygon,
    Polyline,
    PolarLocations,
    Rectangle,
    Sphere,
    Torus,
    Wire,
    Z,
    extrude,
    make_face,
    mirror,
    revolve,
    scale,
    tessellate,
)
from smlibpy.mesh import face_meshes

REQUIRED_VERSION = "0.6.2"
OFFSET = (20481031.0, 20481031.0, 20481033.0)


def close(tc: unittest.TestCase, actual: float, expected: float, tol: float = 1.0e-7,
          msg: str = "") -> None:
    tc.assertTrue(math.isfinite(actual), f"non-finite: {actual} {msg}")
    if not math.isclose(actual, expected, rel_tol=tol, abs_tol=tol):
        tc.fail(f"{msg}: expected {expected!r}, got {actual!r} (tol {tol})")


def close3(tc: unittest.TestCase, actual, expected, tol: float = 1.0e-7,
           msg: str = "") -> None:
    for a, e in zip(actual, expected):
        close(tc, float(a), float(e), tol, msg)


def volume_error(tc: unittest.TestCase, part, expected: float, tol: float = 1.0e-7,
                 msg: str = "") -> None:
    close(tc, float(part.volume), expected, tol, msg)


class EnvironmentTests(unittest.TestCase):
    def test_01_version_python_and_dependencies(self) -> None:
        self.assertGreaterEqual(sys.version_info[:2], (3, 10))
        self.assertEqual(smlibpy.__version__, REQUIRED_VERSION)
        md = metadata.metadata("smlibpy")
        self.assertTrue((md.get("Requires-Python") or "").startswith(">=3.10"))
        self.assertIn("numpy", " ".join(metadata.requires("smlibpy") or []))
        # The MIT wrapper ships the Apache-2.0 SMLib kernel and an OFL font.
        license_expression = md.get("License-Expression") or ""
        self.assertIn("MIT", license_expression)
        self.assertIn("Apache-2.0", license_expression)

    def test_02_core_api_is_present(self) -> None:
        for name in (
            "Part", "Sketch", "Face", "Edge", "Vertex", "Wire", "Mesh",
            "extrude", "revolve", "fillet", "cut", "fuse", "intersect",
            "tessellate", "Plane", "Axis", "nurbs_surface",
        ):
            self.assertTrue(hasattr(smlibpy, name), name)
        from smlibpy import mesh as mesh_mod
        self.assertTrue(callable(mesh_mod.face_meshes))


class ExtrusionTests(unittest.TestCase):
    def test_10_rectangle_one_sided(self) -> None:
        part = Rectangle(8, 6).extrude(3)
        self.assertTrue(part.is_valid(strict=True))
        self.assertEqual(len(part.faces()), 6)
        self.assertEqual(len(part.edges()), 12)
        self.assertEqual(len(part.vertices()), 8)
        volume_error(self, part, 8 * 6 * 3)
        self.assertEqual(part.bbox().min.to_tuple(), (-4.0, -3.0, 0.0))
        self.assertEqual(part.bbox().max.to_tuple(), (4.0, 3.0, 3.0))
        self.assertTrue(all(f.geom_type == "plane" for f in part.faces()))
        self.assertEqual(part.check(), [])

    def test_11_symmetric_and_asymmetric_two_sided(self) -> None:
        # Current Extrude.Params: symmetric total depth is mapped to an offset
        # sketch plane, then a one-sided extrusion.
        sym = Rectangle(8, 6).on(Plane((0, 0, -1.5))).extrude(3)
        volume_error(self, sym, 144)
        close3(self, sym.bbox().min.to_tuple(), (-4, -3, -1.5))
        close3(self, sym.bbox().max.to_tuple(), (4, 3, 1.5))

        # forward 3, backward 1 -> [-1, 3]
        asym = Rectangle(8, 6).on(Plane((0, 0, -1))).extrude(4)
        volume_error(self, asym, 192)
        close3(self, asym.bbox().min.to_tuple(), (-4, -3, -1))
        close3(self, asym.bbox().max.to_tuple(), (4, 3, 3))
        self.assertTrue(asym.is_valid(strict=True))

    def test_12_rectangle_with_circular_hole(self) -> None:
        part = Rectangle(8, 6).extrude(3) - Circle(1.5).extrude(10)
        self.assertTrue(part.is_valid(strict=True))
        volume_error(self, part, 8 * 6 * 3 - math.pi * 1.5 * 1.5 * 3)
        self.assertEqual(len(part.faces()), 7)
        caps = [f for f in part.faces() if f.geom_type == "plane" and len(f.inner_wires()) == 1]
        self.assertEqual(len(caps), 2)
        cylinders = part.faces().cylinders()
        self.assertEqual(len(cylinders), 1)
        close(self, float(cylinders[0].radius), 1.5)
        close(self, float(cylinders[0].area), 2 * math.pi * 1.5 * 3, 1e-6)
        self.assertEqual(len(part.solids()), 1)

    def test_13_mixed_line_arc_profile(self) -> None:
        wire = Wire([
            Line((-4, -2), (4, -2)),
            CenterArc((4, 0), 2, -90, 180),
            Line((4, 2), (-4, 2)),
            CenterArc((-4, 0), 2, 90, 180),
        ])
        stadium = make_face(wire).extrude(5)
        self.assertTrue(stadium.is_valid(strict=True))
        # 8 x 4 rectangle plus a radius-2 disk, times 5.
        volume_error(self, stadium, (32.0 + math.pi * 4.0) * 5.0, 1e-6)
        cyl = stadium.faces().cylinders()
        self.assertEqual(len(cyl), 2)
        for face in cyl:
            close(self, float(face.radius), 2.0, 1e-6)
        self.assertEqual(len(stadium.solids()), 1)

    def test_14_cubic_bezier_profile_is_exact(self) -> None:
        wire = Wire([
            Line((2, -1), (-2, -1)),
            Bezier((-2, -1), (-2, 2), (2, 2), (2, -1)),
        ])
        part = make_face(wire).extrude(4)
        self.assertTrue(part.is_valid(strict=True))
        volume_error(self, part, 28.8)
        face_types = sorted(set(f.geom_type for f in part.faces()))
        self.assertEqual(face_types, ["extrusion", "plane"])
        ext = [f for f in part.faces() if f.geom_type == "extrusion"]
        self.assertTrue(ext)
        n = ext[0].nurbs()
        # degree in the profile direction is 3, extrusion direction is 1
        self.assertEqual(tuple(n.degrees), (1, 3))
        self.assertGreaterEqual(len(n.points[0]), 4)
        # Current Sketch.BEZIER is a polynomial cubic, not a rational one.
        self.assertIsNone(n.weights)

    def test_14b_rational_bezier_can_carry_weights(self) -> None:
        # The interface must preserve rational NURBS for future free-form
        # sketch curves.  A rational quadratic quarter-circle is a simple probe.
        edge = Bezier((1, 0), (1, 1), (0, 1), weights=(1.0, math.sqrt(0.5), 1.0))
        # smlibpy exposes the curve's NURBS data; checking that construction
        # accepts weights is enough here (the geometry round-trip is in P0).
        self.assertEqual(edge.geom_type, "bspline")
        n = edge.nurbs()
        self.assertIsNotNone(n.weights)

    def test_16_extrude_on_rotated_plane_with_hole(self) -> None:
        # Datum planes can be rotated (NextStage feature).  The bridge must
        # accept an arbitrary right-handed frame, not only XY/XZ.
        n = (1.0 / 3.0, 2.0 / 3.0, 2.0 / 3.0)
        x = (2.0 / math.sqrt(5.0), -1.0 / math.sqrt(5.0), 0.0)
        plane = Plane((1.0, 2.0, 3.0), x_dir=x, z_dir=n)
        plate = Rectangle(8, 6).on(plane).extrude(3)
        self.assertTrue(plate.is_valid(strict=True))
        volume_error(self, plate, 8 * 6 * 3)
        self.assertEqual(len(plate.faces()), 6)
        part = plate - Circle(1.5).on(plane).extrude(10)
        self.assertTrue(part.is_valid(strict=True))
        volume_error(self, part, 8 * 6 * 3 - math.pi * 1.5 * 1.5 * 3, 1e-7)
        wall = part.faces().cylinders().one()
        close3(self, wall.axis.direction.to_tuple(), n, 1e-7)
        close(self, float(wall.radius), 1.5, 1e-7)

    def test_17_major_arc_profile(self) -> None:
        # Current arcs can sweep more than 180 degrees.  CenterArc start=90°,
        # sweep=270° ends at 0°; the chord closes the major segment.
        wire = Wire([
            CenterArc((0, 0), 2, 90, 270),
            Line((2, 0), (0, 2)),
        ])
        face = make_face(wire)
        part = face.extrude(3)
        self.assertTrue(part.is_valid(strict=True))
        # 4*pi (disk) - (pi - 2) (top-right minor segment) = 3*pi + 2
        volume_error(self, part, (3 * math.pi + 2.0) * 3.0, 1e-7)
        self.assertEqual(len(part.solids()), 1)
        self.assertEqual(len(part.faces()), 4)

    def test_15_disjoint_regions_and_nested_hole(self) -> None:
        two_regions = Rectangle(4, 4) + Rectangle(4, 4).translate(8, 0)
        self.assertEqual(len(two_regions.faces()), 2)
        part = two_regions.extrude(2)
        self.assertTrue(part.is_valid(strict=True))
        volume_error(self, part, 64)
        self.assertEqual(len(part.solids()), 2)
        self.assertEqual(len(part.faces()), 12)

        annulus2d = Rectangle(4, 4) - Circle(1)
        self.assertEqual(len(annulus2d.faces()), 1)
        ring = annulus2d.extrude(2)
        self.assertTrue(ring.is_valid(strict=True))
        volume_error(self, ring, (16.0 - math.pi) * 2.0, 1e-7)
        # 2 caps + 4 side planes + 1 cylindrical hole wall
        self.assertEqual(len(ring.faces()), 7)
        cap = [f for f in ring.faces() if f.geom_type == "plane" and len(f.inner_wires()) == 1]
        self.assertEqual(len(cap), 2)


class RevolutionTests(unittest.TestCase):
    SECTION = Polygon((2, 0), (4, 0), (4, 5), (3, 5), (3, 2), (2, 2))

    def test_20_full_and_partial_revolve(self) -> None:
        sketch = self.SECTION.on(Plane.XZ)
        full = sketch.revolve(Axis((0, 0, 0), (0, 0, 1)), 360)
        self.assertTrue(full.is_valid(strict=True))
        volume_error(self, full, 45 * math.pi, 1e-6)
        types = sorted(set(f.geom_type for f in full.faces()))
        self.assertEqual(types, ["cylinder", "plane"])

        quarter = sketch.revolve(Axis((0, 0, 0), (0, 0, 1)), 90)
        self.assertTrue(quarter.is_valid(strict=True))
        volume_error(self, quarter, 45 * math.pi / 4.0, 1e-6)
        close(self, float(quarter.bbox().min.x), 0.0, 1e-9)
        close(self, float(quarter.bbox().max.x), 4.0, 1e-9)
        close(self, float(quarter.bbox().min.y), 0.0, 1e-9)
        close(self, float(quarter.bbox().max.y), 4.0, 1e-9)

        negative = sketch.revolve(Axis((0, 0, 0), (0, 0, 1)), -90)
        self.assertTrue(negative.is_valid(strict=True))
        volume_error(self, negative, 45 * math.pi / 4.0, 1e-6)
        close(self, float(negative.bbox().min.y), -4.0, 1e-9)

    def test_21_revolve_about_offset_axis(self) -> None:
        section = Rectangle(2, 5).translate(3, 0).on(Plane.XZ)
        half = section.revolve(Axis((0, 0, 0), (0, 0, 1)), 180)
        self.assertTrue(half.is_valid(strict=True))
        # Pappus: area 10, centroid radius 3, angle pi.
        volume_error(self, half, 30 * math.pi, 1e-6)

    def test_22_circle_revolved_is_an_exact_torus(self) -> None:
        section = Circle(1.0).translate(5, 0).on(Plane.XZ)
        torus = section.revolve(Axis((0, 0, 0), (0, 0, 1)), 360)
        self.assertTrue(torus.is_valid(strict=True))
        volume_error(self, torus, 2 * math.pi * math.pi * 5.0 * 1.0, 1e-6)
        self.assertEqual(len(torus.faces()), 1)
        face = torus.faces().one()
        self.assertEqual(face.geom_type, "torus")
        close(self, float(face.major_radius), 5.0, 1e-6)
        close(self, float(face.radius), 1.0, 1e-6)

    def test_23_profile_crossing_axis_is_rejected(self) -> None:
        section = Rectangle(4, 4).on(Plane.XZ)  # spans x = -2..2, crosses Z
        with self.assertRaises((ModelingError, ValueError)):
            section.revolve(Axis((0, 0, 0), (0, 0, 1)), 180)


class BooleanTests(unittest.TestCase):
    def test_30_extrude_cut_through_flush_and_protruding(self) -> None:
        plate = Rectangle(10, 10).extrude(4)
        expected = 10 * 10 * 4 - math.pi * 2 * 2 * 4
        for cutter in (
            Circle(2).extrude(4),                 # bottom/top faces coincide
            Circle(2).translate(0, 0, -1).extrude(6),
        ):
            part = plate - cutter
            self.assertTrue(part.is_valid(strict=True))
            volume_error(self, part, expected, 1e-7)
            self.assertEqual(len(part.faces()), 7)
            self.assertEqual(len(part.faces().cylinders()), 1)
            self.assertEqual(part.check(), [])

    def test_31_edge_notch_keeps_exact_volume(self) -> None:
        plate = Rectangle(10, 10).extrude(4)
        notch = Rectangle(4, 4).translate(3, 0, -1).extrude(6)
        part = plate - notch
        self.assertTrue(part.is_valid(strict=True))
        volume_error(self, part, 400.0 - 4 * 4 * 4)
        self.assertEqual(len(part.solids()), 1)

    def test_32_cut_can_split_into_multiple_solids(self) -> None:
        plate = Rectangle(20, 8).extrude(2)
        cutter = Rectangle(2, 20).translate(0, 0, -1).extrude(4)
        part = plate - cutter
        self.assertTrue(part.is_valid(strict=True))
        volume_error(self, part, 288.0)
        solids = part.solids()
        self.assertEqual(len(solids), 2)
        close(self, sum(s.volume for s in solids), 288.0, 1e-9)

    def test_33_full_turn_revolution_cut(self) -> None:
        plate = Box(20, 20, 4)  # z = -2..2
        ring_section = Polygon((2, -3), (4, -3), (4, 3), (2, 3)).on(Plane.XZ)
        ring = ring_section.revolve(Axis((0, 0, 0), (0, 0, 1)), 360)
        part = plate - ring
        self.assertTrue(part.is_valid(strict=True))
        expected = 20 * 20 * 4 - math.pi * (4 * 4 - 2 * 2) * 4
        volume_error(self, part, expected, 1e-7)
        # The annulus cuts the plate into an inner disk and an outer frame.
        self.assertEqual(len(part.solids()), 2)
        self.assertEqual(len(part.faces()), 10)

    def test_34_partial_revolution_cut(self) -> None:
        plate = Box(20, 20, 4)
        ring_section = Polygon((2, -3), (4, -3), (4, 3), (2, 3)).on(Plane.XZ)
        quarter = ring_section.revolve(Axis((0, 0, 0), (0, 0, 1)), 90)
        part = plate - quarter
        self.assertTrue(part.is_valid(strict=True))
        expected = 20 * 20 * 4 - math.pi * (4 * 4 - 2 * 2) * 4 / 4
        volume_error(self, part, expected, 1e-7)

    def test_35_union_intersection_and_multi_tool(self) -> None:
        a = Box(4, 4, 4)
        b = Box(4, 4, 4).translate(2, 0, 0)
        volume_error(self, a + b, 96.0)
        volume_error(self, a & b, 32.0)
        volume_error(self, a - b, 32.0)
        # Multi-tool subtraction is the shape the bridge API wants for a feature
        # with several cut tools.
        plate = Rectangle(12, 8).extrude(2)
        tools = [
            Circle(1).translate(-3, 0, -1).extrude(4),
            Circle(1).translate(3, 0, -1).extrude(4),
        ]
        part = plate - tools
        self.assertTrue(part.is_valid(strict=True))
        volume_error(self, part, 12 * 8 * 2 - 2 * math.pi * 1 * 1 * 2, 1e-7)

    def test_36_empty_cut_is_reported_as_invalid(self) -> None:
        plate = Rectangle(20, 8).extrude(2)
        empty = plate - Box(100, 100, 100)
        # simlibpy 0.6.2 returns an empty Part rather than raising.
        self.assertEqual(len(empty.faces()), 0)
        self.assertFalse(empty.is_valid())
        self.assertEqual(float(empty.volume), 0.0)

    def test_37_disjoint_cut_is_a_noop(self) -> None:
        plate = Rectangle(10, 10).extrude(4)
        tool = Circle(2).translate(40, 40, -1).extrude(6)
        part = plate - tool
        self.assertTrue(part.is_valid(strict=True))
        volume_error(self, part, 400.0)
        self.assertEqual(len(part.faces()), 6)


class FilletTests(unittest.TestCase):
    def test_40_single_straight_edge_volume(self) -> None:
        box = Box(10, 8, 6)
        edge = box.edges().lines().first
        length = float(edge.length)
        r = 0.5
        rounded = box.fillet(edge, r)
        self.assertTrue(rounded.is_valid(strict=True))
        expected = float(box.volume) - (1.0 - math.pi / 4.0) * r * r * length
        volume_error(self, rounded, expected, 1e-7)
        self.assertTrue(rounded.faces().cylinders())

    def test_41_multiple_edges_and_corners(self) -> None:
        box = Box(10, 8, 6)
        rounded = box.fillet(box.edges().top(), 1.0)
        self.assertTrue(rounded.is_valid(strict=True))
        # Reference value measured on 0.6.2; four rounds plus corner patches.
        volume_error(self, rounded, 472.6578330, 1e-6)
        self.assertEqual(len(rounded.faces()), 10)
        self.assertTrue(rounded.faces().cylinders())
        self.assertEqual(rounded.check(), [])

    def test_42_tiny_radii_used_by_the_save(self) -> None:
        # Existing saves contain fillets of radius 0.05 and 0.07 blocks.
        for r in (0.05, 0.07):
            box = Box(10, 8, 6)
            edge = box.edges().lines().first
            length = float(edge.length)
            rounded = box.fillet(edge, r)
            self.assertTrue(rounded.is_valid(strict=True))
            expected = float(box.volume) - (1.0 - math.pi / 4.0) * r * r * length
            volume_error(self, rounded, expected, 1e-8, f"r={r}")

    def test_43_circular_rim_after_boolean(self) -> None:
        plate = Rectangle(10, 8).extrude(4) - Circle(2).extrude(10)
        top_rim = [e for e in plate.edges().circles()
                   if abs(float(e.arc_center.z) - 4.0) < 1.0e-6]
        self.assertEqual(len(top_rim), 1)
        rim = top_rim[0]
        close(self, float(rim.radius), 2.0, 1e-7)
        close(self, float(rim.length), 2 * math.pi * 2.0, 1e-7)
        rounded = plate.fillet(rim, 0.3)
        self.assertTrue(rounded.is_valid(strict=True))
        self.assertEqual(rounded.check(), [])
        self.assertLess(float(rounded.volume), float(plate.volume))
        self.assertGreater(len(rounded.faces()), len(plate.faces()))

    def test_44_concave_edge(self) -> None:
        l_shape = make_face(Polyline((-4, -4), (4, -4), (4, 0), (0, 0),
                                     (0, 4), (-4, 4), close=True)).extrude(5)
        concave = [e for e in l_shape.edges() if e.convexity == "concave"]
        self.assertEqual(len(concave), 1)
        edge = concave[0]
        close(self, float(edge.length), 5.0, 1e-7)
        r = 0.5
        rounded = l_shape.fillet(edge, r)
        self.assertTrue(rounded.is_valid(strict=True))
        expected = 48.0 * 5.0 + (1.0 - math.pi / 4.0) * r * r * 5.0
        volume_error(self, rounded, expected, 1e-7)
        self.assertEqual(rounded.check(), [])

    def test_45_too_large_radius_is_a_typed_error(self) -> None:
        box = Box(10, 10, 10)
        with self.assertRaises(ModelingError):
            box.fillet(box.edges(), 6.0)

    def test_46_tangent_chain_topology_is_preserved(self) -> None:
        # A rounded-rectangle extrusion has four tangent wall patches; a
        # fillet of its top rim must produce a valid solid.
        plate = RoundedRect(20, 12, 3).extrude(4)
        top_edges = [e for e in plate.edges() if abs(float(e.center().z) - 4.0) < 1e-6]
        self.assertTrue(top_edges)
        rounded = plate.fillet(top_edges, 0.4)
        self.assertTrue(rounded.is_valid(strict=True))
        self.assertGreater(len(rounded.faces()), len(plate.faces()))


def RoundedRect(width: float, height: float, radius: float):
    """Current sketch models call this shape RoundedRectangle."""
    from smlibpy import RoundedRectangle
    return RoundedRectangle(width, height, radius)


class TransformTests(unittest.TestCase):
    def test_50_mirror_translate_rotate_scale(self) -> None:
        box = Box(4, 3, 2)
        mirrored = box.mirror(Plane((5, 0, 0), z_dir=(1, 0, 0)))
        self.assertTrue(mirrored.is_valid(strict=True))
        volume_error(self, mirrored, 24.0)
        close3(self, mirrored.bbox().min.to_tuple(), (8.0, -1.5, -1.0))
        close3(self, mirrored.bbox().max.to_tuple(), (12.0, 1.5, 1.0))

        shifted = box.translate(6, 0, 0)
        close(self, float(shifted.bbox().min.x), 4.0)
        rotated = box.rotate(Z, 90)
        self.assertTrue(rotated.is_valid(strict=True))
        volume_error(self, rotated, 24.0)
        close3(self, rotated.bbox().min.to_tuple(), (-1.5, -2.0, -1.0))
        scaled = box.scale(2.0)
        volume_error(self, scaled, 24.0 * 8.0)
        close3(self, scaled.bbox().min.to_tuple(), (-4.0, -3.0, -2.0))

    def test_51_pattern_is_plain_transforms_for_each_instance(self) -> None:
        box = Box(4, 3, 2)
        copies = [box.translate(i * 6.0, 0, 0) for i in range(3)]
        for i, copy in enumerate(copies):
            self.assertTrue(copy.is_valid(strict=True))
            close(self, float(copy.bbox().min.x), -2.0 + i * 6.0)
            volume_error(self, copy, 24.0)

    def test_52_derived_geometry_after_boolean_and_fillet(self) -> None:
        part = Rectangle(10, 8).extrude(4) - Circle(2).extrude(10)
        top_rim = [e for e in part.edges().circles()
                   if abs(float(e.arc_center.z) - 4.0) < 1.0e-6]
        part = part.fillet(top_rim[0], 0.3)
        mirrored = part.mirror(Plane((0, 0, 0), z_dir=(1, 0, 0)))
        self.assertTrue(mirrored.is_valid(strict=True))
        volume_error(self, mirrored, float(part.volume), 1e-6)
        self.assertEqual(len(mirrored.faces()), len(part.faces()))


class TopologyTests(unittest.TestCase):
    def test_60_box_topology(self) -> None:
        box = Box(10, 8, 6)
        self.assertEqual(len(box.faces()), 6)
        self.assertEqual(len(box.edges()), 12)
        self.assertEqual(len(box.vertices()), 8)
        self.assertTrue(all(f.geom_type == "plane" for f in box.faces()))
        self.assertTrue(all(f.is_planar for f in box.faces()))
        for face in box.faces():
            self.assertEqual(len(face.outer_wire().edges()), 4)
            self.assertEqual(len(face.inner_wires()), 0)
            n = face.normal_at()
            c = face.center()
            self.assertGreater(n.dot(c), 0.0, "face normal must point outward")
        for edge in box.edges():
            self.assertEqual(edge.geom_type, "line")
            self.assertEqual(edge.convexity, "convex")
            self.assertGreater(float(edge.length), 0.0)
            self.assertAlmostEqual(edge.start.distance_to(edge.end), float(edge.length), 7)

    def test_61_boolean_hole_topology(self) -> None:
        plate = Rectangle(10, 8).extrude(4) - Circle(2).extrude(10)
        self.assertEqual(len(plate.faces()), 7)
        caps = [f for f in plate.faces() if f.geom_type == "plane" and len(f.inner_wires()) == 1]
        self.assertEqual(len(caps), 2)
        for cap in caps:
            inner = cap.inner_wires()[0]
            circles = inner.edges().circles()
            self.assertEqual(len(circles), 1)
            c = circles[0]
            close(self, float(c.radius), 2.0, 1e-7)
            close3(self, c.arc_center.to_tuple(), (0.0, 0.0, float(cap.center().z)), 1e-6)
            close(self, float(c.length), 4 * math.pi, 1e-7)
            # Edge.center() is a point ON the circle; arc_center is the center.
            close(self, float(c.center().distance_to(c.arc_center)), 2.0, 1e-6)
        wall = plate.faces().cylinders().one()
        close(self, float(wall.radius), 2.0, 1e-7)
        close(self, float(wall.area), 2 * math.pi * 2.0 * 4.0, 1e-6)
        axis = wall.axis
        close3(self, axis.origin.to_tuple(), (0.0, 0.0, 0.0), 1e-6)
        close3(self, axis.direction.to_tuple(), (0.0, 0.0, 1.0), 1e-6)
        # Area identity is a cheap check that the topology covers the body.
        close(self, sum(f.area for f in plate.faces()), float(plate.area), 1e-6)

    def test_62_concave_edge_and_face_adjacency(self) -> None:
        l_shape = make_face(Polyline((-4, -4), (4, -4), (4, 0), (0, 0),
                                     (0, 4), (-4, 4), close=True)).extrude(5)
        concave = [e for e in l_shape.edges() if e.convexity == "concave"]
        self.assertEqual(len(concave), 1)
        # SMLibPy does not expose edge->faces directly. The bridge can build
        # adjacency by walking the face boundaries, as done here.
        target = concave[0].center()
        owners = []
        for fi, face in enumerate(l_shape.faces()):
            for e in face.edges():
                if e.center().distance_to(target) < 1e-5 and \
                        abs(float(e.length) - 5.0) < 1e-5 and e.geom_type == "line":
                    owners.append(fi)
                    break
        self.assertEqual(len(set(owners)), 2)

    def test_63_face_names_and_history_survive_operations(self) -> None:
        plate = Rectangle(10, 8).extrude(4)
        top = plate.faces().top().one()
        named = plate.named("top", faces=top)
        hole = Circle(1).extrude(10)
        cut = named - hole
        names = [f.name for f in cut.faces() if f.name]
        self.assertIn("top", names)
        # joining gives the intersection rims, derived_from maps the tool faces.
        self.assertEqual(len(cut.edges().joining(named, hole)), 2)
        self.assertEqual(len(cut.faces().derived_from(hole)), 1)
        # Face order is not a stable persistent entity across edits, but all
        # faces inside one result are addressable by their index for that build.
        self.assertEqual(len(cut.faces()), 7)

    def test_64_face_nurbs_data(self) -> None:
        expectations = {
            "box": (Box(2, 3, 4), "plane", (1, 1), False),
            "cylinder": (Cylinder(2, 5), "cylinder", (2, 1), True),
            "cone": (Cone(3, 1, 4), "cone", (2, 1), True),
            "sphere": (Sphere(2), "sphere", (2, 2), True),
            "torus": (Torus(5, 1), "torus", (2, 2), True),
        }
        for label, (shape, kind, degrees, rational) in expectations.items():
            face = shape.faces().filter_by(lambda f: f.geom_type == kind).first
            n = face.nurbs()
            self.assertEqual(tuple(n.degrees), degrees, label)
            self.assertEqual(n.weights is not None, rational, label)
            self.assertGreaterEqual(len(n.points), 2, label)


class TessellationTests(unittest.TestCase):
    def test_70_mesh_contract(self) -> None:
        part = Rectangle(10, 8).extrude(4) - Circle(2).extrude(10)
        mesh = tessellate(part, 0.001, 15.0)
        self.assertEqual(mesh.vertices.ndim, 2)
        self.assertEqual(mesh.vertices.shape[1], 3)
        self.assertEqual(mesh.triangles.shape[1], 3)
        self.assertEqual(mesh.normals.shape, (len(mesh.triangles), 3, 3))
        self.assertTrue((mesh.triangles >= 0).all())
        self.assertLess(int(mesh.triangles.max()), len(mesh.vertices))
        bbox = mesh.bbox()
        close(self, float(bbox.min.x), -5.0, 0.002)
        close(self, float(bbox.max.x), 5.0, 0.002)
        close(self, float(bbox.min.y), -4.0, 0.002)
        close(self, float(bbox.max.y), 4.0, 0.002)
        close(self, float(bbox.min.z), 0.0, 0.002)
        close(self, float(bbox.max.z), 4.0, 0.002)
        # Triangle mesh volume is approximate; exact volume must come from the
        # BRep integration instead.
        self.assertLess(abs(float(mesh.volume) - float(part.volume)) / float(part.volume), 0.005)
        self.assertGreater(float(mesh.volume), 0.0)

    def test_71_face_grouped_triangles(self) -> None:
        part = Rectangle(10, 8).extrude(4) - Circle(2).extrude(10)
        tol = 0.002
        meshes = face_meshes(part, tol, 15.0)
        self.assertEqual(len(meshes), len(part.faces()))
        total = sum(len(m.triangles) for m in meshes)
        self.assertGreater(total, 0)
        self.assertTrue(all(m.normals is not None for m in meshes))
        # Every face has a render mesh; planar cap has holes removed.
        for face, mesh in zip(part.faces(), meshes):
            self.assertGreater(len(mesh.triangles), 0, face.geom_type)
            self.assertGreaterEqual(len(mesh.vertices), 3)
        # Same tessellation as the whole-body call at this tolerance.
        whole = tessellate(part, tol, 15.0)
        self.assertEqual(total, len(whole.triangles))

    def test_72_tolerance_refines_the_mesh(self) -> None:
        part = Rectangle(10, 8).extrude(4) - Circle(2).extrude(10)
        coarse = tessellate(part, 0.02, 15.0)
        fine = tessellate(part, 0.001, 15.0)
        self.assertGreaterEqual(len(fine.triangles), len(coarse.triangles))
        self.assertLess(abs(float(fine.volume) - float(part.volume)),
                        abs(float(coarse.volume) - float(part.volume)) + 1e-6)
        # The curved wall needs segments at the requested chord height.
        self.assertGreater(len(fine.triangles), 0)

    def test_73_exact_measures_are_used_for_physics(self) -> None:
        box = Box(10, 8, 6)
        volume_error(self, box, 480.0)
        close(self, float(box.area), 2 * (10 * 8 + 10 * 6 + 8 * 6), 1e-7)
        mp = box.mass_properties(density=1.0)
        close(self, float(mp.mass), 480.0, 1e-7)
        close3(self, mp.center.to_tuple(), (0.0, 0.0, 0.0), 1e-7)
        close(self, float(mp.inertia[0][0]), 4000.0, 1e-6)
        close(self, float(mp.inertia[1][1]), 5440.0, 1e-6)
        close(self, float(mp.inertia[2][2]), 6560.0, 1e-6)
        self.assertTrue(box.is_valid(strict=True))
        self.assertEqual(box.check(), [])

    def test_74_raycast_hits_exact_faces(self) -> None:
        box = Box(4, 3, 2)
        hits = box.raycast((-10, 0, 0), (1, 0, 0))
        self.assertEqual(len(hits), 2)
        close(self, float(hits[0].distance), 8.0, 1e-9)
        close(self, float(hits[1].distance), 12.0, 1e-9)
        self.assertEqual(hits[0].face.geom_type, "plane")
        close3(self, hits[0].normal.to_tuple(), (-1.0, 0.0, 0.0), 1e-9)


class SerializationAndOffsetTests(unittest.TestCase):
    def test_80_smp_roundtrip_preserves_exact_body(self) -> None:
        part = Rectangle(10, 8).extrude(4) - Circle(2).extrude(10)
        data = smlibpy.to_smp(part, ascii=False)
        self.assertIsInstance(data, bytes)
        self.assertGreater(len(data), 100)
        back = smlibpy.from_smp(data)
        self.assertTrue(back.is_valid(strict=True))
        volume_error(self, back, float(part.volume), 1e-9)
        self.assertEqual(len(back.faces()), len(part.faces()))

    def test_81_model_space_offset_requires_a_canonical_frame(self) -> None:
        # The save's definition-local coordinates are near 2.0e7. Building the
        # finished shape at the origin and translating it is reliable; applying
        # a 0.05 fillet after building there is not (see README/report).
        local = Rectangle(10, 8).extrude(4) - Circle(2).extrude(10)
        top_rim = [e for e in local.edges().circles()
                   if abs(float(e.arc_center.z) - 4.0) < 1.0e-6]
        rounded = local.fillet(top_rim[0], 0.05)
        shifted = rounded.translate(*OFFSET)
        self.assertTrue(shifted.is_valid(strict=True))
        close(self, float(shifted.volume), float(rounded.volume), 1e-9)
        close(self, float(shifted.bbox().min.x), float(rounded.bbox().min.x) + OFFSET[0], 1e-4)
        close(self, float(shifted.bbox().min.y), float(rounded.bbox().min.y) + OFFSET[1], 1e-4)
        close(self, float(shifted.bbox().min.z), float(rounded.bbox().min.z) + OFFSET[2], 1e-4)
        # The shifted BRep can still be tessellated, queried and measured.
        self.assertEqual(shifted.check(), [])
        mesh = tessellate(shifted, 0.002, 15.0)
        self.assertGreater(len(mesh.triangles), 0)
        close(self, float(mesh.bbox().min.x), float(shifted.bbox().min.x), 0.01)
        self.assertEqual(len(shifted.faces()), len(rounded.faces()))

    def test_82_loop_crossing_axis_and_fillet_errors_have_one_base_type(self) -> None:
        self.assertTrue(issubclass(smlibpy.KernelError, ModelingError))
        self.assertTrue(issubclass(smlibpy.ModelingError, Exception))


class PerformanceSmokeTests(unittest.TestCase):
    def test_90_representative_model_pipeline(self) -> None:
        # A body comparable in size to the models in the test save: rounded
        # plate with six through holes.  The timings are reported, not asserted
        # as strict CI thresholds; they justify caching and a sidecar process.
        timings = []
        for _ in range(2):
            t0 = time.perf_counter()
            part = Rectangle(20, 16, fillet=2).extrude(6) - (
                PolarLocations(6, 4) * Cylinder(1, 10))
            t1 = time.perf_counter()
            mesh = tessellate(part, 0.002, 15.0)
            t2 = time.perf_counter()
            per_face = face_meshes(part, 0.002, 15.0)
            t3 = time.perf_counter()
            timings.append(((t1 - t0) * 1000, (t2 - t1) * 1000, (t3 - t2) * 1000))
            self.assertTrue(part.is_valid(strict=True))
            self.assertEqual(len(per_face), len(part.faces()))
            self.assertGreater(len(mesh.triangles), 0)
        print("\n[perf] representative pipeline (ms) "
              "build/mesh/face_meshes:", [tuple(round(x, 1) for x in row) for row in timings],
              "tris:", len(mesh.triangles), "faces:", len(part.faces()))


if __name__ == "__main__":
    unittest.main(verbosity=2)
