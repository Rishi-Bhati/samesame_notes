#!/usr/bin/env bash
# Builds SameSame-notes-<version>-x86_64.AppImage from the jpackage app image of :desktop:app:createDistributable.
# Usage: desktop/packaging/linux/build-appimage.sh <appimagetool> <version> [out-dir]
# Needs no root and no FUSE (appimagetool runs with APPIMAGE_EXTRACT_AND_RUN=1).
set -euo pipefail

tool="$1"
version="$2"
root="$(cd "$(dirname "$0")/../../.." && pwd)"
out="${3:-$root/desktop/app/build/compose/binaries/main/appimage}"
image="$root/desktop/app/build/compose/binaries/main/app/samesame-notes"
[ -x "$image/bin/samesame-notes" ] || { echo "run ./gradlew :desktop:app:createDistributable first" >&2; exit 1; }

appdir="$(mktemp -d)/SameSame-notes.AppDir"
mkdir -p "$appdir"
cp -a "$image/." "$appdir/"
cp "$image/lib/samesame-notes.png" "$appdir/samesame-notes.png"

cat > "$appdir/AppRun" <<'RUN'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
exec "$HERE/bin/samesame-notes" "$@"
RUN
chmod +x "$appdir/AppRun"

cat > "$appdir/samesame-notes.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=SameSame notes
Comment=Open-source notes with handwriting
Exec=samesame-notes %F
Icon=samesame-notes
Categories=Office;
MimeType=application/x-ssnote;application/x-sdocx;
Terminal=false
X-AppImage-Version=$version
DESKTOP

mkdir -p "$out"
ARCH=x86_64 APPIMAGE_EXTRACT_AND_RUN=1 "$tool" --no-appstream "$appdir" "$out/SameSame-notes-$version-x86_64.AppImage"
rm -rf "$(dirname "$appdir")"
echo "$out/SameSame-notes-$version-x86_64.AppImage"
