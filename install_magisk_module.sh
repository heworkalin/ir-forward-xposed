#!/data/data/com.termux/files/usr/bin/bash
# ============================================================
# 一键安装 SELinux 规则 magisk 模块到设备
# 用法: bash install_magisk_module.sh [设备IP]
# 默认设备: 192.168.16.9
# 安装后需重启设备（magisk 加载 sepolicy.rule）
# ============================================================
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"
DEV="${1:-192.168.16.9}"
DST="/data/adb/modules/ir_forward_selinux"

echo "==> 推送到 $DEV ..."
adb -s "$DEV" push "$ROOT/magisk_module/module.prop" /data/local/tmp/irf_module.prop >/dev/null
adb -s "$DEV" push "$ROOT/magisk_module/sepolicy.rule" /data/local/tmp/irf_sepolicy.rule >/dev/null

echo "==> 写入 $DST ..."
adb -s "$DEV" shell "su -c 'mkdir -p $DST && \
  cat /data/local/tmp/irf_module.prop > $DST/module.prop && \
  cat /data/local/tmp/irf_sepolicy.rule > $DST/sepolicy.rule && \
  rm -f /data/local/tmp/irf_module.prop /data/local/tmp/irf_sepolicy.rule && \
  chmod 644 $DST/module.prop $DST/sepolicy.rule && \
  echo INSTALLED_OK'"

echo "==> 完成，请重启设备使 SELinux 规则生效"
