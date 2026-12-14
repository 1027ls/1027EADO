#!/bin/sh
set -eu
if [ "$#" -ne 1 ]; then
    echo '用法：启用方向盘日志监听.sh 车机序列号' >&2
    exit 2
fi
adb_bin=${EADO_ADB:-adb}
"$adb_bin" -s "$1" shell pm grant cn.eado1027.track android.permission.READ_LOGS
"$adb_bin" -s "$1" shell dumpsys package cn.eado1027.track | /usr/bin/awk '/android.permission.READ_LOGS: granted=true/ { found=1 } END { exit !found }' || {
    echo '车机未允许日志读取，标准按键监听仍可使用。' >&2
    exit 3
}
echo '方向盘日志权限已开启，返回桌面设置的“方向盘按键”检查识别状态并绑定动作。'
echo '大灯跟随直接读取长安状态，不依赖这项日志权限。'
