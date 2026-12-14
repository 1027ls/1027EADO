#!/bin/sh
set -eu

adb_bin=${EADO_ADB:-adb}
if [ ! -x "$adb_bin" ] && ! command -v "$adb_bin" >/dev/null 2>&1; then
    echo '未找到 adb，请用 EADO_ADB 指定 Android platform-tools 中的 adb。' >&2
    exit 2
fi
if [ "$#" -gt 1 ]; then echo '用法：启用导航嵌入.sh [设备序列号]' >&2; exit 2; fi
if [ "$#" -eq 1 ]; then set -- -s "$1"; else set --; fi
"$adb_bin" "$@" wait-for-device
"$adb_bin" "$@" shell sh -s <<'ANDROID'
set -eu
app_package=cn.eado1027.track
main_class=cn.eado1027.track.NavigationShellMain
expected_protocol=3
pid_file=/data/local/tmp/eado-navigation-helper.pid
log_file=/data/local/tmp/eado-navigation-helper.log
sdk_version=$(getprop ro.build.version.sdk)
if [ "$sdk_version" -lt 26 ]; then
    echo '此导航桥需要 Android 8.0 或更新版本。桌面仍可使用全屏导航。' >&2
    exit 3
fi
apk_path=$(pm path "$app_package" | sed -n 's/^package://p' | head -n 1 | tr -d '\r')
if [ -z "$apk_path" ] || [ ! -f "$apk_path" ]; then
    echo '请先安装 1027EADO 车机桌面。' >&2
    exit 4
fi
for previous_pid_file in "$pid_file" /data/local/tmp/eado-navigation-debug.pid; do
    if [ -f "$previous_pid_file" ]; then
        old_pid=$(cat "$previous_pid_file")
        case "$old_pid" in
            ''|*[!0-9]*) ;;
            *) if [ -r "/proc/$old_pid/cmdline" ] && tr '\000' ' ' < "/proc/$old_pid/cmdline" | grep -F "$main_class" >/dev/null; then
                   kill "$old_pid" 2>/dev/null || true
               fi ;;
        esac
    fi
done
CLASSPATH="$apk_path" nohup app_process /system/bin "$main_class" > "$log_file" 2>&1 < /dev/null &
helper_pid=$!
echo "$helper_pid" > "$pid_file"
sleep 2
if kill -0 "$helper_pid" 2>/dev/null; then
    attempts=0
    while [ "$attempts" -lt 8 ]; do
        status_reply=$(content call --uri content://cn.eado1027.track.navbridge --method status 2>&1 || true)
        case "$status_reply" in
            *protocol="$expected_protocol"*)
                case "$status_reply" in
                    *ready=true*)
                        echo '导航助手已连接（协议3）。返回桌面；如未显示地图，在设置中选择“重新打开导航”。'
                        echo '此结果仅确认连接，地图应以桌面实际画面为准。'
                        echo '设备重启或助手退出后需重新运行本脚本；它不修改系统或获取 root。'
                        exit 0
                        ;;
                esac
                ;;
            *protocol=*)
                echo '已安装桌面的导航协议与本脚本不一致，请使用对应版本的启用脚本。' >&2
                exit 7
                ;;
        esac
        attempts=$((attempts + 1))
        sleep 1
    done
    echo '助手进程仍在运行，但尚未与桌面连接。诊断如下：' >&2
    tail -n 12 "$log_file" >&2
    exit 6
else
    echo '助手未能启动，诊断如下：' >&2
    tail -n 12 "$log_file" >&2
    exit 5
fi
ANDROID
