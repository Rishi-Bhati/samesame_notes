#!/usr/bin/env bash
# Ad-hoc signs the jpackage app bundle of :desktop:app:createDistributable and wraps it as .zip and/or .dmg.
# Normally run by `./gradlew :desktop:app:packageMacZip :desktop:app:packageMacDmg` (see MacPackaging.kt), which passes
# the arguments in. macOS only (codesign, ditto, hdiutil).
# Usage: desktop/packaging/macos/package-mac.sh <app-dir> <version> <arch: arm64|x86_64> <out-dir> <zip|dmg> <bundle-name>
#   <app-dir> is createDistributable's output directory; it must hold exactly one .app (jpackage names it after the
#   package name, e.g. samesame-notes.app). The bundle is shipped as "<bundle-name>.app" (e.g. "SameSame notes.app").
#
# Unsigned alpha: the bundle is ad-hoc signed (`codesign -s -`) because Apple silicon refuses to run unsigned code;
# users still open the first launch with right-click > Open (docs: release notes).
set -euo pipefail

app_dir="$1"
version="$2"
arch="$3"
out="$4"
kind="$5"
bundle_name="$6"

shopt -s nullglob
bundles=("$app_dir"/*.app)
shopt -u nullglob
[ "${#bundles[@]}" -eq 1 ] && [ -d "${bundles[0]}/Contents/MacOS" ] || {
  echo "run ./gradlew :desktop:app:createDistributable first (need exactly one .app in $app_dir, found ${#bundles[@]})" >&2
  exit 1
}
mkdir -p "$out"
base="SameSame-notes-$version-macos-$arch"

# Stage a copy under the shipped name (the bundle directory name is not part of the signature), then sign that copy:
# an ad-hoc signature over the whole bundle incl. the bundled JBR. The build output stays untouched.
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/root"
app="$work/root/$bundle_name.app"
ditto "${bundles[0]}" "$app"
codesign --force --deep --timestamp=none -s - "$app"
codesign --verify --deep --strict "$app"

case "$kind" in
  zip)
    rm -f "$out/$base.zip"
    # ditto keeps the code signature, symlinks and extended attributes that plain `zip` can break.
    ditto -c -k --sequesterRsrc --keepParent "$app" "$out/$base.zip"
    echo "wrote $out/$base.zip"
    ;;
  dmg)
    ln -s /Applications "$work/root/Applications"
    rm -f "$out/$base.dmg"
    # hdiutil is occasionally "Resource busy" on CI runners right after codesign; retry a few times.
    for attempt in 1 2 3 4; do
      if hdiutil create -volname "$bundle_name" -srcfolder "$work/root" -ov -format UDZO "$out/$base.dmg"; then break; fi
      [ "$attempt" -lt 4 ] || { echo "hdiutil failed after $attempt attempts" >&2; exit 1; }
      sleep $((attempt * 5))
    done
    echo "wrote $out/$base.dmg"
    ;;
  *)
    echo "unknown kind '$kind' (use zip or dmg)" >&2
    exit 2
    ;;
esac
