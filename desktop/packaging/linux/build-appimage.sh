#!/usr/bin/env bash
# Builds SameSame-notes-<version>-x86_64.AppImage from the jpackage app image of :desktop:app:createDistributable.
# Normally run by `./gradlew :desktop:app:packageAppImage`, which downloads the pinned, sha256-checked appimagetool
# and AppImage runtime (versions in gradle/libs.versions.toml) and passes them in.
# Usage: desktop/packaging/linux/build-appimage.sh <appimagetool> <version> [out-dir] [runtime-file] [app-image-dir]
# Needs no root and no FUSE (appimagetool runs with APPIMAGE_EXTRACT_AND_RUN=1).
set -euo pipefail

tool="$1"
version="$2"
root="$(cd "$(dirname "$0")/../../.." && pwd)"
out="${3:-$root/desktop/app/build/compose/binaries/main/appimage}"
runtime="${4:-}"
image="${5:-$root/desktop/app/build/compose/binaries/main/app/samesame-notes}"
[ -x "$image/bin/samesame-notes" ] || { echo "run ./gradlew :desktop:app:createDistributable first" >&2; exit 1; }

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
appdir="$work/SameSame-notes.AppDir"
mkdir -p "$appdir"
cp -a "$image/." "$appdir/"
cp "$image/lib/samesame-notes.png" "$appdir/samesame-notes.png"
ln -s samesame-notes.png "$appdir/.DirIcon"

cat > "$appdir/AppRun" <<'RUN'
#!/bin/sh
HERE="$(dirname "$(readlink -f "$0")")"
exec "$HERE/bin/samesame-notes" "$@"
RUN
chmod +x "$appdir/AppRun"

# Same MIME types the deb/rpm register through jpackage file associations (DesktopApplicationConventionPlugin).
desktop_entry() {
  cat <<DESKTOP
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
}
desktop_entry > "$appdir/samesame-notes.desktop"
mkdir -p "$appdir/usr/share/applications" "$appdir/usr/share/mime/packages"
desktop_entry > "$appdir/usr/share/applications/samesame-notes.desktop"
cat > "$appdir/usr/share/mime/packages/samesame-notes.xml" <<'MIME'
<?xml version="1.0" encoding="UTF-8"?>
<mime-info xmlns="http://www.freedesktop.org/standards/shared-mime-info">
  <mime-type type="application/x-ssnote">
    <comment>SameSame note</comment>
    <glob pattern="*.ssnote"/>
  </mime-type>
  <mime-type type="application/x-sdocx">
    <comment>SDOCX note document</comment>
    <glob pattern="*.sdocx"/>
  </mime-type>
</mime-info>
MIME

runtime_args=()
[ -n "$runtime" ] && runtime_args=(--runtime-file "$runtime")

mkdir -p "$out"
target="$out/SameSame-notes-$version-x86_64.AppImage"
ARCH=x86_64 APPIMAGE_EXTRACT_AND_RUN=1 "$tool" --no-appstream "${runtime_args[@]}" "$appdir" "$target"
echo "$target"
