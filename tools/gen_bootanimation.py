#!/usr/bin/env python3
"""
Nezha Dark Eclipse Boot Animation Generator (1200x2608 @ 60fps, ZIP_STORED).

Design: "Dark Eclipse" (暗黑星環 · Flagship Edition)
  - Pure OLED black (#000000) background, low-glare luxury luminance.
  - Centered (600, 1304) anti-aliased eclipse ring (~620px diameter) with deep
    midnight-blue atmospheric halo (#0D2448 / #1E3A5F), symmetric dual silver-white
    (#CBD5E1 -> #F8FAFC) rotating eclipse arcs, and ice-blue specular corona peaks.
  - Precision hairline wide-tracked "N E Z H A" wordmark centered inside the ring
    (prefers authentic Thin/Light TTF if present; otherwise renders 2x-supersampled
    hairline geometric vector typography — NEVER thick regular fonts or load_default()).
  - part0: 48 frames (0.8s) smooth ease-out fade & expand (0.94x -> 1.00x).
  - part1: 90 frames (1.5s) seamless 0 -> 360 deg rotation + gentle breathing glow.
  - Fast local-patch palette quantization: only quantizes the active 920x920 center
    patch and pastes directly into a pre-indexed 1200x2608 P-mode black template (~5x faster).

Requires only Python stdlib + Pillow (PIL).
"""
from __future__ import annotations

import argparse
import io
import math
import sys
from concurrent.futures import ThreadPoolExecutor
import os
import struct
import zlib
import zipfile
from pathlib import Path
from typing import List, Optional, Tuple

try:
    from PIL import Image, ImageDraw, ImageFilter, ImageFont
except ImportError as exc:
    raise SystemExit(
        "[bootanim] Missing Pillow (PIL). Install via: sudo apt install -y python3-pil"
    ) from exc

WIDTH = 1200
HEIGHT = 2608
FPS = 60
CX = WIDTH // 2
CY = HEIGHT // 2

PART0_FRAMES = 48
PART1_FRAMES = 90

# Supersampled local canvas for the 620px eclipse ring + soft outer corona
CANVAS_SZ = 780
SUPERSAMPLE = 2
RING_DIAMETER = 620
RING_RADIUS = RING_DIAMETER / 2.0

DESC_TEXT = f"{WIDTH} {HEIGHT} {FPS}\np 1 0 part0\np 0 0 part1\n"

# Only select genuinely thin/light fonts; otherwise our 2x-supersampled hairline
# geometric vector wordmark produces a far cleaner luxury flagship aesthetic.
THIN_FONT_CANDIDATES = (
    "/usr/share/fonts/truetype/noto/NotoSans-Thin.ttf",
    "/usr/share/fonts/truetype/noto/NotoSans-Light.ttf",
    "/usr/share/fonts/truetype/roboto/unhinted/RobotoTTF/Roboto-Thin.ttf",
    "/usr/share/fonts/truetype/roboto/unhinted/RobotoTTF/Roboto-Light.ttf",
)


def _ease_out_cubic(t: float) -> float:
    t = max(0.0, min(1.0, t))
    return 1.0 - (1.0 - t) ** 3


def _build_static_glow(size: int) -> Image.Image:
    """Soft low-brightness midnight-blue atmospheric halo (#0D2448 / #1E3A5F)."""
    ss = size * 2
    img = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    c = ss / 2.0
    r_px = RING_RADIUS * 2.0

    for width, alpha, color in (
        (116, 38, (11, 31, 66)),
        (70, 64, (18, 45, 86)),
        (34, 88, (32, 66, 112)),
    ):
        bbox = [c - r_px, c - r_px, c + r_px, c + r_px]
        draw.ellipse(bbox, outline=(color[0], color[1], color[2], alpha), width=width)

    img = img.filter(ImageFilter.GaussianBlur(radius=42))
    return img.resize((size, size), Image.Resampling.LANCZOS)


def _build_base_ring(size: int) -> Image.Image:
    """Crisp dark-blue circular ring foundation drawn with 2x supersampling."""
    ss = size * SUPERSAMPLE
    img = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    c = ss / 2.0
    r = RING_RADIUS * SUPERSAMPLE
    bbox = [c - r, c - r, c + r, c + r]
    draw.ellipse(bbox, outline=(26, 54, 94, 165), width=6)
    r_in = r - 5
    draw.ellipse([c - r_in, c - r_in, c + r_in, c + r_in], outline=(96, 132, 178, 56), width=2)
    return img.resize((size, size), Image.Resampling.LANCZOS)


def _build_highlight_arcs(size: int) -> Image.Image:
    """Symmetric dual silver-white (#CBD5E1 -> #F8FAFC) eclipse arcs with specular corona peak."""
    ss = size * SUPERSAMPLE
    core = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    halo = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    cdraw = ImageDraw.Draw(core)
    hdraw = ImageDraw.Draw(halo)
    c = ss / 2.0
    r = RING_RADIUS * SUPERSAMPLE
    bbox = [c - r, c - r, c + r, c + r]

    steps = 80
    span_deg = 114.0
    seg_deg = span_deg / steps
    for base_deg in (0.0, 180.0):
        for i in range(steps):
            u = i / float(steps - 1) if steps > 1 else 0.5
            s = math.sin(u * math.pi)
            envelope = s ** 1.4
            peak = s ** 6.0  # Sharp specular crest at arc center
            a_core = int(round(244 * envelope))
            a_halo = int(round(108 * envelope + 46 * peak))
            cr = int(round(203 + (248 - 203) * envelope))
            cg = int(round(213 + (250 - 213) * envelope))
            cb = int(round(225 + (252 - 225) * envelope))
            start = base_deg - span_deg / 2.0 + i * seg_deg
            end = start + seg_deg + 0.45
            if a_halo > 2:
                hw = int(round(15 + 9 * peak))
                hdraw.arc(bbox, start=start, end=end, fill=(116, 174, 238, min(255, a_halo)), width=hw)
            if a_core > 2:
                w = max(2, int(round(3 + 5.5 * envelope + 1.5 * peak)))
                cdraw.arc(bbox, start=start, end=end, fill=(cr, cg, cb, a_core), width=w)

    halo = halo.filter(ImageFilter.GaussianBlur(radius=12))
    combined = Image.alpha_composite(halo, core)
    return combined.resize((size, size), Image.Resampling.LANCZOS)


def _draw_hairline_wordmark(
    draw: ImageDraw.ImageDraw,
    cx: float,
    cy: float,
    color: Tuple[int, int, int, int],
    stroke_w: int,
) -> None:
    """Precision 2x-supersampled luxury hairline geometric typography for 'N E Z H A'."""
    h = 74.0
    w = 52.0
    gap = 78.0
    glyphs = ("N", "E", "Z", "H", "A")
    total_w = len(glyphs) * w + (len(glyphs) - 1) * gap
    x0 = cx - total_w / 2.0
    y0 = cy - h / 2.0
    y1 = cy + h / 2.0
    ym = cy - h * 0.02

    for idx, ch in enumerate(glyphs):
        lx = x0 + idx * (w + gap)
        rx = lx + w
        mx = (lx + rx) / 2.0
        if ch == "N":
            draw.line([(lx, y1), (lx, y0), (rx, y1), (rx, y0)], fill=color, width=stroke_w, joint="curve")
        elif ch == "E":
            draw.line([(rx - 2, y0), (lx, y0), (lx, y1), (rx, y1)], fill=color, width=stroke_w, joint="curve")
            draw.line([(lx, ym), (rx - w * 0.16, ym)], fill=color, width=stroke_w)
        elif ch == "Z":
            draw.line([(lx, y0), (rx, y0), (lx, y1), (rx, y1)], fill=color, width=stroke_w, joint="curve")
        elif ch == "H":
            draw.line([(lx, y0), (lx, y1)], fill=color, width=stroke_w)
            draw.line([(rx, y0), (rx, y1)], fill=color, width=stroke_w)
            draw.line([(lx, ym), (rx, ym)], fill=color, width=stroke_w)
        elif ch == "A":
            draw.line([(lx, y1), (mx, y0), (rx, y1)], fill=color, width=stroke_w, joint="curve")
            bar_y = y0 + h * 0.64
            inset = w * 0.18
            draw.line([(lx + inset, bar_y), (rx - inset, bar_y)], fill=color, width=stroke_w)


def _find_thin_ttf(size_px: int) -> Optional[ImageFont.FreeTypeFont]:
    for cand in THIN_FONT_CANDIDATES:
        p = Path(cand)
        if p.is_file():
            try:
                return ImageFont.truetype(str(p), size=size_px)
            except OSError:
                continue
    return None


def _build_wordmark(size: int) -> Image.Image:
    """Wide-tracked hairline cool-silver 'N E Z H A' with subtle ice-blue outer glow."""
    ss = size * SUPERSAMPLE
    text_layer = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    tdraw = ImageDraw.Draw(text_layer)
    glow_layer = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    gdraw = ImageDraw.Draw(glow_layer)

    c = ss / 2.0
    fg = (232, 238, 246, 238)
    gl = (72, 142, 220, 118)

    font = _find_thin_ttf(int(44 * SUPERSAMPLE))
    if font is not None:
        letters = ["N", "E", "Z", "H", "A"]
        tracking = 38 * SUPERSAMPLE
        widths = []
        max_h = 0
        for ch in letters:
            bb = font.getbbox(ch)
            widths.append(bb[2] - bb[0])
            max_h = max(max_h, bb[3] - bb[1])
        total_w = sum(widths) + tracking * (len(letters) - 1)
        x = c - total_w / 2.0
        for ch, lw in zip(letters, widths):
            bb = font.getbbox(ch)
            pos = (x - bb[0], c - max_h / 2.0 - bb[1])
            gdraw.text(pos, ch, font=font, fill=gl)
            tdraw.text(pos, ch, font=font, fill=fg)
            x += lw + tracking
    else:
        _draw_hairline_wordmark(gdraw, c, c, gl, stroke_w=10)
        _draw_hairline_wordmark(tdraw, c, c, fg, stroke_w=4)

    glow_layer = glow_layer.filter(ImageFilter.GaussianBlur(radius=11))
    combined = Image.alpha_composite(glow_layer, text_layer)
    return combined.resize((size, size), Image.Resampling.LANCZOS)


def _scale_alpha(img: Image.Image, factor: float) -> Image.Image:
    if factor >= 0.999:
        return img
    if factor <= 0.001:
        return Image.new("RGBA", img.size, (0, 0, 0, 0))
    r, g, b, a = img.split()
    lut = [int(round(px * factor)) for px in range(256)]
    a = a.point(lut)
    return Image.merge("RGBA", (r, g, b, a))


def _compose_local_patch(
    glow_img: Image.Image,
    base_ring: Image.Image,
    arcs_img: Image.Image,
    wordmark: Image.Image,
    angle_deg: float,
    ring_scale: float,
    glow_alpha: float,
    ring_alpha: float,
    text_alpha: float,
) -> Image.Image:
    """Render only the active center patch onto pure OLED black RGB."""
    local = Image.new("RGBA", (CANVAS_SZ, CANVAS_SZ), (0, 0, 0, 0))

    if glow_alpha > 0.01:
        local = Image.alpha_composite(local, _scale_alpha(glow_img, glow_alpha))

    if ring_alpha > 0.01:
        rot_arcs = arcs_img.rotate(-angle_deg, resample=Image.Resampling.BICUBIC, expand=False)
        ring_mix = Image.alpha_composite(base_ring, rot_arcs)
        if abs(ring_scale - 1.0) > 0.001:
            ns = max(1, int(round(CANVAS_SZ * ring_scale)))
            scaled = ring_mix.resize((ns, ns), Image.Resampling.LANCZOS)
            layer = Image.new("RGBA", (CANVAS_SZ, CANVAS_SZ), (0, 0, 0, 0))
            off = (CANVAS_SZ - ns) // 2
            layer.paste(scaled, (off, off), scaled)
            ring_mix = layer
        local = Image.alpha_composite(local, _scale_alpha(ring_mix, ring_alpha))

    if text_alpha > 0.01:
        local = Image.alpha_composite(local, _scale_alpha(wordmark, text_alpha))

    rgb_local = Image.new("RGB", (CANVAS_SZ, CANVAS_SZ), (0, 0, 0))
    rgb_local.paste(local, (0, 0), local)
    return rgb_local


def _png_chunk(tag: bytes, data: bytes) -> bytes:
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)


def _find_black_palette_index(palette_img: Image.Image) -> int:
    pal = palette_img.getpalette() or [0, 0, 0]
    best_idx = 0
    best_dist = 1 << 30
    for idx in range(min(256, len(pal) // 3)):
        r, g, b = pal[idx * 3], pal[idx * 3 + 1], pal[idx * 3 + 2]
        d = r * r + g * g + b * b
        if d == 0:
            return idx
        if d < best_dist:
            best_dist = d
            best_idx = idx
    return best_idx


class _FastIndexedPngAssembler:
    """
    Ultra-fast 1200x2608 8-bit PLTE PNG encoder using filter=0 (None) scanlines.
    Precomputes the 1,828 pure-black top/bottom rows and 420-px left/right black margins
    once, avoiding 3.13M-pixel libpng multi-filter passes on every frame (~5x faster & smaller).
    """

    def __init__(self, shared_palette: Image.Image) -> None:
        self.shared_palette = shared_palette
        black_idx = _find_black_palette_index(shared_palette)
        raw_pal = bytes((shared_palette.getpalette() or [0, 0, 0])[:768])
        if len(raw_pal) < 768:
            raw_pal = raw_pal + b"\x00" * (768 - len(raw_pal))

        ihdr = struct.pack(">IIBBBBB", WIDTH, HEIGHT, 8, 3, 0, 0, 0)
        self.header_prefix = b"\x89PNG\r\n\x1a\n" + _png_chunk(b"IHDR", ihdr) + _png_chunk(b"PLTE", raw_pal)
        self.iend_suffix = _png_chunk(b"IEND", b"")

        top_rows = CY - CANVAS_SZ // 2
        bot_rows = HEIGHT - top_rows - CANVAS_SZ
        left_px = CX - CANVAS_SZ // 2
        right_px = WIDTH - left_px - CANVAS_SZ

        black_byte = bytes([black_idx])
        full_black_scanline = b"\x00" + black_byte * WIDTH
        self.top_block = full_black_scanline * top_rows
        self.bot_block = full_black_scanline * bot_rows
        self.row_prefix = b"\x00" + black_byte * left_px
        self.row_suffix = black_byte * right_px

    def encode_patch(self, rgb_local: Image.Image) -> bytes:
        q_local = rgb_local.quantize(palette=self.shared_palette, dither=Image.Dither.NONE)
        raw = q_local.tobytes()
        stride = CANVAS_SZ
        pre = self.row_prefix
        suf = self.row_suffix
        mid_rows: List[bytes] = [self.top_block]
        for y in range(0, len(raw), stride):
            mid_rows.append(pre + raw[y : y + stride] + suf)
        mid_rows.append(self.bot_block)
        compressed = zlib.compress(b"".join(mid_rows), level=6)
        return self.header_prefix + _png_chunk(b"IDAT", compressed) + self.iend_suffix


def generate_bootanimation(output_zip: Path, preview_png: Optional[Path] = None) -> None:
    output_zip.parent.mkdir(parents=True, exist_ok=True)
    glow = _build_static_glow(CANVAS_SZ)
    base_ring = _build_base_ring(CANVAS_SZ)
    arcs = _build_highlight_arcs(CANVAS_SZ)
    wordmark = _build_wordmark(CANVAS_SZ)

    sample_local = Image.alpha_composite(
        Image.alpha_composite(glow, Image.alpha_composite(base_ring, arcs)),
        wordmark,
    )
    sample_rgb = Image.new("RGB", (CANVAS_SZ, CANVAS_SZ), (0, 0, 0))
    sample_rgb.paste(sample_local, (0, 0), sample_local)
    shared_palette = sample_rgb.quantize(colors=128, method=Image.Quantize.FASTOCTREE, dither=Image.Dither.NONE)
    assembler = _FastIndexedPngAssembler(shared_palette)

    specs: List[Tuple[str, float, float, float, float, float, bool]] = []
    for i in range(PART0_FRAMES):
        t = i / float(PART0_FRAMES - 1) if PART0_FRAMES > 1 else 1.0
        e = _ease_out_cubic(t)
        text_t = max(0.0, (t - 0.18) / 0.82)
        specs.append((
            f"part0/{i:05d}.png",
            -18.0 * (1.0 - e),
            0.94 + 0.06 * e,
            0.85 * e,
            e,
            _ease_out_cubic(text_t),
            False,
        ))

    for i in range(PART1_FRAMES):
        u = i / float(PART1_FRAMES)
        specs.append((
            f"part1/{i:05d}.png",
            360.0 * u,
            1.0,
            0.86 + 0.14 * math.sin(2.0 * math.pi * u),
            1.0,
            1.0,
            preview_png is not None and i == 12,
        ))

    def _render_one(spec: Tuple[str, float, float, float, float, float, bool]) -> Tuple[str, bytes]:
        name, angle, r_scale, g_alpha, r_alpha, t_alpha, save_prev = spec
        patch = _compose_local_patch(
            glow, base_ring, arcs, wordmark,
            angle_deg=angle,
            ring_scale=r_scale,
            glow_alpha=g_alpha,
            ring_alpha=r_alpha,
            text_alpha=t_alpha,
        )
        if save_prev and preview_png is not None:
            preview_png.parent.mkdir(parents=True, exist_ok=True)
            full_rgb = Image.new("RGB", (WIDTH, HEIGHT), (0, 0, 0))
            full_rgb.paste(patch, (CX - CANVAS_SZ // 2, CY - CANVAS_SZ // 2))
            full_rgb.save(preview_png, format="PNG")
        return name, assembler.encode_patch(patch)

    workers = max(2, min(8, os.cpu_count() or 2))
    with ThreadPoolExecutor(max_workers=workers) as pool:
        rendered = list(pool.map(_render_one, specs))

    with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_STORED) as zf:
        zf.writestr("desc.txt", DESC_TEXT.encode("ascii"))
        for name, png_bytes in rendered:
            zf.writestr(name, png_bytes)


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate Nezha Dark Eclipse bootanimation.zip (1200x2608@60fps)")
    parser.add_argument("--output", "-o", required=True, help="Output bootanimation.zip path")
    parser.add_argument("--preview", "-p", default="", help="Optional preview PNG path")
    args = parser.parse_args()

    out_path = Path(args.output)
    prev_path = Path(args.preview) if args.preview else None
    generate_bootanimation(out_path, prev_path)
    sz_mb = out_path.stat().st_size / (1024 * 1024)
    print(f"[bootanim] Generated {out_path} ({sz_mb:.2f} MB, {WIDTH}x{HEIGHT}@{FPS}fps, ZIP_STORED, part0={PART0_FRAMES}, part1={PART1_FRAMES})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
