#!/data/data/com.termux/files/usr/bin/bash
# ============================================================
# 一键编译 ir_emit (ARM64 Android 可执行文件)
# 产物: src.c/ir_emit -> 自动拷贝到 APK assets
# 同时确保原厂 HAL 库 consumerir.lito.so 在 assets（从设备拉取或本地）
# 用法: ./build_ir_emit.sh
# 前置: termux 已安装 clang + ndk-sysroot；设备 adb 已连接
# ============================================================
set -e

export PATH="$PREFIX/bin:$PATH"
ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC="$ROOT/src.c/ir_emit.c"
OUT="$ROOT/src.c/ir_emit"
ASSET="$ROOT/app/src/main/assets/ir_emit"
ASSET_SO="$ROOT/app/src/main/assets/consumerir.lito.so"
DEV="${1:-192.168.16.9}"

echo "==> 编译 $SRC"
clang -O2 -o "$OUT" "$SRC"

echo "==> 拷贝到 APK assets: $ASSET"
cp "$OUT" "$ASSET"

# 原厂 HAL 库：优先本地 src.c/，否则从设备拉取
if [ -f "$ROOT/src.c/consumerir.lito.so" ]; then
    echo "==> 拷贝本地原厂库到 assets"
    cp "$ROOT/src.c/consumerir.lito.so" "$ASSET_SO"
elif adb -s "$DEV" pull /vendor/lib64/hw/consumerir.lito.so "$ROOT/src.c/" >/dev/null 2>&1; then
    echo "==> 从设备拉取原厂库到 assets"
    cp "$ROOT/src.c/consumerir.lito.so" "$ASSET_SO"
else
    echo "!! 警告: consumerir.lito.so 不可用，请手动放到 src.c/"
fi

echo "==> 完成: ir_emit=$(ls -la "$OUT" | awk '{print $5}')B, hal_lib=$(ls -la "$ASSET_SO" | awk '{print $5}')B"
