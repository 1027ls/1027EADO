#!/bin/sh
# 兼容旧入口：长安大灯读取现在无需日志权限，本脚本仅检查状态。
set -eu
if [ "$#" -ne 1 ]; then echo '用法：启用大灯跟随.sh 车机序列号（仅检查，不改系统设置）' >&2; exit 2; fi
adb_bin=${EADO_ADB:-adb}
value=$("$adb_bin" -s "$1" shell settings get system car_mode | tr -d '\r')
case "$value" in
  0) echo '已读取长安状态：夜间（car_mode=0）' ;;
  1) echo '已读取长安状态：白天（car_mode=1）' ;;
  *) echo '当前设备未提供有效的长安大灯状态；桌面会保持白色。' ;;
esac
echo '当前版本自动观察此状态，无需 READ_LOGS、额外授权或手动校准。'
