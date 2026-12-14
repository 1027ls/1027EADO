#!/bin/sh
set -eu

project=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
sdk=${EADO_ANDROID_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
[ -n "$sdk" ] || { echo "请指定 ANDROID_HOME 或 EADO_ANDROID_SDK" >&2; exit 2; }
jdk=${EADO_JDK:-${JAVA_HOME:-}}
[ -n "$jdk" ] || { echo "请指定 JAVA_HOME 或 EADO_JDK" >&2; exit 2; }
bin="$sdk/build-tools/36.0.0"
platform="$sdk/platforms/android-37.0/android.jar"
[ -f "$platform" ] || platform="$sdk/platforms/android-37/android.jar"
profile=${EADO_PHONE_PROFILE:-"$project/config/offline/CloudProfile.java"}
[ -f "$profile" ] || { echo "缺少 CloudProfile.java" >&2; exit 2; }
qr="$project/vendor/qr/core-3.5.3.jar"
signing_dir=${EADO_PHONE_SIGNING_DIR:-"$HOME/.android/1027eado-source-phone"}
keystore="$signing_dir/release.p12"
password="$signing_dir/signing.pass"
version=$(/usr/bin/sed -n 's/.*android:versionName="\([0-9.]*\)".*/\1/p' "$project/AndroidManifest.xml")
case "$version" in ''|*[!0-9.]*) echo '无效的版本号。' >&2; exit 2 ;; esac
output="${1:-$project/build/1027EADO-安卓助手-$version.apk}"
mkdir -p "$(dirname -- "$output")"
if [ -e "$output" ]; then echo "安装包已存在：$output" >&2; exit 2; fi
if [ ! -f "$project/tools/release/node_modules/terser/package.json" ]; then
    echo '请先在 tools/release 运行 npm ci --ignore-scripts --no-audit --no-fund。' >&2
    exit 2
fi
metadata="$project/build/metadata/$version"
(umask 077; mkdir -p "$metadata")
chmod 700 "$metadata"

export JAVA_HOME="$jdk"
scratch=$(mktemp -d "${TMPDIR:-/tmp}/eado-phone-build.XXXXXXXX")
trap 'if [ -d "$scratch" ]; then rm -r -- "$scratch"; fi' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
mkdir "$scratch/gen" "$scratch/classes" "$scratch/dex"
node "$project/tools/release/protect-assets.cjs" "$project/assets" "$scratch/assets" "$metadata/assets-protection.json"

"$bin/aapt2" compile --dir "$project/res" -o "$scratch/resources.zip"
"$bin/aapt2" link -I "$platform" -A "$scratch/assets" --manifest "$project/AndroidManifest.xml" \
    --proguard "$scratch/aapt-rules.pro" --proguard-minimal-keep-rules --no-proguard-location-reference \
    --java "$scratch/gen" -o "$scratch/unsigned.apk" "$scratch/resources.zip"
"$jdk/bin/javac" -g:none -encoding UTF-8 --release 8 -Xlint:unchecked \
    -cp "$platform:$qr" -d "$scratch/classes" \
    "$project/src/cn/eado1027/phone/"*.java "$profile" "$scratch/gen/cn/eado1027/phone/R.java"
"$jdk/bin/jar" cf "$scratch/classes.jar" -C "$scratch/classes" .
"$jdk/bin/java" -cp "$bin/lib/d8.jar" com.android.tools.r8.R8 --release --min-api 26 --lib "$platform" \
    --pg-conf "$scratch/aapt-rules.pro" --pg-conf "$project/proguard-rules.pro" \
    --pg-map-output "$metadata/mapping.txt" --pg-conf-output "$metadata/configuration.pro" \
    --output "$scratch/dex" "$scratch/classes.jar" "$qr"
(cd "$scratch/dex" && /usr/bin/zip -q -9 "$scratch/unsigned.apk" ./*.dex)
"$bin/aapt2" optimize --collapse-resource-names --shorten-resource-paths --deduplicate-entry-values \
    --save-obfuscation-map "$metadata/resource-map.txt" -o "$scratch/optimized.apk" "$scratch/unsigned.apk"
"$bin/zipalign" -f 4 "$scratch/optimized.apk" "$scratch/aligned.apk"

if [ ! -f "$keystore" ] || [ ! -f "$password" ]; then
    if [ -e "$keystore" ] || [ -e "$password" ]; then
        echo '安卓助手的签名材料缺少一项，请恢复现有密钥和口令文件。' >&2
        exit 3
    fi
    (
        umask 077
        mkdir -p "$signing_dir"
        /usr/bin/openssl rand -hex 32 > "$scratch/new.pass"
        "$jdk/bin/keytool" -genkeypair -noprompt -storetype PKCS12 \
            -keystore "$scratch/new.p12" -storepass:file "$scratch/new.pass" \
            -alias eado-phone -keyalg RSA -keysize 3072 -validity 10000 \
            -dname 'CN=1027EADO Android, OU=Personal Development'
        chmod 600 "$scratch/new.p12"
        mv "$scratch/new.p12" "$keystore"
        mv "$scratch/new.pass" "$password"
    )
fi

"$bin/apksigner" sign --ks "$keystore" --ks-key-alias eado-phone --ks-pass "file:$password" \
    --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$scratch/release.apk" "$scratch/aligned.apk"
"$bin/apksigner" verify --min-sdk-version 26 "$scratch/release.apk"
"$bin/zipalign" -c 4 "$scratch/release.apk"
python3 "$project/tools/release/verify-release.py" "$scratch/release.apk" --aapt2 "$bin/aapt2" \
    --source-assets "$project/assets" --report "$metadata/release-audit.json"
mv -n "$scratch/release.apk" "$output"
if [ -f "$scratch/release.apk" ]; then echo '目标 APK 已存在。' >&2; exit 4; fi
chmod 600 "$metadata/"*
/usr/bin/shasum -a 256 "$output"
