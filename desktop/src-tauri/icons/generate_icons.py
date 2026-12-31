#!/usr/bin/env python3
"""Generate the utAIte WR-25 desktop icons.

Design follows the Android launcher icon
(app/src/main/res/drawable/ic_launcher_foreground.xml +
ic_launcher_background.xml): six purple waveform bars on a white ground,
no text. Bar geometry and colours are copied from that vector drawable
(108x108 viewport, bars 6 wide, vertically centred on y=54).

Outputs (next to this script):
    32x32.png, 128x128.png, 128x128@2x.png (256x256), icon.ico (multi-size),
    icon.icns (only if Pillow can write it; optional for a Windows build)

Usage:
    python3 generate_icons.py

Requires Pillow (`pip install pillow`).
"""

from pathlib import Path

from PIL import Image, ImageDraw

HERE = Path(__file__).resolve().parent

# (x, y, width, height, colour) in the Android drawable's 108x108 viewport.
BARS = [
    (22, 44, 6, 20, "#C4B5FD"),
    (33, 36, 6, 36, "#A78BFA"),
    (44, 26, 6, 56, "#7C3AED"),
    (55, 32, 6, 44, "#7C3AED"),
    (66, 40, 6, 28, "#A78BFA"),
    (77, 47, 6, 14, "#C4B5FD"),
]
BACKGROUND = "#FFFFFF"
VIEWPORT = 108

# Draw large, then downscale with LANCZOS so small sizes stay smooth.
SUPERSAMPLE = 1024


def render(size: int) -> Image.Image:
    scale = SUPERSAMPLE / VIEWPORT
    img = Image.new("RGB", (SUPERSAMPLE, SUPERSAMPLE), BACKGROUND)
    draw = ImageDraw.Draw(img)
    for x, y, w, h, colour in BARS:
        draw.rectangle(
            [x * scale, y * scale, (x + w) * scale - 1, (y + h) * scale - 1],
            fill=colour,
        )
    if size == SUPERSAMPLE:
        return img
    return img.resize((size, size), Image.LANCZOS)


def main() -> None:
    pngs = {
        "32x32.png": 32,
        "128x128.png": 128,
        "128x128@2x.png": 256,
    }
    for name, size in pngs.items():
        render(size).save(HERE / name)
        print(f"wrote {name} ({size}x{size})")

    # Multi-size Windows icon. Pillow embeds each requested size.
    ico_sizes = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64),
                 (128, 128), (256, 256)]
    render(256).save(HERE / "icon.ico", format="ICO", sizes=ico_sizes)
    print(f"wrote icon.ico (sizes: {', '.join(str(s[0]) for s in ico_sizes)})")

    # macOS icon is optional for the Windows build; write it when supported.
    try:
        render(512).save(HERE / "icon.icns", format="ICNS")
        print("wrote icon.icns (512x512 source)")
    except Exception as exc:  # pragma: no cover - depends on Pillow build
        print(f"skipped icon.icns: {exc}")


if __name__ == "__main__":
    main()
