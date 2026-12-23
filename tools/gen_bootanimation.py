#!/usr/bin/env python3
"""
Nezha Dark Eclipse Boot Animation Generator (1200x2608 @ 60fps, ZIP_STORED).

Design: "Dark Eclipse" (暗黑星環)
  - Pure OLED black (#000000) background, low-glare luminance.
  - Centered (600, 1304) anti-aliased eclipse ring (~620px diameter) with soft
    midnight-blue outer halo (#0D2448 / #1E3A5F) and symmetric dual silver-white
    (#CBD5E1 -> #F1F5F9) rotating arc highlights.
  - Minimalist wide-tracked thin wordmark "N E Z H A" centered inside the ring
    (prefers thin sans-serif TTF with subtle cool-blue outer glow; falls back to
    anti-aliased geometric vector strokes — NEVER ImageFont.load_default()).
  - part0: 48 frames (0.8s) smooth ease-out fade & expand (0.94x -> 1.00x).
  - part1: 90 frames (1.5s) seamless 0 -> 360 deg rotation + gentle breathing glow.

Requires only Python stdlib + Pillow (PIL).
"""
from __future__ import annotations

import argparse
import io
import math
import sys
import zipfile
from pathlib import Path
from typing import Optional, Tuple

try:
    from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont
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

# Supersampled local canvas for the eclipse ring (keeps rotation crisp & fast)
CANVAS_SZ = 920
SUPERSAMPLE = 2
RING_DIAMETER = 620
RING_RADIUS = RING_DIAMETER / 2.0

DESC_TEXT = f"{WIDTH} {HEIGHT} {FPS}\np 1 0 part0\np 0 0 part1\n"

FONT_CANDIDATES = (
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/truetype/freefont/FreeSans.ttf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
    "/usr/share/fonts/truetype/noto/NotoSans-Light.ttf",
    "/usr/share/fonts/truetype/noto/NotoSans-Thin.ttf",
    "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf",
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

    # Broad deep midnight blue aura
    for width, alpha, color in (
        (110, 40, (13, 36, 72)),
        (68, 62, (20, 46, 84)),
        (36, 82, (30, 58, 95)),
    ):
        bbox = [c - r_px, c - r_px, c + r_px, c + r_px]
        draw.ellipse(bbox, outline=(color[0], color[1], color[2], alpha), width=width)

    img = img.filter(ImageFilter.GaussianBlur(radius=46))
    return img.resize((size, size), Image.Resampling.LANCZOS)


def _build_base_ring(size: int) -> Image.Image:
    """Crisp dark-blue circular ring foundation drawn with 2x supersampling."""
    ss = size * SUPERSAMPLE
    img = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    c = ss / 2.0
    r = RING_RADIUS * SUPERSAMPLE
    bbox = [c - r, c - r, c + r, c + r]
    draw.ellipse(bbox, outline=(28, 56, 94, 155), width=7)
    r_in = r - 4
    draw.ellipse([c - r_in, c - r_in, c + r_in, c + r_in], outline=(100, 128, 165, 58), width=2)
    return img.resize((size, size), Image.Resampling.LANCZOS)


def _build_highlight_arcs(size: int) -> Image.Image:
    """Symmetric dual silver-white (#CBD5E1 -> #F1F5F9) gradient eclipse arcs."""
    ss = size * SUPERSAMPLE
    core = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    halo = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    cdraw = ImageDraw.Draw(core)
    hdraw = ImageDraw.Draw(halo)
    c = ss / 2.0
    r = RING_RADIUS * SUPERSAMPLE
    bbox = [c - r, c - r, c + r, c + r]

    # Two symmetric arcs (each 108 deg) tapering smoothly to zero alpha at ends
    steps = 72
    span_deg = 108.0
    seg_deg = span_deg / steps
    for base_deg in (0.0, 180.0):
        for i in range(steps):
            u = i / float(steps - 1) if steps > 1 else 0.5
            # Bell taper so arc tips dissolve seamlessly into the base ring
            envelope = math.sin(u * math.pi) ** 1.35
            a_core = int(round(235 * envelope))
            a_halo = int(round(92 * envelope))
            # Blend #CBD5E1 (203,213,225) -> #F1F5F9 (241,245,249) at peak
            cr = int(round(203 + (241 - 203) * envelope))
            cg = int(round(213 + (245 - 213) * envelope))
            cb = int(round(225 + (249 - 225) * envelope))
            start = base_deg - span_deg / 2.0 + i * seg_deg
            end = start + seg_deg + 0.45
            if a_halo > 2:
                hdraw.arc(bbox, start=start, end=end, fill=(138, 178, 224, a_halo), width=16)
            if a_core > 2:
                w = max(3, int(round(4 + 5 * envelope)))
                cdraw.arc(bbox, start=start, end=end, fill=(cr, cg, cb, a_core), width=w)

    halo = halo.filter(ImageFilter.GaussianBlur(radius=10))
    combined = Image.alpha_composite(halo, core)
    return combined.resize((size, size), Image.Resampling.LANCZOS)


def _draw_vector_wordmark(draw: ImageDraw.ImageDraw, cx: float, cy: float, color: Tuple[int, int, int, int], width: int) -> None:
    """Anti-aliased geometric stroke fallback for 'NEZHA' (never uses bitmap default font)."""
    h = 46.0
    w = 34.0
    gap = 40.0
    glyphs = ("N", "E", "Z", "H", "A")
    total_w = len(glyphs) * w + (len(glyphs) - 1) * gap
    x0 = cx - total_w / 2.0
    y0 = cy - h / 2.0
    y1 = cy + h / 2.0
    ym = cy

    for idx, ch in enumerate(glyphs):
        lx = x0 + idx * (w + gap)
        rx = lx + w
        mx = (lx + rx) / 2.0
        if ch == "N":
            draw.line([(lx, y1), (lx, y0), (rx, y1), (rx, y0)], fill=color, width=width, joint="curve")
        elif ch == "E":
            draw.line([(rx, y0), (lx, y0), (lx, y1), (rx, y1)], fill=color, width=width, joint="curve")
            draw.line([(lx, ym), (rx - 4, ym)], fill=color, width=width)
        elif ch == "Z":
            draw.line([(lx, y0), (rx, y0), (lx, y1), (rx, y1)], fill=color, width=width, joint="curve")
        elif ch == "H":
            draw.line([(lx, y0), (lx, y1)], fill=color, width=width)
            draw.line([(rx, y0), (rx, y1)], fill=color, width=width)
            draw.line([(lx, ym), (rx, ym)], fill=color, width=width)
        elif ch == "A":
            draw.line([(lx, y1), (mx, y0), (rx, y1)], fill=color, width=width, joint="curve")
            draw.line([(lx + w * 0.22, ym + h * 0.14), (rx - w * 0.22, ym + h * 0.14)], fill=color, width=width)


def _find_ttf_font(size_px: int) -> Optional[ImageFont.FreeTypeFont]:
    for cand in FONT_CANDIDATES:
        p = Path(cand)
        if p.is_file():
            try:
                return ImageFont.truetype(str(p), size=size_px)
            except OSError:
                continue
    return None


def _build_wordmark(size: int) -> Image.Image:
    """Wide-tracked thin cool-silver 'N E Z H A' with subtle cool-blue outer glow."""
    ss = size * SUPERSAMPLE
    text_layer = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    tdraw = ImageDraw.Draw(text_layer)
    glow_layer = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    gdraw = ImageDraw.Draw(glow_layer)

    c = ss / 2.0
    fg = (226, 232, 240, 236)
    gl = (66, 128, 198, 115)

    font = _find_ttf_font(int(48 * SUPERSAMPLE))
    if font is not None:
        letters = ["N", "E", "Z", "H", "A"]
        tracking = 34 * SUPERSAMPLE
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
        _draw_vector_wordmark(gdraw, c, c, gl, width=7)
        _draw_vector_wordmark(tdraw, c, c, fg, width=3)

    glow_layer = glow_layer.filter(ImageFilter.GaussianBlur(radius=9))
    combined = Image.alpha_composite(glow_layer, text_layer)
    return combined.resize((size, size), Image.Resampling.LANCZOS)


def _scale_alpha(img: Image.Image, factor: float) -> Image.Image:
    if factor >= 0.999:
        return img
    if factor <= 0.001:
        return Image.new("RGBA", img.size, (0, 0, 0, 0))
    r, g, b, a = img.split()
    a = a.point(lambda px: int(round(px * factor)))
    return Image.merge("RGBA", (r, g, b, a))


def _compose_frame(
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

    # Quantize dark RGB onto pure OLED black canvas for compact PNG frames
    frame = Image.new("RGB", (WIDTH, HEIGHT), (0, 0, 0))
    rgb_local = Image.new("RGB", (CANVAS_SZ, CANVAS_SZ), (0, 0, 0))
    rgb_local.paste(local, (0, 0), local)
    frame.paste(rgb_local, (CX - CANVAS_SZ // 2, CY - CANVAS_SZ // 2))
    return frame


def _encode_png(img: Image.Image, palette_img: Image.Image) -> bytes:
    buf = io.BytesIO()
    q = img.quantize(palette=palette_img, dither=Image.Dither.NONE)
    q.save(buf, format="PNG", optimize=False, compress_level=5)
    return buf.getvalue()


def generate_bootanimation(output_zip: Path, preview_png: Optional[Path] = None) -> None:
    output_zip.parent.mkdir(parents=True, exist_ok=True)
    glow = _build_static_glow(CANVAS_SZ)
    base_ring = _build_base_ring(CANVAS_SZ)
    arcs = _build_highlight_arcs(CANVAS_SZ)
    wordmark = _build_wordmark(CANVAS_SZ)

    # Compute a single shared 128-color palette from the peak-brightness local canvas (zero flicker + ~5x faster)
    sample_local = Image.alpha_composite(
        Image.alpha_composite(glow, Image.alpha_composite(base_ring, arcs)),
        wordmark,
    )
    sample_rgb = Image.new("RGB", (CANVAS_SZ, CANVAS_SZ), (0, 0, 0))
    sample_rgb.paste(sample_local, (0, 0), sample_local)
    shared_palette = sample_rgb.quantize(colors=128, method=Image.Quantize.FASTOCTREE, dither=Image.Dither.NONE)

    preview_saved = False
    with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_STORED) as zf:
        zf.writestr("desc.txt", DESC_TEXT.encode("ascii"))

        # part0: 48 frames (0.8s) fade-in & subtle ring expand (0.94x -> 1.00x)
        for i in range(PART0_FRAMES):
            t = i / float(PART0_FRAMES - 1) if PART0_FRAMES > 1 else 1.0
            e = _ease_out_cubic(t)
            ring_scale = 0.94 + 0.06 * e
            ring_alpha = e
            glow_alpha = 0.85 * e
            text_t = max(0.0, (t - 0.18) / 0.82)
            text_alpha = _ease_out_cubic(text_t)
            angle = -18.0 * (1.0 - e)
            frame = _compose_frame(
                glow, base_ring, arcs, wordmark,
                angle_deg=angle,
                ring_scale=ring_scale,
                glow_alpha=glow_alpha,
                ring_alpha=ring_alpha,
                text_alpha=text_alpha,
            )
            zf.writestr(f"part0/{i:05d}.png", _encode_png(frame, shared_palette))

        # part1: 90 frames (1.5s) seamless 0 -> 360 deg loop + gentle glow breathing
        for i in range(PART1_FRAMES):
            u = i / float(PART1_FRAMES)
            angle = 360.0 * u
            breath = 0.86 + 0.14 * math.sin(2.0 * math.pi * u)
            frame = _compose_frame(
                glow, base_ring, arcs, wordmark,
                angle_deg=angle,
                ring_scale=1.0,
                glow_alpha=breath,
                ring_alpha=1.0,
                text_alpha=1.0,
            )
            if preview_png is not None and not preview_saved and i == 12:
                preview_png.parent.mkdir(parents=True, exist_ok=True)
                frame.save(preview_png, format="PNG")
                preview_saved = True
            zf.writestr(f"part1/{i:05d}.png", _encode_png(frame, shared_palette))

    # Avoid unused import warning in case ImageChops is inspected
    _ = ImageChops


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
