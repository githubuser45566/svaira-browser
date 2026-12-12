#!/usr/bin/env bash
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$APP_DIR"

find_build_tools_dir() {
  if [ -n "${ANDROID_BUILD_TOOLS_DIR:-}" ] && [ -d "${ANDROID_BUILD_TOOLS_DIR}" ]; then
    echo "$ANDROID_BUILD_TOOLS_DIR"
    return 0
  fi
  local sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -n "$sdk_root" ] && [ -d "$sdk_root/build-tools" ]; then
    if [ -d "$sdk_root/build-tools/34.0.0" ]; then
      echo "$sdk_root/build-tools/34.0.0"
      return 0
    fi
    find "$sdk_root/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1 || true
    return 0
  fi
  return 1
}

if bt_dir="$(find_build_tools_dir)"; then
  if [ -n "${ANDROID_BUILD_TOOLS_DIR:-}" ]; then
    export PATH="$bt_dir:$PATH"
  else
    export PATH="$PATH:$bt_dir"
  fi
fi

SIGN_MODE="debug"
if [ -n "${SVAIRA_KEYSTORE:-}" ]; then
  SIGN_MODE="release"
fi

echo "=========================================================="
echo "Svaira Standalone Android APK Builder (v1.0.2)"
echo "Your Web. Your Rules."
echo "Build Mode: ${SIGN_MODE}-signed APK"
echo "Work Dir  : $APP_DIR"
echo "=========================================================="

echo "=== STEP 1: Generating R.java with aapt ==="
aapt package -f -m \
  -J src/ \
  -M AndroidManifest.xml \
  -S res/ \
  -I android.jar

echo "=== STEP 2: Compiling Java with javac ==="
rm -rf build
mkdir -p build/classes
javac -cp android.jar -d build/classes src/org/svaira/browser/*.java

echo "=== STEP 3: Converting bytecode to classes.dex with d8 ==="
DEX_INPUTS=()
while IFS= read -r cls; do
  DEX_INPUTS+=("$cls")
done < <(find build/classes -name '*.class' | sort)
d8 --min-api 24 --lib android.jar --output build/ "${DEX_INPUTS[@]}"

echo "=== STEP 4: Packaging resource APK with Assets ==="
aapt package -f \
  -M AndroidManifest.xml \
  -S res/ \
  -A assets/ \
  -I android.jar \
  -F build/unaligned.apk

echo "=== STEP 5: Adding classes.dex ==="
rm -rf build/pkg
mkdir -p build/pkg
cp build/classes.dex build/pkg/classes.dex
(cd build/pkg && aapt add ../unaligned.apk classes.dex)

echo "=== STEP 6: Zip-aligning APK ==="
zipalign -p -f 4 build/unaligned.apk build/aligned.apk

OUT_APK="${SVAIRA_OUT_APK:-$APP_DIR/Svaira.apk}"
if [ "$SIGN_MODE" = "release" ]; then
  echo "=== Signing release APK with SVAIRA_KEYSTORE ==="
  if [ ! -f "$SVAIRA_KEYSTORE" ]; then
    echo "Error: SVAIRA_KEYSTORE '$SVAIRA_KEYSTORE' does not exist." >&2
    exit 1
  fi
  : "${SVAIRA_KEY_ALIAS:?Set SVAIRA_KEY_ALIAS for release signing}"
  : "${SVAIRA_KS_PASS:?Set SVAIRA_KS_PASS for release signing}"
  : "${SVAIRA_KEY_PASS:?Set SVAIRA_KEY_PASS for release signing}"
  apksigner sign \
    --ks "$SVAIRA_KEYSTORE" \
    --ks-pass "pass:${SVAIRA_KS_PASS}" \
    --ks-key-alias "$SVAIRA_KEY_ALIAS" \
    --key-pass "pass:${SVAIRA_KEY_PASS}" \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "$OUT_APK" \
    build/aligned.apk
else
  if [ ! -f "debug.keystore" ]; then
    keytool -genkey -v \
      -keystore debug.keystore \
      -storepass android \
      -alias androiddebugkey \
      -keypass android \
      -keyalg RSA \
      -keysize 2048 \
      -validity 10000 \
      -dname "CN=Svaira,O=Svaira,C=IN"
  fi
  apksigner sign \
    --ks debug.keystore \
    --ks-pass pass:android \
    --ks-key-alias androiddebugkey \
    --key-pass pass:android \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "$OUT_APK" \
    build/aligned.apk
fi

echo "=== STEP 7: Verifying signature & alignment ==="
apksigner verify --verbose --print-certs "$OUT_APK"
zipalign -c -v 4 "$OUT_APK"

if [ -d "/sdcard/Download" ] && [ -w "/sdcard/Download" ]; then
  mkdir -p /sdcard/Download/Svaira
  cp -f "$OUT_APK" /sdcard/Download/Svaira/Svaira.apk
  chmod 644 /sdcard/Download/Svaira/Svaira.apk
  rm -f /sdcard/Download/Svaira.apk
  echo "Copied APK to /sdcard/Download/Svaira/Svaira.apk"
fi
echo "SUCCESS: Svaira APK ready at $OUT_APK"
