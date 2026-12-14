#!/bin/sh
# Verify the new release and the complete candidate set before moving any APK.
# This script never permanently deletes installation packages.
set -eu

fail() { echo "$1" >&2; exit 2; }
if [ "$#" -ne 1 ]; then fail '用法：保留最新版桌面安装包.sh 已验证的新版桌面.apk'; fi

project=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
input=$1
if [ ! -f "$input" ] || [ ! -s "$input" ] || [ -L "$input" ]; then
    fail '新包不存在、为空或是符号链接，未清理。'
fi
input_dir=$(CDPATH='' cd -- "$(dirname -- "$input")" && pwd -P)
input_name=$(basename -- "$input")
if [ "$input_dir" != "$project" ]; then fail '新包必须是当前桌面工程目录中的真实文件，未清理。'; fi
case "$input_name" in
    1027EADO-车机桌面-*.apk) ;;
    *) fail '新包名称不属于正式桌面安装包，未清理。' ;;
esac
latest="$project/$input_name"

# Plan rows are tab-separated. Reject control characters rather than allowing
# a filename to change row boundaries or tool diagnostics.
tab=$(printf '\t')
newline='
'
case "$latest" in
    *"$tab"*|*"$newline"*) fail '安装包路径含不支持的控制字符，未清理。' ;;
esac

sdk=${EADO_ANDROID_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}
: "${sdk:?请设置 EADO_ANDROID_SDK 或 ANDROID_HOME}"
jdk=${EADO_JDK:-${JAVA_HOME:-}}
: "${jdk:?请设置 EADO_JDK 或 JAVA_HOME}"
bin="$sdk/build-tools/${EADO_BUILD_TOOLS:-36.0.0}"
export JAVA_HOME="$jdk"
for executable in "$jdk/bin/java" "$bin/apksigner" "$bin/zipalign" "$bin/aapt2" /usr/bin/trash; do
    if [ ! -x "$executable" ]; then fail '缺少本机签名校验、对齐或废纸篓工具，未清理。'; fi
done

sha256() { /usr/bin/shasum -a 256 "$1" | /usr/bin/awk '{print $1}'; }

# Results are apk_code, apk_certificates and apk_sha256. Certificate values are
# public signer fingerprints; no keystore or signing password is read.
inspect_apk() {
    apk_file=$1
    apk_label=$(basename -- "$apk_file")
    if [ ! -f "$apk_file" ] || [ ! -s "$apk_file" ] || [ -L "$apk_file" ]; then
        echo "安装包不是有效的真实文件：$apk_label；未清理。" >&2
        return 1
    fi
    apk_before=$(sha256 "$apk_file") || return 1
    if ! apk_signing=$("$bin/apksigner" verify --verbose --print-certs "$apk_file" 2>/dev/null); then
        echo "签名验证失败：$apk_label；未清理。" >&2
        return 1
    fi
    if ! "$bin/zipalign" -c 4 "$apk_file" >/dev/null 2>&1; then
        echo "安装包对齐校验失败：$apk_label；未清理。" >&2
        return 1
    fi
    if ! apk_badging=$("$bin/aapt2" dump badging "$apk_file" 2>/dev/null); then
        echo "无法读取安装包信息：$apk_label；未清理。" >&2
        return 1
    fi
    apk_package=$(printf '%s\n' "$apk_badging" | /usr/bin/sed -n "s/^package: name='\([^']*\)'.*/\1/p")
    apk_code=$(printf '%s\n' "$apk_badging" | /usr/bin/sed -n "s/^package:.* versionCode='\([0-9][0-9]*\)'.*/\1/p")
    if [ "$apk_package" != cn.eado1027.track ]; then
        echo "包名不匹配：$apk_label；未清理。" >&2
        return 1
    fi
    case "$apk_code" in
        ''|*[!0-9]*) echo "构建号不合法：$apk_label；未清理。" >&2; return 1 ;;
    esac
    if [ "${#apk_code}" -gt 10 ] || [ "$apk_code" -gt 2147483647 ]; then
        echo "构建号超出本工程范围：$apk_label；未清理。" >&2
        return 1
    fi
    apk_certificates=$(printf '%s\n' "$apk_signing" |
        /usr/bin/sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: \([0-9a-fA-F][0-9a-fA-F]*\)$/\1/p' |
        /usr/bin/tr 'A-F' 'a-f' | LC_ALL=C /usr/bin/sort -u)
    if [ -z "$apk_certificates" ] || ! printf '%s\n' "$apk_certificates" |
        /usr/bin/awk 'length($0) != 64 || $0 !~ /^[0-9a-f]+$/ { bad=1 } END { exit bad }'; then
        echo "无法确认签名证书：$apk_label；未清理。" >&2
        return 1
    fi
    apk_sha256=$(sha256 "$apk_file") || return 1
    if [ "$apk_before" != "$apk_sha256" ]; then
        echo "校验期间安装包发生变化：$apk_label；未清理。" >&2
        return 1
    fi
}

# Validate the new file before creating any plan/lock or touching older files.
inspect_apk "$latest" || exit 3
new_code=$apk_code
new_certificates=$apk_certificates
new_sha256=$apk_sha256

lock_dir="$project/.release-retention.lock"
scratch=''
locked=0
cleanup() {
    if [ -n "$scratch" ] && [ -d "$scratch" ]; then rm -r -- "$scratch"; fi
    if [ "$locked" -eq 1 ]; then rmdir -- "$lock_dir" 2>/dev/null || true; fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
if ! mkdir -- "$lock_dir" 2>/dev/null; then fail '另一个保留任务正在运行或锁尚未释放，未清理。'; fi
locked=1
scratch=$(mktemp -d "$project/.release-retention.XXXXXXXX")

scan_candidates() {
    scan_output=$1
    : > "$scan_output"
    for candidate in "$project"/1027EADO-车机桌面-*.apk; do
        if [ ! -e "$candidate" ] && [ ! -L "$candidate" ]; then continue; fi
        if [ "$candidate" = "$latest" ]; then continue; fi
        case "$candidate" in
            *"$tab"*|*"$newline"*) echo '旧包路径含不支持的控制字符，未清理。' >&2; return 1 ;;
        esac
        inspect_apk "$candidate" || return 1
        if [ "$apk_certificates" != "$new_certificates" ]; then
            echo "签名证书不一致：$(basename -- "$candidate")；未清理。" >&2
            return 1
        fi
        if [ "$apk_code" -gt "$new_code" ]; then
            echo "发现更高构建号 $apk_code，新包不是最新版；未清理。" >&2
            return 1
        fi
        printf '%s\t%s\t%s\n' "$candidate" "$apk_code" "$apk_sha256" >> "$scan_output"
    done
}

# Inspect every matching desktop APK before the first Trash operation.
# A differing package, certificate, malformed APK or higher version aborts all.
scan_candidates "$scratch/plan.tsv" || exit 4
scan_candidates "$scratch/rechecked.tsv" || exit 4
if ! /usr/bin/cmp -s "$scratch/plan.tsv" "$scratch/rechecked.tsv"; then
    fail '校验期间旧包清单或内容发生变化，未清理。'
fi
if [ ! -f "$latest" ] || [ -L "$latest" ] || [ "$(sha256 "$latest")" != "$new_sha256" ]; then
    fail '新包在清理前发生变化，未清理。'
fi

moved=0
retained_equal=0
while IFS="$tab" read -r old_file old_code old_hash; do
    [ -n "$old_file" ] || continue
    if [ "$old_code" -eq "$new_code" ]; then
        retained_equal=$((retained_equal + 1))
        continue
    fi
    if [ ! -f "$old_file" ] || [ -L "$old_file" ] || [ "$(sha256 "$old_file")" != "$old_hash" ]; then
        echo '旧包在执行前发生变化，已停止其余清理。' >&2
        exit 5
    fi
    /usr/bin/trash -s "$old_file"
    moved=$((moved + 1))
    echo "已移到废纸篓：$(basename -- "$old_file")"
done < "$scratch/plan.tsv"
echo "构建 $new_code 已验证；移到废纸篓 $moved 个旧包，保留 $retained_equal 个同构建号包。"
