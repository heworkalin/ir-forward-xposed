#!/data/data/com.termux/files/usr/bin/bash
# ============================================================
# 一键编译 ir_emit (ARM64 Android 可执行文件)
# 产物: src.c/ir_emit -> 自动拷贝到 APK assets
# 注意: 原厂 HAL 库 consumerir.lito.so 不内置 APK，
#       App 运行时自动探测设备 vendor 路径并复制到私有目录。
# 用法: bash build_ir_emit.sh
# 前置: termux 已安装 clang + ndk-sysroot
# ============================================================
set -e

export PATH="$PREFIX/bin:$PATH"
ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC="$ROOT/src.c/ir_emit.c"
OUT="$ROOT/src.c/ir_emit"
ASSET="$ROOT/app/src/main/assets/ir_emit"

echo "==> 编译 $SRC"
clang -O2 -o "$OUT" "$SRC"

echo "==> 拷贝到 APK assets: $ASSET"
cp "$OUT" "$ASSET"

echo "==> 完成: ir_emit=$(ls -la "$OUT" | awk '{print $5}')B"
