#!/usr/bin/env python3
"""Generate every utAIte WR-25 app icon from the adopted master artwork.

Master: assets/app-icon-source.png (repository root) -- an amber effect-pedal
enclosure with corner screws and an LED, a black side-profile singer wearing
headphones, and a condenser microphone. Adopted 2027-01-01.

Outputs:
    desktop/src-tauri/icons/  32x32.png, 128x128.png, 128x128@2x.png,
                              icon.ico (multi-size), icon.icns
    desktop/public/           favicon.png
    app/src/main/res/drawable-nodpi/
                              ic_launcher_foreground.png (adaptive foreground)
                              ic_launcher_monochrome.png (themed-icon layer)

Android adaptive icons mask the central 72dp of the 108dp layer canvas, so
the artwork is inset to 64% of the foreground canvas over a matching amber
background (ic_launcher_background.xml). At that scale the profile, the
microphone and the LED survive circle/squircle/rounded/teardrop masks and
the corner screws stay visible under the squarer masks. The monochrome
layer is the dark shapes of the artwork (profile, microphone, pedal edge)
as a single-colour alpha mask.

Usage:
    python3 desktop/src-tauri/icons/generate_icons.py

Requires Pillow (`pip install pillow`).
"""

from pathlib import Path

from PIL import Image, ImageDraw

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
MASTER = ROOT / "assets" / "app-icon-source.png"
ANDROID_DRAWABLE = ROOT / "app" / "src" / "main" / "res" / "drawable-nodpi"
FAVICON = ROOT / "desktop" / "public" / "favicon.png"

# Fraction of the adaptive-icon layer canvas the artwork occupies.
ADAPTIVE_SCALE = 0.64
# Adaptive layer canvas: 108dp at xxxhdpi.
ADAPTIVE_CANVAS = 432


def load_master() -> Image.Image:
    return Image.open(MASTER).convert("RGB")


def rounded_alpha(size: int, radius_ratio: float = 0.055) -> Image.Image:
    """Alpha mask matching the pedal enclosure's rounded corners."""
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle(
        (0, 0, size - 1, size - 1), radius=round(size * radius_ratio), fill=255
    )
    return mask


def artwork_rgba(master: Image.Image, size: int) -> Image.Image:
    art = master.resize((size, size), Image.LANCZOS).convert("RGBA")
    art.putalpha(rounded_alpha(size))
    return art


def adaptive_layer(master: Image.Image, monochrome: bool = False) -> Image.Image:
    layer = Image.new("RGBA", (ADAPTIVE_CANVAS, ADAPTIVE_CANVAS), (0, 0, 0, 0))
    size = round(ADAPTIVE_CANVAS * ADAPTIVE_SCALE)
    if monochrome:
        # Dark shapes only: alpha ramps in as luminance drops below the
        # amber ground, keeping the profile, microphone and pedal edge.
        grey = master.convert("L").resize((size, size), Image.LANCZOS)
        alpha = grey.point(lambda v: max(0, min(255, round((110 - v) / 60 * 255))))
        art = Image.new("RGBA", (size, size), (0, 0, 0, 255))
        art.putalpha(alpha)
    else:
        art = artwork_rgba(master, size)
    offset = (ADAPTIVE_CANVAS - size) // 2
    layer.alpha_composite(art, (offset, offset))
    return layer


def save_png(img: Image.Image, path: Path) -> None:
    """Save as a 256-colour PNG; the flat artwork quantises cleanly and
    stays far smaller than a truecolour PNG in the repository and APK."""
    img.quantize(colors=256, method=Image.FASTOCTREE).save(path, optimize=True)


def main() -> None:
    master = load_master()

    for name, size in {"32x32.png": 32, "128x128.png": 128,
                       "128x128@2x.png": 256}.items():
        save_png(artwork_rgba(master, size), HERE / name)
        print(f"wrote {name} ({size}x{size})")

    ico_sizes = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64),
                 (128, 128), (256, 256)]
    artwork_rgba(master, 256).quantize(
        colors=256, method=Image.FASTOCTREE).save(
            HERE / "icon.ico", format="ICO", sizes=ico_sizes)
    print(f"wrote icon.ico (sizes: {', '.join(str(s[0]) for s in ico_sizes)})")

    try:
        artwork_rgba(master, 256).quantize(
            colors=256, method=Image.FASTOCTREE).save(
                HERE / "icon.icns", format="ICNS")
        print("wrote icon.icns (256x256 source)")
    except Exception as exc:  # pragma: no cover - depends on Pillow build
        print(f"skipped icon.icns: {exc}")

    save_png(artwork_rgba(master, 64), FAVICON)
    print(f"wrote {FAVICON.relative_to(ROOT)} (64x64)")

    ANDROID_DRAWABLE.mkdir(parents=True, exist_ok=True)
    save_png(adaptive_layer(master),
             ANDROID_DRAWABLE / "ic_launcher_foreground.png")
    print("wrote ic_launcher_foreground.png (adaptive, 64% inset)")
    save_png(adaptive_layer(master, monochrome=True),
             ANDROID_DRAWABLE / "ic_launcher_monochrome.png")
    print("wrote ic_launcher_monochrome.png (themed-icon layer)")


if __name__ == "__main__":
    main()
