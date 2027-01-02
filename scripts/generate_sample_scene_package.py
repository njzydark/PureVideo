#!/usr/bin/env python3
"""
Deterministic generator for PureVideo's sample external `.pvscene.zip` 3D architectural cinema
package (`app/src/main/assets/scene_catalog/architectural_hall.pvscene.zip`, ID:
`sample.architectural_hall`).

Design goals:
- Keeps `builtin.grand_cinema` 100% untouched (pure Apple TV minimalist dark-space aesthetic).
- Exercises the complete M3 `.pvscene.zip` + glTF 2.0 `.glb` + PBR normal/roughness +
  `PointLightComponent` + `emissiveBindings` + 6-seat sightline pipeline end-to-end.
- Generates crisp architectural 3D geometry in canonical hall-local coordinates
  (screen plane at z=0, x in [-7, +7], y in [0.60, 6.458], audience along +Z):
  1. Recessed matte-anodized screen proscenium frame & acoustic front wall (z <= -0.06 m)
  2. Stepped architectural stage plinth & satin basalt reflection apron
  3. Left & right 3D angled vertical acoustic louver walls (28 slats/side catching raking light)
  4. 3D transverse chamfered acoustic ceiling beams & recessed plenum
  5. 8 gently raked auditorium floor tiers + sculpted dark-velvet cinema seats & satin headrests
  6. U-shaped rear + side balcony mezzanine & brushed-titanium balustrade
  7. Ultra-subtle warm architectural aisle & under-rail micro-lights
- Mathematically verifies 0% screen occlusion across all 6 seats before writing output.
"""

from __future__ import annotations

import json
import math
import os
import struct
import zipfile
import zlib
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Sequence, Tuple

ROOT = Path(__file__).resolve().parent.parent
OUT_ZIP = ROOT / "app/src/main/assets/scene_catalog/architectural_hall.pvscene.zip"

SCREEN_W = 14.0
SCREEN_ASPECT = 2.39
SCREEN_H = SCREEN_W / SCREEN_ASPECT  # 5.85774 m
CLEARANCE = 0.60
SCREEN_Y_MIN = CLEARANCE
SCREEN_Y_MAX = CLEARANCE + SCREEN_H  # 6.45774 m
SCREEN_CENTER_Y = CLEARANCE + SCREEN_H * 0.5  # 3.52887 m
CEILING_Y = SCREEN_H + 2.0 * CLEARANCE  # 7.05774 m


def _png_chunk(tag: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(tag + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", crc)


def encode_rgb_png(width: int, height: int, rgb_bytes: bytes) -> bytes:
    assert len(rgb_bytes) == width * height * 3
    raw = bytearray()
    stride = width * 3
    for y in range(height):
        raw.append(0)  # Filter type 0 (None)
        raw.extend(rgb_bytes[y * stride : (y + 1) * stride])
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    idat = zlib.compress(bytes(raw), level=9)
    return (
        b"\x89PNG\r\n\x1a\n"
        + _png_chunk(b"IHDR", ihdr)
        + _png_chunk(b"IDAT", idat)
        + _png_chunk(b"IEND", b"")
    )


def build_acoustic_normal_png(size: int = 128) -> bytes:
    """Deterministic fine vertical architectural fluted-slate tangent-space normal map."""
    buf = bytearray(size * size * 3)
    idx = 0
    for y in range(size):
        v = y / size
        for x in range(size):
            u = x / size
            # Crisp micro-fluting along U plus gentle fine grain along V
            flute = math.sin(u * 2.0 * math.pi * 16.0) * 0.18
            grain = math.sin((u * 41.0 + v * 7.0) * 2.0 * math.pi) * 0.04
            nx = max(-0.5, min(0.5, flute + grain))
            ny = math.sin(v * 2.0 * math.pi * 24.0) * 0.03
            nz = math.sqrt(max(0.01, 1.0 - nx * nx - ny * ny))
            buf[idx] = int(round((nx * 0.5 + 0.5) * 255))
            buf[idx + 1] = int(round((ny * 0.5 + 0.5) * 255))
            buf[idx + 2] = int(round((nz * 0.5 + 0.5) * 255))
            idx += 3
    return encode_rgb_png(size, size, bytes(buf))


def build_metallic_roughness_png(size: int = 128) -> bytes:
    """Deterministic glTF metallicRoughness texture (G=roughness 0.36..0.54, B=metallic 0.14..0.22)."""
    buf = bytearray(size * size * 3)
    idx = 0
    for y in range(size):
        v = y / size
        for x in range(size):
            u = x / size
            band = 0.5 + 0.5 * math.sin(u * 2.0 * math.pi * 16.0)
            micro = 0.5 + 0.5 * math.sin((u * 29.0 + v * 13.0) * 2.0 * math.pi)
            rough = 0.38 + 0.12 * band + 0.04 * micro
            metal = 0.12 + 0.06 * (1.0 - band)
            buf[idx] = 255  # R unused / AO=1
            buf[idx + 1] = int(round(max(0.0, min(1.0, rough)) * 255))
            buf[idx + 2] = int(round(max(0.0, min(1.0, metal)) * 255))
            idx += 3
    return encode_rgb_png(size, size, bytes(buf))


@dataclass
class MeshBuilder:
    name: str
    material_index: int
    positions: List[Tuple[float, float, float]] = field(default_factory=list)
    normals: List[Tuple[float, float, float]] = field(default_factory=list)
    uvs: List[Tuple[float, float]] = field(default_factory=list)
    indices: List[int] = field(default_factory=list)

    def add_quad(
        self,
        p0: Tuple[float, float, float],
        p1: Tuple[float, float, float],
        p2: Tuple[float, float, float],
        p3: Tuple[float, float, float],
        uv_scale: float = 0.5,
    ) -> None:
        # Outward CCW normal: (p1 - p0) x (p2 - p0)
        ux, uy, uz = p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2]
        vx, vy, vz = p2[0] - p0[0], p2[1] - p0[1], p2[2] - p0[2]
        nx = uy * vz - uz * vy
        ny = uz * vx - ux * vz
        nz = ux * vy - uy * vx
        nlen = math.sqrt(nx * nx + ny * ny + nz * nz)
        if nlen < 1e-8:
            return
        nx, ny, nz = nx / nlen, ny / nlen, nz / nlen

        w = math.sqrt(ux * ux + uy * uy + uz * uz) * uv_scale
        h = math.sqrt((p3[0] - p0[0]) ** 2 + (p3[1] - p0[1]) ** 2 + (p3[2] - p0[2]) ** 2) * uv_scale

        base = len(self.positions)
        self.positions.extend([p0, p1, p2, p3])
        self.normals.extend([(nx, ny, nz)] * 4)
        self.uvs.extend([(0.0, 0.0), (w, 0.0), (w, h), (0.0, h)])
        self.indices.extend([base, base + 1, base + 2, base, base + 2, base + 3])

    def add_box(
        self,
        x0: float,
        x1: float,
        y0: float,
        y1: float,
        z0: float,
        z1: float,
        yaw_rad: float = 0.0,
        skip_faces: Sequence[str] = (),
        uv_scale: float = 0.5,
    ) -> None:
        cx = 0.5 * (x0 + x1)
        cz = 0.5 * (z0 + z1)
        c = math.cos(yaw_rad)
        s = math.sin(yaw_rad)

        def xf(x: float, y: float, z: float) -> Tuple[float, float, float]:
            if yaw_rad == 0.0:
                return (x, y, z)
            dx = x - cx
            dz = z - cz
            return (cx + dx * c + dz * s, y, cz - dx * s + dz * c)

        v000 = xf(x0, y0, z0)
        v100 = xf(x1, y0, z0)
        v110 = xf(x1, y1, z0)
        v010 = xf(x0, y1, z0)
        v001 = xf(x0, y0, z1)
        v101 = xf(x1, y0, z1)
        v111 = xf(x1, y1, z1)
        v011 = xf(x0, y1, z1)

        if "+z" not in skip_faces:
            self.add_quad(v001, v101, v111, v011, uv_scale)
        if "-z" not in skip_faces:
            self.add_quad(v100, v000, v010, v110, uv_scale)
        if "+x" not in skip_faces:
            self.add_quad(v101, v100, v110, v111, uv_scale)
        if "-x" not in skip_faces:
            self.add_quad(v000, v001, v011, v010, uv_scale)
        if "+y" not in skip_faces:
            self.add_quad(v011, v111, v110, v010, uv_scale)
        if "-y" not in skip_faces:
            self.add_quad(v000, v100, v101, v001, uv_scale)

    def triangle_count(self) -> int:
        return len(self.indices) // 3


def build_architectural_hall() -> Tuple[List[MeshBuilder], List[dict]]:
    # Material palette: deep refined architectural charcoal & anodized slate (visionOS-inspired dark craft)
    # 0: Front wall & matte acoustic backing
    # 1: Anodized obsidian screen bezel (satin metal)
    # 2: Satin dark basalt stage plinth & reflection floor (catches screen sheen)
    # 3: Left angled acoustic wall slats (fluted normal + MR map)
    # 4: Right angled acoustic wall slats (fluted normal + MR map)
    # 5: 3D chamfered acoustic ceiling beams (fluted normal + MR map)
    # 6: Terraced auditorium floor & concrete steps
    # 7: Dark matte velvet theater seats
    # 8: Satin leather seat headrests (catches subtle rim highlight)
    # 9: Balcony concrete parapet & soffit
    # 10: Brushed titanium balcony handrail
    # 11: Whisper-subtle warm aisle / cove architectural micro-lights
    materials = [
        {
            "name": "MatteAcousticWall",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.025, 0.027, 0.032, 1.0],
                "metallicFactor": 0.04,
                "roughnessFactor": 0.90,
            },
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "AnodizedScreenBezel",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.032, 0.034, 0.040, 1.0],
                "metallicFactor": 0.28,
                "roughnessFactor": 0.36,
            },
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "SatinBasaltApron",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.055, 0.058, 0.068, 1.0],
                "metallicFactor": 0.14,
                "roughnessFactor": 0.32,
                "metallicRoughnessTexture": {"index": 1},
            },
            "normalTexture": {"index": 0, "scale": 0.35},
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "AcousticLouversLeft",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.068, 0.072, 0.084, 1.0],
                "metallicFactor": 0.16,
                "roughnessFactor": 0.44,
                "metallicRoughnessTexture": {"index": 1},
            },
            "normalTexture": {"index": 0, "scale": 0.65},
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "AcousticLouversRight",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.068, 0.072, 0.084, 1.0],
                "metallicFactor": 0.16,
                "roughnessFactor": 0.44,
                "metallicRoughnessTexture": {"index": 1},
            },
            "normalTexture": {"index": 0, "scale": 0.65},
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "AcousticCeilingBeams",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.062, 0.065, 0.076, 1.0],
                "metallicFactor": 0.14,
                "roughnessFactor": 0.46,
                "metallicRoughnessTexture": {"index": 1},
            },
            "normalTexture": {"index": 0, "scale": 0.55},
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "AuditoriumTiersFloor",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.042, 0.045, 0.052, 1.0],
                "metallicFactor": 0.08,
                "roughnessFactor": 0.64,
            },
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "CinemaVelvetSeats",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.036, 0.038, 0.046, 1.0],
                "metallicFactor": 0.03,
                "roughnessFactor": 0.86,
            },
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "SatinSeatHeadrests",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.072, 0.076, 0.088, 1.0],
                "metallicFactor": 0.12,
                "roughnessFactor": 0.38,
            },
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "BalconyArchitecture",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.048, 0.052, 0.060, 1.0],
                "metallicFactor": 0.10,
                "roughnessFactor": 0.56,
            },
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "BrushedTitaniumRail",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.14, 0.15, 0.17, 1.0],
                "metallicFactor": 0.52,
                "roughnessFactor": 0.30,
            },
            "emissiveFactor": [0.0, 0.0, 0.0],
        },
        {
            "name": "WarmAisleMicroGlow",
            "pbrMetallicRoughness": {
                "baseColorFactor": [0.22, 0.17, 0.11, 1.0],
                "metallicFactor": 0.0,
                "roughnessFactor": 0.9,
            },
            "emissiveFactor": [0.09, 0.065, 0.038],
        },
    ]

    shell = MeshBuilder("HallShell", 0)
    screen_frame = MeshBuilder("ScreenFrame", 1)
    stage_apron = MeshBuilder("StageApron", 2)
    left_louvers = MeshBuilder("SideWallLeft_Louvers", 3)
    right_louvers = MeshBuilder("SideWallRight_Louvers", 4)
    ceiling_beams = MeshBuilder("Ceiling_Beams", 5)
    floor_tiers = MeshBuilder("Floor_Tiers", 6)
    seats_pool = MeshBuilder("Seats_Pool", 7)
    seats_headrests = MeshBuilder("Seats_Headrests", 8)
    balcony_struct = MeshBuilder("Balcony_Structure", 9)
    balcony_rail = MeshBuilder("Balcony_Rail", 10)
    aisle_lights = MeshBuilder("Aisle_MicroLights", 11)

    half_w = 10.45
    front_wall_z = -0.22
    back_wall_z = 16.05
    ceil_plenum_y = CEILING_Y + 0.34

    # 1. Outer dark acoustic shell (front wall behind screen, left/right backing walls, rear wall, upper plenum)
    shell.add_quad(
        (-half_w, -0.55, front_wall_z),
        (half_w, -0.55, front_wall_z),
        (half_w, ceil_plenum_y, front_wall_z),
        (-half_w, ceil_plenum_y, front_wall_z),
    )
    # Left backing wall (normal +X)
    shell.add_quad(
        (-half_w, -0.55, back_wall_z),
        (-half_w, -0.55, front_wall_z),
        (-half_w, ceil_plenum_y, front_wall_z),
        (-half_w, ceil_plenum_y, back_wall_z),
    )
    # Right backing wall (normal -X)
    shell.add_quad(
        (half_w, -0.55, front_wall_z),
        (half_w, -0.55, back_wall_z),
        (half_w, ceil_plenum_y, back_wall_z),
        (half_w, ceil_plenum_y, front_wall_z),
    )
    # Rear wall (normal -Z)
    shell.add_quad(
        (half_w, -0.55, back_wall_z),
        (-half_w, -0.55, back_wall_z),
        (-half_w, ceil_plenum_y, back_wall_z),
        (half_w, ceil_plenum_y, back_wall_z),
    )
    # Ceiling plenum backing (normal -Y)
    shell.add_quad(
        (-half_w, ceil_plenum_y, front_wall_z),
        (half_w, ceil_plenum_y, front_wall_z),
        (half_w, ceil_plenum_y, back_wall_z),
        (-half_w, ceil_plenum_y, back_wall_z),
    )

    # 2. Architectural Screen Proscenium Frame (strictly behind z = -0.06 m, outer of [-7.04, 7.04] x [0.56, 6.50])
    frame_z0, frame_z1 = -0.21, -0.07
    bw = 0.28
    # Top frame beam
    screen_frame.add_box(-7.04 - bw, 7.04 + bw, SCREEN_Y_MAX + 0.04, SCREEN_Y_MAX + 0.04 + bw, frame_z0, frame_z1)
    # Bottom frame beam
    screen_frame.add_box(-7.04 - bw, 7.04 + bw, SCREEN_Y_MIN - 0.04 - bw, SCREEN_Y_MIN - 0.04, frame_z0, frame_z1)
    # Left & right vertical proscenium pillars
    screen_frame.add_box(-7.04 - bw, -7.04, SCREEN_Y_MIN - 0.04, SCREEN_Y_MAX + 0.04, frame_z0, frame_z1)
    screen_frame.add_box(7.04, 7.04 + bw, SCREEN_Y_MIN - 0.04, SCREEN_Y_MAX + 0.04, frame_z0, frame_z1)
    # Architectural flanking acoustic reveal columns at x = +-8.6 m
    for sign in (-1.0, 1.0):
        cx = sign * 8.65
        screen_frame.add_box(cx - 0.28, cx + 0.28, -0.46, CEILING_Y + 0.05, -0.20, 0.22)

    # 3. Front Stage Plinth & Satin Basalt Reflection Apron
    # Low sleek stage plinth directly below screen (top y = +0.20 m, well below screen bottom 0.60 m)
    stage_apron.add_box(-8.55, 8.55, -0.46, 0.18, -0.20, 1.38, skip_faces=("-y", "-z"))
    # Chamfered stage step
    stage_apron.add_box(-8.95, 8.95, -0.46, -0.14, 1.38, 1.88, skip_faces=("-y", "-z"))
    # Wide satin basalt front reflection floor apron (z = 1.88..4.05, upward +Y normal!)
    stage_apron.add_quad(
        (-half_w, -0.46, 4.05),
        (half_w, -0.46, 4.05),
        (half_w, -0.46, 1.88),
        (-half_w, -0.46, 1.88),
        uv_scale=0.35,
    )
    # Subtle stage edge linear micro-light under plinth nosing
    aisle_lights.add_box(-7.8, 7.8, 0.11, 0.145, 1.38, 1.40, skip_faces=("-z",))

    # 4. Left & Right 3D Angled Vertical Acoustic Louver Walls (28 crisp slats per side)
    num_slats = 28
    z_start, z_end = 0.45, 15.55
    for i in range(num_slats):
        t = i / (num_slats - 1)
        z = z_start + t * (z_end - z_start)
        # Left wall slats angled +15 deg so front face turns slightly toward screen to catch grazing light
        left_louvers.add_box(
            -half_w + 0.06,
            -half_w + 0.44,
            -0.46,
            CEILING_Y + 0.06,
            z - 0.09,
            z + 0.09,
            yaw_rad=math.radians(15.0),
            skip_faces=("-x", "-y"),
            uv_scale=0.4,
        )
        # Right wall slats mirrored (-15 deg)
        right_louvers.add_box(
            half_w - 0.44,
            half_w - 0.06,
            -0.46,
            CEILING_Y + 0.06,
            z - 0.09,
            z + 0.09,
            yaw_rad=math.radians(-15.0),
            skip_faces=("+x", "-y"),
            uv_scale=0.4,
        )

    # 5. 3D Transverse Acoustic Ceiling Beams (11 sculptural chamfered baffles)
    num_beams = 11
    for i in range(num_beams):
        t = i / (num_beams - 1)
        z = 0.75 + t * (15.10 - 0.75)
        ceiling_beams.add_box(
            -half_w + 0.15,
            half_w - 0.15,
            CEILING_Y,
            CEILING_Y + 0.28,
            z - 0.18,
            z + 0.18,
            skip_faces=("+y",),
            uv_scale=0.35,
        )
    # Longitudinal side ceiling valence beams framing left & right coves
    for sign in (-1.0, 1.0):
        x0, x1 = (sign * 9.55, sign * 10.35) if sign > 0 else (-10.35, -9.55)
        ceiling_beams.add_box(x0, x1, CEILING_Y - 0.16, CEILING_Y + 0.25, 0.20, 15.80, skip_faces=("+y",))

    # 6. Terraced Auditorium Floor Tiers & Sculpted Minimalist Cinema Seats
    # 8 gently raked tiers rising from y=-0.42 (row 0 at z=4.2) to y=+0.14 (row 7 at z=14.7)
    row_zs = [4.25, 5.70, 7.15, 8.65, 10.15, 11.65, 13.15, 14.65]
    row_ys = [-0.42, -0.34, -0.26, -0.18, -0.10, -0.02, 0.06, 0.14]
    for r_idx, (rz, ry) in enumerate(zip(row_zs, row_ys)):
        z_front = rz - 0.65 if r_idx > 0 else 4.00
        z_back = (row_zs[r_idx + 1] - 0.65) if r_idx + 1 < len(row_zs) else back_wall_z
        floor_tiers.add_box(-half_w, half_w, -0.55, ry, z_front, z_back, skip_faces=("-y",))

        # Subtle warm aisle step nosing strips on left & right walkways (|x| in [6.4, 7.4])
        for sign in (-1.0, 1.0):
            ax0, ax1 = (6.35, 7.25) if sign > 0 else (-7.25, -6.35)
            aisle_lights.add_box(ax0, ax1, ry - 0.025, ry + 0.008, z_front, z_front + 0.03, skip_faces=("-z", "-y"))

        # Sculpted cinema seats across [-5.6, +5.6] (10 seats/row, skipped around viewer camera on front/mid/back center)
        seat_xs = [-5.4, -4.2, -3.0, -1.8, -0.6, 0.6, 1.8, 3.0, 4.2, 5.4]
        for sx in seat_xs:
            # Seat cushion (height 0.40 m above tier)
            seats_pool.add_box(sx - 0.40, sx + 0.40, ry + 0.18, ry + 0.38, rz - 0.24, rz + 0.22, skip_faces=("-y",))
            # Pedestal base
            seats_pool.add_box(sx - 0.22, sx + 0.22, ry, ry + 0.18, rz - 0.12, rz + 0.12, skip_faces=("-y", "+y"))
            # Reclined lower backrest (top at ry + 0.72 m)
            seats_pool.add_box(sx - 0.39, sx + 0.39, ry + 0.34, ry + 0.72, rz + 0.12, rz + 0.29, skip_faces=("-y",))
            # Sculpted satin leather headrest cap (top at ry + 0.85 m -> max 0.43..0.99 m, strictly below sightline!)
            seats_headrests.add_box(sx - 0.36, sx + 0.36, ry + 0.72, ry + 0.85, rz + 0.14, rz + 0.28, skip_faces=("-y",))
            # Sleek low armrests
            for arm_s in (-1.0, 1.0):
                ax = sx + arm_s * 0.43
                seats_pool.add_box(ax - 0.045, ax + 0.045, ry + 0.22, ry + 0.50, rz - 0.20, rz + 0.22, skip_faces=("-y",))

    # 7. U-Shaped Architectural Balcony Mezzanine + Brushed-Titanium Balustrade
    # Rear Balcony slab starts at z = 12.38 m, soffit y = 2.04 m (strictly ABOVE Back Floor sightline to screen top!)
    balc_z = 12.38
    balc_deck_y = 2.08
    balc_soffit_y = 2.02
    parapet_top_y = 2.62
    rail_top_y = 2.69

    # Rear Balcony cantilevered slab & step tier
    balcony_struct.add_box(-half_w, half_w, balc_soffit_y, balc_deck_y, balc_z, back_wall_z)
    balcony_struct.add_box(-half_w, half_w, balc_deck_y, balc_deck_y + 0.28, 14.35, back_wall_z, skip_faces=("-y",))
    # Rear Balcony parapet front wall
    balcony_struct.add_box(-8.45, 8.45, balc_soffit_y, parapet_top_y, balc_z, balc_z + 0.22)
    # Brushed titanium handrail atop rear parapet
    balcony_rail.add_box(-8.48, 8.48, parapet_top_y, rail_top_y, balc_z - 0.02, balc_z + 0.24)
    # Subtle warm under-rail linear micro-light facing audience
    aisle_lights.add_box(-8.30, 8.30, balc_soffit_y + 0.01, balc_soffit_y + 0.045, balc_z - 0.01, balc_z + 0.01)

    # Left & Right Side Balcony Loge Galleries (|x| in [8.45, 10.45], z in [3.60, 12.38])
    side_z0 = 3.60
    for sign in (-1.0, 1.0):
        sx0, sx1 = (8.45, half_w) if sign > 0 else (-half_w, -8.45)
        balcony_struct.add_box(sx0, sx1, balc_soffit_y, balc_deck_y, side_z0, balc_z)
        # Inner parapet edge facing auditorium
        px0, px1 = (8.45, 8.67) if sign > 0 else (-8.67, -8.45)
        balcony_struct.add_box(px0, px1, balc_soffit_y, parapet_top_y, side_z0, balc_z)
        # Front end-cap parapet at z = side_z0
        balcony_struct.add_box(sx0, sx1, balc_soffit_y, parapet_top_y, side_z0, side_z0 + 0.22)
        # Side brushed titanium rail
        rx0, rx1 = (8.43, 8.69) if sign > 0 else (-8.69, -8.43)
        balcony_rail.add_box(rx0, rx1, parapet_top_y, rail_top_y, side_z0 - 0.02, balc_z + 0.24)
        # Subtle under-ledge micro-glow along side balcony soffit
        gx0, gx1 = (8.44, 8.47) if sign > 0 else (-8.47, -8.44)
        aisle_lights.add_box(gx0, gx1, balc_soffit_y + 0.01, balc_soffit_y + 0.04, side_z0 + 0.25, balc_z)

    # Rear Balcony lounge seats (2 rows at z=13.75 & z=15.10)
    for rz, ry in ((13.75, balc_deck_y), (15.10, balc_deck_y + 0.28)):
        for sx in (-5.4, -4.2, -3.0, -1.8, -0.6, 0.6, 1.8, 3.0, 4.2, 5.4):
            seats_pool.add_box(sx - 0.40, sx + 0.40, ry + 0.18, ry + 0.38, rz - 0.24, rz + 0.22, skip_faces=("-y",))
            seats_pool.add_box(sx - 0.39, sx + 0.39, ry + 0.34, ry + 0.72, rz + 0.12, rz + 0.29, skip_faces=("-y",))
            seats_headrests.add_box(sx - 0.36, sx + 0.36, ry + 0.72, ry + 0.85, rz + 0.14, rz + 0.28, skip_faces=("-y",))

    meshes = [
        shell,
        screen_frame,
        stage_apron,
        left_louvers,
        right_louvers,
        ceiling_beams,
        floor_tiers,
        seats_pool,
        seats_headrests,
        balcony_struct,
        balcony_rail,
        aisle_lights,
    ]
    return meshes, materials


def _ray_triangle_hit(
    orig: Tuple[float, float, float],
    direction: Tuple[float, float, float],
    v0: Tuple[float, float, float],
    v1: Tuple[float, float, float],
    v2: Tuple[float, float, float],
    t_max: float,
) -> bool:
    eps = 1e-6
    e1x, e1y, e1z = v1[0] - v0[0], v1[1] - v0[1], v1[2] - v0[2]
    e2x, e2y, e2z = v2[0] - v0[0], v2[1] - v0[1], v2[2] - v0[2]
    hx = direction[1] * e2z - direction[2] * e2y
    hy = direction[2] * e2x - direction[0] * e2z
    hz = direction[0] * e2y - direction[1] * e2x
    a = e1x * hx + e1y * hy + e1z * hz
    if -eps < a < eps:
        return False
    f = 1.0 / a
    sx, sy, sz = orig[0] - v0[0], orig[1] - v0[1], orig[2] - v0[2]
    u = f * (sx * hx + sy * hy + sz * hz)
    if u < 0.0 or u > 1.0:
        return False
    qx = sy * e1z - sz * e1y
    qy = sz * e1x - sx * e1z
    qz = sx * e1y - sy * e1x
    v = f * (direction[0] * qx + direction[1] * qy + direction[2] * qz)
    if v < 0.0 or u + v > 1.0:
        return False
    t = f * (e2x * qx + e2y * qy + e2z * qz)
    return 0.02 < t < t_max - 0.02


def verify_six_seat_sightlines(meshes: Sequence[MeshBuilder]) -> None:
    """Mathematically asserts 0 occluding triangles between every seat eye and the 14m screen."""
    # Gather all triangles with z > -0.05 (anything in front of the screen plane)
    tris: List[Tuple[str, Tuple[float, float, float], Tuple[float, float, float], Tuple[float, float, float]]] = []
    for m in meshes:
        idx = m.indices
        pos = m.positions
        for i in range(0, len(idx), 3):
            v0, v1, v2 = pos[idx[i]], pos[idx[i + 1]], pos[idx[i + 2]]
            if max(v0[2], v1[2], v2[2]) > -0.05:
                tris.append((m.name, v0, v1, v2))

    # Check both seated (1.22 m) and standard (1.50 m) eye heights across all 6 seats
    seat_eyes = []
    for row_name, z in (("front", 7.0), ("middle", 10.0), ("back", 13.0)):
        for level_name, base_y in (("floor", 0.0), ("balcony", 2.0)):
            for eye_h in (1.25, 1.50):
                seat_eyes.append((f"{row_name}_{level_name}_h{eye_h:.2f}", (0.0, base_y + eye_h, z)))

    screen_targets = []
    for ix in range(5):
        tx = -6.95 + (13.90 * ix / 4.0)
        for iy in range(5):
            ty = SCREEN_Y_MIN + 0.05 + ((SCREEN_H - 0.10) * iy / 4.0)
            screen_targets.append((tx, ty, 0.0))

    for seat_label, eye in seat_eyes:
        for target in screen_targets:
            dx = target[0] - eye[0]
            dy = target[1] - eye[1]
            dz = target[2] - eye[2]
            dist = math.sqrt(dx * dx + dy * dy + dz * dz)
            d = (dx / dist, dy / dist, dz / dist)
            for m_name, v0, v1, v2 in tris:
                if _ray_triangle_hit(eye, d, v0, v1, v2, dist):
                    raise AssertionError(
                        f"Sightline occlusion detected! seat={seat_label} -> target={target} hit mesh={m_name}"
                    )


def export_glb(meshes: Sequence[MeshBuilder], materials: Sequence[dict]) -> bytes:
    bin_buf = bytearray()
    buffer_views: List[dict] = []
    accessors: List[dict] = []

    def append_bytes(data: bytes, target: int | None = None) -> int:
        while len(bin_buf) % 4 != 0:
            bin_buf.append(0)
        offset = len(bin_buf)
        bin_buf.extend(data)
        bv: Dict[str, object] = {"buffer": 0, "byteOffset": offset, "byteLength": len(data)}
        if target is not None:
            bv["target"] = target
        buffer_views.append(bv)
        return len(buffer_views) - 1

    # Embed procedural PBR normal & metallicRoughness PNG textures
    normal_png = build_acoustic_normal_png(128)
    mr_png = build_metallic_roughness_png(128)
    normal_bv = append_bytes(normal_png)
    mr_bv = append_bytes(mr_png)

    images = [
        {"bufferView": normal_bv, "mimeType": "image/png", "name": "acoustic_normal"},
        {"bufferView": mr_bv, "mimeType": "image/png", "name": "acoustic_mr"},
    ]
    samplers = [{"magFilter": 9729, "minFilter": 9987, "wrapS": 10497, "wrapT": 10497}]
    textures = [
        {"sampler": 0, "source": 0},
        {"sampler": 0, "source": 1},
    ]

    gltf_meshes: List[dict] = []
    gltf_nodes: List[dict] = []

    for m in meshes:
        if not m.indices:
            continue
        pos_bytes = b"".join(struct.pack("<fff", *p) for p in m.positions)
        norm_bytes = b"".join(struct.pack("<fff", *n) for n in m.normals)
        uv_bytes = b"".join(struct.pack("<ff", *uv) for uv in m.uvs)
        use_u32 = len(m.positions) > 65535
        idx_fmt = "<I" if use_u32 else "<H"
        idx_comp_type = 5125 if use_u32 else 5123
        idx_bytes = b"".join(struct.pack(idx_fmt, i) for i in m.indices)

        pos_bv = append_bytes(pos_bytes, target=34962)
        norm_bv = append_bytes(norm_bytes, target=34962)
        uv_bv = append_bytes(uv_bytes, target=34962)
        idx_bv = append_bytes(idx_bytes, target=34963)

        min_p = [min(p[k] for p in m.positions) for k in range(3)]
        max_p = [max(p[k] for p in m.positions) for k in range(3)]

        pos_acc = len(accessors)
        accessors.append(
            {
                "bufferView": pos_bv,
                "componentType": 5126,
                "count": len(m.positions),
                "type": "VEC3",
                "min": min_p,
                "max": max_p,
            }
        )
        norm_acc = len(accessors)
        accessors.append(
            {
                "bufferView": norm_bv,
                "componentType": 5126,
                "count": len(m.normals),
                "type": "VEC3",
            }
        )
        uv_acc = len(accessors)
        accessors.append(
            {
                "bufferView": uv_bv,
                "componentType": 5126,
                "count": len(m.uvs),
                "type": "VEC2",
            }
        )
        idx_acc = len(accessors)
        accessors.append(
            {
                "bufferView": idx_bv,
                "componentType": idx_comp_type,
                "count": len(m.indices),
                "type": "SCALAR",
            }
        )

        mesh_idx = len(gltf_meshes)
        gltf_meshes.append(
            {
                "name": m.name,
                "primitives": [
                    {
                        "attributes": {
                            "POSITION": pos_acc,
                            "NORMAL": norm_acc,
                            "TEXCOORD_0": uv_acc,
                        },
                        "indices": idx_acc,
                        "material": m.material_index,
                        "mode": 4,
                    }
                ],
            }
        )
        gltf_nodes.append({"name": m.name, "mesh": mesh_idx})

    while len(bin_buf) % 4 != 0:
        bin_buf.append(0)

    gltf_doc = {
        "asset": {
            "version": "2.0",
            "generator": "PureVideo scripts/generate_sample_scene_package.py",
        },
        "scene": 0,
        "scenes": [{"name": "ArchitecturalHall", "nodes": list(range(len(gltf_nodes)))}],
        "nodes": gltf_nodes,
        "meshes": gltf_meshes,
        "materials": list(materials),
        "textures": textures,
        "images": images,
        "samplers": samplers,
        "buffers": [{"byteLength": len(bin_buf)}],
        "bufferViews": buffer_views,
        "accessors": accessors,
    }

    json_bytes = json.dumps(gltf_doc, separators=(",", ":"), ensure_ascii=True).encode("utf-8")
    while len(json_bytes) % 4 != 0:
        json_bytes += b" "

    total_len = 12 + 8 + len(json_bytes) + 8 + len(bin_buf)
    header = struct.pack("<III", 0x46546C67, 2, total_len)
    json_chunk = struct.pack("<II", len(json_bytes), 0x4E4F534A) + json_bytes
    bin_chunk = struct.pack("<II", len(bin_buf), 0x004E4942) + bytes(bin_buf)
    return header + json_chunk + bin_chunk


def build_manifest() -> dict:
    return {
        "id": "sample.architectural_hall",
        "type": "scene",
        "name": "建筑影厅",
        "subtitle": "3D 格栅与楼座",
        "version": "1.0.0",
        "apiVersion": 1,
        "minAppVersion": "1.0.58",
        "maxAppVersion": "",
        "requiredHostCapabilities": ["stage_scene", "glb_scene"],
        "author": "PureVideo",
        "model": "theater.glb",
        "backdrop": "pure_black",
        "sortOrder": 40,
        "defaultRow": "middle",
        "defaultLevel": "floor",
        "screen": {
            "width": SCREEN_W,
            "aspect": SCREEN_ASPECT,
            "clearance": CLEARANCE,
            "centerY": round(SCREEN_CENTER_Y, 6),
            "frontZ": -0.1,
            "ceilingY": round(CEILING_Y, 6),
            "domeRadius": 22.0,
        },
        "seats": [
            {"id": "front_floor", "row": "front", "rowLabel": "前排", "level": "floor", "levelLabel": "池座", "screenZ": -7.0, "floorY": 0.0},
            {"id": "middle_floor", "row": "middle", "rowLabel": "中排", "level": "floor", "levelLabel": "池座", "screenZ": -10.0, "floorY": 0.0},
            {"id": "back_floor", "row": "back", "rowLabel": "后排", "level": "floor", "levelLabel": "池座", "screenZ": -13.0, "floorY": 0.0},
            {"id": "front_balcony", "row": "front", "rowLabel": "前排", "level": "balcony", "levelLabel": "楼座", "screenZ": -7.0, "floorY": -2.0},
            {"id": "middle_balcony", "row": "middle", "rowLabel": "中排", "level": "balcony", "levelLabel": "楼座", "screenZ": -10.0, "floorY": -2.0},
            {"id": "back_balcony", "row": "back", "rowLabel": "后排", "level": "balcony", "levelLabel": "楼座", "screenZ": -13.0, "floorY": -2.0},
        ],
        "lighting": {
            "supportsDynamic": True,
            "gain": 1.0,
            "environmentIblScale": 0.03,
            "staticTintHex": "#9EB2CC",
            "pointLights": [
                {
                    "id": "screen_left",
                    "position": [-4.8, 3.6, 2.4],
                    "zone": "left",
                    "intensity": 110.0,
                    "staticIntensity": 26.0,
                    "attenuationRadius": 20.0,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#9EB2CC",
                },
                {
                    "id": "screen_center",
                    "position": [0.0, 3.7, 3.0],
                    "zone": "center",
                    "intensity": 135.0,
                    "staticIntensity": 32.0,
                    "attenuationRadius": 22.0,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#A8BCD6",
                },
                {
                    "id": "screen_right",
                    "position": [4.8, 3.6, 2.4],
                    "zone": "right",
                    "intensity": 110.0,
                    "staticIntensity": 26.0,
                    "attenuationRadius": 20.0,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#9EB2CC",
                },
                {
                    "id": "auditorium_fill",
                    "position": [0.0, 5.2, 9.6],
                    "zone": "top",
                    "intensity": 55.0,
                    "staticIntensity": 14.0,
                    "attenuationRadius": 19.0,
                    "tintHex": "#DCE6F8",
                    "staticTintHex": "#8FA2BC",
                },
            ],
            "emissiveBindings": [
                {
                    "nodeName": "SideWallLeft_Louvers",
                    "zone": "left",
                    "weight": 0.13,
                    "staticWeight": 0.032,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#8FA4BE",
                },
                {
                    "nodeName": "SideWallRight_Louvers",
                    "zone": "right",
                    "weight": 0.13,
                    "staticWeight": 0.032,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#8FA4BE",
                },
                {
                    "nodeName": "Ceiling_Beams",
                    "zone": "top",
                    "weight": 0.11,
                    "staticWeight": 0.028,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#8CA0BA",
                },
                {
                    "nodeName": "StageApron",
                    "zone": "bottom",
                    "weight": 0.16,
                    "staticWeight": 0.036,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#96AAC4",
                },
                {
                    "nodeName": "Floor_Tiers",
                    "zone": "bottom",
                    "weight": 0.075,
                    "staticWeight": 0.020,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#7E90A8",
                },
                {
                    "nodeName": "Seats_Headrests",
                    "zone": "center",
                    "weight": 0.10,
                    "staticWeight": 0.026,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#8EA2BC",
                },
                {
                    "nodeName": "Balcony_Structure",
                    "zone": "all",
                    "weight": 0.07,
                    "staticWeight": 0.022,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#8496AE",
                },
                {
                    "nodeName": "Balcony_Rail",
                    "zone": "center",
                    "weight": 0.12,
                    "staticWeight": 0.038,
                    "tintHex": "#FFFFFF",
                    "staticTintHex": "#A0B2CA",
                },
                {
                    "nodeName": "Aisle_MicroLights",
                    "zone": "accent",
                    "weight": 0.14,
                    "staticWeight": 0.14,
                    "tintHex": "#E0AA66",
                    "staticTintHex": "#E0AA66",
                    "staticOnly": True,
                },
            ],
        },
    }


def main() -> None:
    meshes, materials = build_architectural_hall()
    verify_six_seat_sightlines(meshes)
    glb_bytes = export_glb(meshes, materials)
    manifest = build_manifest()
    manifest_bytes = (json.dumps(manifest, indent=2, ensure_ascii=False) + "\n").encode("utf-8")

    total_tris = sum(m.triangle_count() for m in meshes)
    assert total_tris <= 20000, f"Triangle budget exceeded: {total_tris}"
    assert len(glb_bytes) < 500 * 1024, f"GLB size budget exceeded: {len(glb_bytes)}"

    OUT_ZIP.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(OUT_ZIP, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        # Deterministic timestamps for reproducible builds
        mi = zipfile.ZipInfo("manifest.json", date_time=(2026, 1, 1, 0, 0, 0))
        mi.compress_type = zipfile.ZIP_DEFLATED
        zf.writestr(mi, manifest_bytes)

        gi = zipfile.ZipInfo("theater.glb", date_time=(2026, 1, 1, 0, 0, 0))
        gi.compress_type = zipfile.ZIP_DEFLATED
        zf.writestr(gi, glb_bytes)

    print(
        f"Generated {OUT_ZIP.relative_to(ROOT)}: "
        f"meshes={len(meshes)}, triangles={total_tris}, "
        f"glb={len(glb_bytes)} bytes, zip={OUT_ZIP.stat().st_size} bytes, "
        f"sightlines=6/6 PASS"
    )


if __name__ == "__main__":
    main()
