"""Generates the spike's static assets (run from the repo root): the fixture note with an image, PWA icons and the
fallback font subsets. Outputs go to spikes/web-wasm/app/src/wasmJsMain/resources/."""
import os, subprocess, sys, zipfile
from PIL import Image

out = "spikes/web-wasm/app/src/wasmJsMain/resources"
os.makedirs(f"{out}/fixtures", exist_ok=True)
os.makedirs(f"{out}/fonts", exist_ok=True)
os.makedirs(f"{out}/icons", exist_ok=True)

# Fixture: the desktop test note + one image in media/.
src = "core/document/src/desktopTest/resources/fixtures/ssnote/sample.ssnote"
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(f"{out}/fixtures/spike.ssnote", "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write("branding/promo/screenshots/handwriting.jpg", "media/handwriting.jpg")

# PWA icons.
logo = Image.open("branding/logo.png").convert("RGB")
for s in (192, 512):
    logo.resize((s, s), Image.LANCZOS).save(f"{out}/icons/icon-{s}.png", optimize=True)

# Fonts: Devanagari as is; Japanese subset (kana + the kanji used in tests) from Noto Sans CJK JP.
subprocess.run(["cp", "/usr/share/fonts/noto/NotoSansDevanagari-Regular.ttf", f"{out}/fonts/"], check=True)
text = "日本語入力変換漢字東京今日天気確認テスト" + "".join(chr(c) for c in range(0x3040, 0x3100)) + "".join(chr(c) for c in range(0x30A0, 0x3100))
subprocess.run([sys.executable, "-m", "fontTools.subset", "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc", "--font-number=0",
                f"--text={text}", f"--output-file={out}/fonts/NotoSansJP-subset.otf"], check=True)
