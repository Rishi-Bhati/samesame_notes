#!/usr/bin/env bash
# Installs and configures the Rust Android + Wasm toolchain and Android NDK on the data drive
# so the root filesystem is not filled. Does not modify the system /usr/bin/cargo or shell rc files.
#
# Usage:
#   ./tools/setup-rust-toolchain.sh          # install or verify toolchain
#   eval "$(./tools/setup-rust-toolchain.sh --env)"   # export env vars in current shell
set -euo pipefail

TOOLCHAIN_ROOT="${SAMESAME_TOOLCHAIN_ROOT:-/mnt/data/Users/Open/tests/toolchains}"
RUST_CHANNEL="${SAMESAME_RUST_CHANNEL:-1.100.0}"
NDK_VERSION="${SAMESAME_NDK_VERSION:-28.2.13676358}"
ANDROID_SDK_DIR="${ANDROID_SDK_ROOT:-/home/rishi/Android/Sdk}"
CARGO_TARGET_ROOT="${SAMESAME_CARGO_TARGET_ROOT:-/mnt/data/Users/Open/tests/samesame-build/cargo-targets}"

RUSTUP_HOME="$TOOLCHAIN_ROOT/rustup"
CARGO_HOME="$TOOLCHAIN_ROOT/cargo"
NDK_SDK_ROOT="$TOOLCHAIN_ROOT/android-ndk"
NDK_DIR="$NDK_SDK_ROOT/ndk/$NDK_VERSION"
TMP_DIR="$TOOLCHAIN_ROOT/tmp"

if [[ "${1:-}" == "--env" ]]; then
    WORKTREE_NAME="$(basename "$PWD")"
    cat <<EOF
export RUSTUP_HOME="$RUSTUP_HOME"
export CARGO_HOME="$CARGO_HOME"
export ANDROID_NDK_HOME="$NDK_DIR"
export ANDROID_NDK_ROOT="$NDK_DIR"
export CARGO_TARGET_DIR="$CARGO_TARGET_ROOT/$WORKTREE_NAME"
export TMPDIR="$TMP_DIR"
export PATH="$CARGO_HOME/bin:\$PATH"
EOF
    exit 0
fi

export RUSTUP_HOME CARGO_HOME
export TMPDIR="$TMP_DIR"
export PATH="$CARGO_HOME/bin:$PATH"

mkdir -p "$RUSTUP_HOME" "$CARGO_HOME" "$NDK_SDK_ROOT" "$TMP_DIR"

if [[ ! -x "$CARGO_HOME/bin/rustup" ]]; then
    echo "Installing rustup ($RUST_CHANNEL) into $TOOLCHAIN_ROOT..."
    curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | \
        sh -s -- -y --no-modify-path --profile minimal --default-toolchain "$RUST_CHANNEL"
else
    echo "rustup already installed at $CARGO_HOME/bin/rustup"
    rustup toolchain install "$RUST_CHANNEL" --profile minimal
    rustup default "$RUST_CHANNEL"
fi

echo "Adding Rust targets..."
rustup target add \
    aarch64-linux-android \
    armv7-linux-androideabi \
    x86_64-linux-android \
    i686-linux-android \
    wasm32-unknown-unknown

if [[ ! -d "$NDK_DIR" ]]; then
    echo "Installing Android NDK $NDK_VERSION into $NDK_SDK_ROOT..."
    if [[ -z "${JAVA_HOME:-}" && -f "$HOME/.gradle/gradle.properties" ]]; then
        GRADLE_JAVA="$(grep -E '^org\.gradle\.java\.home=' "$HOME/.gradle/gradle.properties" | cut -d= -f2- || true)"
        if [[ -n "$GRADLE_JAVA" ]]; then
            export JAVA_HOME="$GRADLE_JAVA"
        fi
    fi
    SDKMANAGER="${ANDROID_SDK_DIR}/cmdline-tools/latest/bin/sdkmanager"
    (yes || true) | "$SDKMANAGER" --sdk_root="$NDK_SDK_ROOT" "ndk;$NDK_VERSION"
else
    echo "Android NDK $NDK_VERSION already installed at $NDK_DIR"
fi

mkdir -p "$ANDROID_SDK_DIR/ndk"
ln -sfn "$NDK_DIR" "$ANDROID_SDK_DIR/ndk/$NDK_VERSION"
echo "Symlinked $ANDROID_SDK_DIR/ndk/$NDK_VERSION -> $NDK_DIR"

export CARGO_TARGET_DIR="$TOOLCHAIN_ROOT/cargo-install-target"

if [[ ! -x "$CARGO_HOME/bin/cargo-ndk" ]]; then
    echo "Installing cargo-ndk into $CARGO_HOME..."
    cargo install --locked cargo-ndk
else
    echo "cargo-ndk already installed: $(cargo ndk --version)"
fi

if [[ ! -x "$CARGO_HOME/bin/uniffi-bindgen" ]]; then
    echo "Installing uniffi-bindgen into $CARGO_HOME..."
    cargo install --locked uniffi --features cli --bin uniffi-bindgen
else
    echo "uniffi-bindgen already installed: $(uniffi-bindgen --version)"
fi

rm -rf "$CARGO_TARGET_DIR"

echo ""
echo "Toolchain ready:"
echo "  rustc:          $(rustc --version)"
echo "  targets:        $(rustup target list --installed | tr '\n' ' ')"
echo "  cargo-ndk:      $(cargo ndk --version)"
echo "  uniffi-bindgen: $(uniffi-bindgen --version)"
echo "  NDK:            $NDK_DIR (symlinked at $ANDROID_SDK_DIR/ndk/$NDK_VERSION)"
