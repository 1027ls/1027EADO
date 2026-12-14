#!/bin/sh
set -eu
project=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd -P)
check_assets=${EADO_CHECK_ASSETS_DIR:-"$project/assets"}
[ -d "$check_assets/vehicle" ] || { echo '车辆资源目录不存在。' >&2; exit 2; }
serial=${1:-}
compile_only=${EADO_CHECK_COMPILE_ONLY:-0}
case "$compile_only" in 0|1) ;; *) echo 'EADO_CHECK_COMPILE_ONLY 只能为 0 或 1。' >&2; exit 2 ;; esac
if [ "$compile_only" = 0 ] && [ -z "$serial" ]; then echo '请指定 adb 设备序列号。' >&2; exit 2; fi
capture_stage=${EADO_UI_CAPTURE_STAGE:-before}
case "$capture_stage" in ''|*[!A-Za-z0-9_-]*) echo '无效的截图阶段名。' >&2; exit 2 ;; esac
sdk=${EADO_ANDROID_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
[ -n "$sdk" ] || { echo "请指定 ANDROID_HOME 或 EADO_ANDROID_SDK" >&2; exit 2; }
jdk=${EADO_JDK:-${JAVA_HOME:-}}
[ -n "$jdk" ] || { echo "请指定 JAVA_HOME 或 EADO_JDK" >&2; exit 2; }
bin="$sdk/build-tools/36.0.0"
platform="$sdk/platforms/android-37.0/android.jar"
[ -f "$platform" ] || platform="$sdk/platforms/android-37/android.jar"
profile="$project/config/offline/CloudProfile.java"
qr="$project/vendor/qr/core-3.5.3.jar"
signing_dir=${EADO_PHONE_SIGNING_DIR:-"$HOME/.android/1027eado-source-phone"}
export JAVA_HOME="$jdk"
scratch=$(mktemp -d "${TMPDIR:-/tmp}/eado-phone-checks.XXXXXXXX")
installed=false
captures_pulled=false
cleanup() {
    if [ "$installed" = true ]; then
        if [ -z "${EADO_UI_CAPTURE_DEST:-}" ] || [ "$captures_pulled" = true ]; then
            adb -s "$serial" uninstall cn.eado1027.phone.offlinechecks >/dev/null 2>&1 || true
        else
            echo '截图尚未完整拉取，保留隔离测试 APK 供检查。' >&2
        fi
    fi
    rm -r -- "$scratch"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
mkdir "$scratch/classes" "$scratch/dex" "$scratch/gen"
"$bin/aapt2" compile --dir "$project/res" -o "$scratch/resources.zip"
"$bin/aapt2" link -I "$platform" -A "$check_assets" --manifest "$project/tests/device/AndroidManifest.xml" \
    --custom-package cn.eado1027.phone --java "$scratch/gen" -o "$scratch/unsigned.apk" "$scratch/resources.zip"
"$jdk/bin/javac" --release 8 -encoding UTF-8 -cp "$platform:$qr" -d "$scratch/classes" \
    "$project/src/cn/eado1027/phone/"*.java "$profile" \
    "$project/tests/cn/eado1027/phone/"*.java \
    "$project/tests/device/cn/eado1027/phone/checks/"*.java \
    "$scratch/gen/cn/eado1027/phone/R.java"
echo 'UI_CHECK_JAVAC_COMPLETE'
if [ "$compile_only" = 1 ]; then
    echo 'COMPILE_ONLY: no adb, install, instrumentation or vehicle operation.'
    exit 0
fi
"$jdk/bin/jar" cf "$scratch/checks.jar" -C "$scratch/classes" .
"$bin/d8" --release --min-api 26 --lib "$platform" --output "$scratch/dex" "$scratch/checks.jar" "$qr"
(cd "$scratch/dex" && /usr/bin/zip -q "$scratch/unsigned.apk" classes.dex)
"$bin/zipalign" -f 4 "$scratch/unsigned.apk" "$scratch/aligned.apk"
"$bin/apksigner" sign --ks "$signing_dir/release.p12" --ks-key-alias eado-phone \
    --ks-pass "file:$signing_dir/signing.pass" --out "$scratch/checks.apk" "$scratch/aligned.apk"
adb -s "$serial" install -r --no-incremental "$scratch/checks.apk"
installed=true
adb -s "$serial" shell am instrument -w -e capture_stage "$capture_stage" cn.eado1027.phone.offlinechecks/cn.eado1027.phone.checks.CloudStorageProbe > "$scratch/result.txt"
cat "$scratch/result.txt"
if [ -n "${EADO_UI_CAPTURE_DEST:-}" ]; then
    mkdir -p "$EADO_UI_CAPTURE_DEST"
    cp "$scratch/result.txt" "$EADO_UI_CAPTURE_DEST/$capture_stage-checks.txt"
    adb -s "$serial" pull /sdcard/Android/data/cn.eado1027.phone.offlinechecks/files/ui-captures "$EADO_UI_CAPTURE_DEST/"
    captures_pulled=true
fi
rg -q 'cloud client offline checks passed' "$scratch/result.txt"
