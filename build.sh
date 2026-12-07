#!/usr/bin/env bash
# AndQEMU 构建脚本：本地与 GitHub Actions 通用（无 Gradle）
# 用法: bash build.sh <android.jar> <build-tools/bin 目录> [输出目录]
#   例: bash build.sh "$ANDROID_HOME/platforms/android-34/android.jar" "$ANDROID_HOME/build-tools/34.0.0" out
set -euo pipefail

AJAR="$1"; BTBIN="$2"; OUT="${3:-out}"
ROOT="$(cd "$(dirname "$0")" && pwd)"
BUILD="$ROOT/build"

echo "== 1/5 资源编译 (aapt2) =="
rm -rf "$BUILD"; mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/libpack"
"$BTBIN/aapt2" compile --dir "$ROOT/app/res" -o "$BUILD/res.zip"
AAPT_LINK_ARGS=()
if [ -d "$ROOT/app/assets" ]; then
  AAPT_LINK_ARGS=(-A "$ROOT/app/assets")
fi
"$BTBIN/aapt2" link -o "$BUILD/base.apk" -I "$AJAR" \
  --manifest "$ROOT/app/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 26 --target-sdk-version 33 \
  --version-code 1 --version-name 0.1.0 \
  "${AAPT_LINK_ARGS[@]}" \
  "$BUILD/res.zip"

echo "== 2/5 编译 (javac) =="
find "$ROOT/app/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
echo "  $(wc -l < "$BUILD/sources.txt") 个源文件"
javac -source 8 -target 8 -encoding UTF-8 -nowarn -Xlint:none \
  -cp "$AJAR" -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "== 3/5 dex (d8) =="
CLASSES=$(find "$BUILD/classes" -name '*.class' | tr '\n' ' ')
# shellcheck disable=SC2086
"$BTBIN/d8" --release --min-api 26 --lib "$AJAR" \
  --output "$BUILD/dex" $CLASSES
(cd "$BUILD" && for d in dex/classes*.dex; do zip -qj base.apk "$d"; done)

echo "== 4/5 注入 native 库 (lib/arm64-v8a) =="
if [ -d "$ROOT/app/jniLibs" ]; then
  cp -r "$ROOT/app/jniLibs/." "$BUILD/libpack/lib/"
  (cd "$BUILD/libpack" && zip -qr "$BUILD/base.apk" lib)
  echo "  已注入: $(ls "$BUILD/libpack/lib/arm64-v8a/" 2>/dev/null | tr '\n' ' ')"
else
  echo "  ⚠ 未找到 app/jniLibs —— 先运行 ci/build-qemu.sh，否则 APK 内没有 QEMU"
fi

echo "== 5/5 对齐与签名 =="
"$BTBIN/zipalign" -f 4 "$BUILD/base.apk" "$BUILD/aligned.apk"
mkdir -p "$ROOT/$OUT"
"$BTBIN/apksigner" sign \
  --ks "$ROOT/andqemu.keystore" --ks-pass pass:andqemu123 \
  --ks-key-alias andqemu --key-pass pass:andqemu123 \
  --out "$ROOT/$OUT/AndQEMU.apk" "$BUILD/aligned.apk"
"$BTBIN/apksigner" verify "$ROOT/$OUT/AndQEMU.apk" && echo "签名校验通过"
ls -la "$ROOT/$OUT/AndQEMU.apk"
echo "== 构建完成: $OUT/AndQEMU.apk =="
