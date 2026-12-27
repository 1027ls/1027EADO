#!/bin/sh
set -eu

project=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
sdk=${EADO_ANDROID_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
: "${sdk:?请设置 EADO_ANDROID_SDK 或 ANDROID_HOME}"
jdk=${EADO_JDK:-${JAVA_HOME:-}}
: "${jdk:?请设置 EADO_JDK 或 JAVA_HOME}"
bin="$sdk/build-tools/${EADO_BUILD_TOOLS:-36.0.0}"
platform="$sdk/platforms/${EADO_PLATFORM:-android-37.0}/android.jar"
keystore=${EADO_KEYSTORE:-}
alias_name=${EADO_KEY_ALIAS:-cert}
pass_file=${EADO_SIGN_PASS_FILE:-}
release=$(/usr/bin/sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$project/AndroidManifest.xml" | /usr/bin/head -n 1)
case "$release" in ''|*[!0-9.]*) echo '版本号不合法。' >&2; exit 2 ;; esac
output="$project/1027EADO-车机桌面-$release.apk"
verify="$project/验证记录"
export JAVA_HOME="$jdk"
mode=${1:---check}
if [ "$#" -gt 1 ]; then echo '用法：./build.sh [--check|--release]' >&2; exit 2; fi
case "$mode" in
    --check) ;;
    --release)
        if [ -e "$output" ]; then echo '正式包已存在，请先保留后再构建。' >&2; exit 2; fi
        if [ ! -f "$keystore" ] || [ ! -f "$pass_file" ]; then
            echo '请设置 EADO_KEYSTORE 和 EADO_SIGN_PASS_FILE 指向仓库外的签名文件和口令文件。' >&2
            exit 3
        fi
        ;;
    *) echo '用法：./build.sh [--check|--release]' >&2; exit 2 ;;
esac
for tool in "$jdk/bin/java" "$jdk/bin/javac" "$jdk/bin/jar" "$bin/aapt2" "$bin/d8" "$bin/zipalign" "$bin/apksigner"; do
    if [ ! -x "$tool" ]; then echo "缺少工具：$tool" >&2; exit 2; fi
done
if [ ! -r "$platform" ]; then echo "缺少平台：$platform" >&2; exit 2; fi
scratch=$(mktemp -d "$project/.build.XXXXXXXX")
trap 'if [ -n "$scratch" ] && [ -d "$scratch" ]; then rm -r -- "$scratch"; fi' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
mkdir "$scratch/gen" "$scratch/classes" "$scratch/dex" "$scratch/tests"

"$jdk/bin/javac" -encoding UTF-8 --release 8 -d "$scratch/tests" \
    "$project/src/cn/eado1027/track/MotionPolicy.java" \
    "$project/src/cn/eado1027/track/TripStore.java" \
    "$project/src/cn/eado1027/track/TrackHotspotServer.java" \
    "$project/src/cn/eado1027/track/StartupSequence.java" \
    "$project/src/cn/eado1027/track/DesktopWakePolicy.java" \
    "$project/src/cn/eado1027/track/DesktopSessionPolicy.java" \
    "$project/src/cn/eado1027/track/WidgetLayoutPolicy.java" \
    "$project/src/cn/eado1027/track/JadeRoute.java" \
    "$project/src/cn/eado1027/track/JadeViewport.java" \
    "$project/src/cn/eado1027/track/JadePlate.java" \
    "$project/src/cn/eado1027/track/ThemePolicy.java" \
    "$project/src/cn/eado1027/track/LocalPlacePolicy.java" \
    "$project/src/cn/eado1027/track/SteeringWheelPolicy.java" \
    "$project/src/cn/eado1027/track/CarState.java" \
    "$project/src/cn/eado1027/track/FrontBelts.java" \
    "$project/src/cn/eado1027/track/VoiceVolume.java" \
    "$project/src/cn/eado1027/track/VoiceQueuePolicy.java" \
    "$project/src/cn/eado1027/track/GearSpeech.java" \
    "$project/src/cn/eado1027/track/ReverseFlashGate.java" \
    "$project/src/cn/eado1027/track/ReverseSessionPolicy.java" \
    "$project/src/cn/eado1027/track/RearAssist.java" \
    "$project/src/cn/eado1027/track/RearProximity.java" \
    "$project/src/cn/eado1027/track/DriveRadarLog.java" \
    "$project/src/cn/eado1027/track/RadarSignals.java" \
    "$project/src/cn/eado1027/track/RearSensors.java" \
    "$project/src/cn/eado1027/track/VehicleClosureState.java" \
    "$project/src/cn/eado1027/track/Events.java" \
    "$project/src/cn/eado1027/track/EventCaption.java" \
    "$project/src/cn/eado1027/track/DriveInstruments.java" \
    "$project/src/cn/eado1027/track/JadeSignal.java" \
    "$project/src/cn/eado1027/track/JadeDaylight.java" \
    "$project/src/cn/eado1027/track/JadeWheelMotion.java" \
    "$project/src/cn/eado1027/track/PlaybackTimeline.java" \
    "$project/src/cn/eado1027/track/MusicRhythmPolicy.java" \
    "$project/src/cn/eado1027/track/CoverArtworkPolicy.java" \
    "$project/src/cn/eado1027/track/MediaControlPolicy.java" \
    "$project/src/cn/eado1027/track/KuwoTimingPolicy.java" \
    "$project/src/cn/eado1027/track/IgnitionPolicy.java" \
    "$project/src/cn/eado1027/track/LrcParser.java" \
    "$project/src/cn/eado1027/track/LrcFileMatcher.java" \
    "$project/tests/cn/eado1027/track/"*.java
for test_class in MotionPolicyTest TripStoreTest TrackHotspotServerTest StartupSequenceTest DesktopWakePolicyTest DesktopSessionPolicyTest WidgetLayoutPolicyTest JadeRouteTest JadeViewportTest ThemePolicyTest LocalPlacePolicyTest MusicDataTest SteeringWheelPolicyTest MusicRhythmPolicyTest CoverArtworkPolicyTest MediaControlPolicyTest KuwoTimingPolicyTest IgnitionPolicyTest CarStateTest EventCaptionTest DriveInstrumentsTest JadeSignalTest JadeDaylightTest JadeWheelMotionTest FrontBeltsTest VoiceVolumeTest VoiceQueuePolicyTest GearSpeechTest VehicleClosureStateTest RearProximityTest RearAssistTest ReverseFlashGateTest ReverseSessionPolicyTest RearSensorsTest RadarSignalsTest DriveRadarLogTest; do
    "$jdk/bin/java" -Djava.io.tmpdir="$scratch" -cp "$scratch/tests" "cn.eado1027.track.$test_class"
done
"$bin/aapt2" compile --dir "$project/res" -o "$scratch/res.zip"
"$bin/aapt2" link -I "$platform" --manifest "$project/AndroidManifest.xml" \
    --java "$scratch/gen" --no-version-vectors -A "$project/assets" \
    -o "$scratch/unsigned.apk" "$scratch/res.zip"
"$jdk/bin/javac" -encoding UTF-8 --release 8 -g:none -cp "$platform" -d "$scratch/classes" \
    "$project/src/cn/eado1027/track/"*.java "$scratch/gen/cn/eado1027/track/R.java"
"$jdk/bin/jar" cf "$scratch/classes.jar" -C "$scratch/classes" .
"$bin/d8" --release --min-api 17 --lib "$platform" --output "$scratch/dex" "$scratch/classes.jar"
(cd "$scratch/dex" && /usr/bin/zip -q -9 "$scratch/unsigned.apk" classes.dex)
"$bin/zipalign" -f 4 "$scratch/unsigned.apk" "$scratch/aligned.apk"
if [ "$mode" = --check ]; then
    "$bin/zipalign" -c 4 "$scratch/aligned.apk"
    "$bin/aapt2" dump badging "$scratch/aligned.apk" > /dev/null
    echo '车机桌面测试、编译、打包和对齐检查通过，未签名，未保留 APK。'
    exit 0
fi
mkdir -p "$verify"
"$bin/apksigner" sign --ks "$keystore" --ks-key-alias "$alias_name" --ks-pass "file:$pass_file" \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$scratch/signed.apk" "$scratch/aligned.apk"
"$bin/apksigner" verify --verbose --print-certs "$scratch/signed.apk" > "$verify/签名校验.txt"
"$bin/zipalign" -c 4 "$scratch/signed.apk"
"$bin/aapt2" dump badging "$scratch/signed.apk" > "$verify/APK元数据.txt"
mv -n "$scratch/signed.apk" "$output"
if [ -f "$scratch/signed.apk" ]; then echo '已有目标包，未替换。' >&2; exit 4; fi
/usr/bin/shasum -a 256 "$output" > "$verify/APK-SHA256.txt"
echo "已生成并验证：$output"
