# 红外转发 Xposed 模块 (IR Forward)

针对 **LineageOS 移植 ROM** 上红外发射失效的解决方案。
无需重编内核 / 设备树 / ROM 红外 HAL，纯用户态 Xposed 劫持转发。

## 已验证环境

| 项 | 值 |
|---|---|
| 设备型号 | 小米 Redmi K30 5G（代号 picasso） |
| 处理器 | 高通骁龙 765G（SM7250 / lito SoC） |
| 系统版本 | LineageOS 22.2-20250928-UNOFFICIAL-picasso（Android 15，API 35） |
| 构建类型 | lineage_picasso-userdebug（eng.cnmrli test-keys） |
| 内核 | 4.19.314-Hanabi-2.2-g6e7223ac503a-dirty（第三方编译） |
| 失效 HAL | android.hardware.ir-service.lineage（硬编码 open /dev/lirc0） |
| 原厂 HAL 库 | /vendor/lib64/hw/consumerir.lito.so（适配 /dev/ir_spi） |
| 红外设备节点 | /dev/ir_spi（misc 10:60，owner system:system） |

> ⚠️ **兼容性说明**：本方案**仅在上述设备/系统组合上验证过**，
> 不保证完整支持所有设备/ROM。不同机型红外驱动接口（设备节点、ioctl 号、
> 原厂 HAL 库名）差异很大：
> - 其他骁龙机型：需确认 vendor 里存在适配自身 SoC 的原厂 IR HAL 库
>   （库名后缀如 .lito/.sm8250 等）并调整 dlopen 路径
> - 非小米/非高通机型：无 /dev/ir_spi，需重新适配发射通道
> - 不同 ROM：LSPosed/SELinux 规则、su 行为可能不同

## 背景问题

- 设备硬件有红外：`/dev/ir_spi`（小米私有 SPI 驱动，驱动正常）
- 原厂 HAL 库在：`/vendor/lib64/hw/consumerir.lito.so`（适配 ir_spi，可正常发射）
- 但 ROM 的 AIDL IR HAL（`android.hardware.ir-service.lineage`）硬编码打开 **`/dev/lirc0`**（LIRC 标准设备），本机不存在
- 结果：所有 App 调 `ConsumerIrManager.transmit()` 必抛 `IllegalStateException`

## 解决方案架构

```
任意 App
  └─ ConsumerIrManager.transmit(freq, pattern)        [App 进程]
       └─ binder "consumer_ir"
            └─ system_server: ConsumerIrService.transmit
                 └─ Xposed hook（本模块）              [system_server]
                      ├─ 拦截，不调用失效的 LineageOS HAL
                      └─ LocalSocket(抽象 "ir_forward") 转发
                           └─ 模块 App: IRForwardService  [App 进程, 前台服务常驻]
                                └─ 请求 su（magisk 授权）
                                     └─ ir_emit（root 执行）
                                          └─ dlopen consumerir.lito.so
                                               ├─ open("/dev/ir_spi")
                                               ├─ ioctl(0x40046911, len)
                                               ├─ 原厂打包算法
                                               └─ write -> 红外发射 ✅
```

**关键点**：
- system_server 内 **不能** exec su（SELinux 硬限制）→ 转发给普通 App，由 App 申请 root
- 小米万能遥控等 App 的私有加密码在 native 层已解密，劫持到的是**明文脉冲数组**
- 转发失败时放行原方法（行为 = 未装模块），安全兜底
- **linker namespace 坑**：从 App 私有目录启动的进程不允许 dlopen `/vendor/lib64`，
  因此原厂 HAL 库 `consumerir.lito.so` **不内置 APK**，运行时探测设备 vendor 路径
  （`/vendor/lib64/hw/consumerir*.so` 等）并 su 复制到私有目录（`/data` 路径在
  linker permitted 列表内），ir_emit 用 `-l <私有目录>/consumerir.lito.so` 指定；
  这样跟随 ROM 版本且兼容不同 SoC 库名

## 文件结构

```
红外xp版本/
├── app/                          # Xposed 模块 APK (Android)
│   └── src/main/
│       ├── assets/ir_emit        # 内置驱动二进制（build_ir_emit.sh 生成）
│       ├── assets/xposed_init
│       └── java/com/heworkalin/irtest/
│           ├── HookInit.java     # 劫持 system_server ConsumerIrService
│           ├── IRForwardService.java  # 后台服务：socket 接收 + su 发射（前台通知常驻）
│           ├── BootReceiver.java # 开机自启动接收器（BOOT_COMPLETED）
│           ├── MainActivity.java # UI：授权 root / 自检 / 测试发射 / 权限引导
│           └── GlobalApplication.java
├── src.c/
│   ├── ir_emit.c                 # C 源码：dlopen 原厂 HAL 并调用 transmit（支持 -l 指定库路径）
│   └── ir_emit                   # 编译产物（.gitignore 排除）
├── magisk_module/              # SELinux 规则 magisk 模块（system_server 连接 socket 放行）
│   ├── module.prop
│   └── sepolicy.rule           # allow system_server * * *
├── build_ir_emit.sh            # 一键编译 C -> assets（bash 调用）
├── install_magisk_module.sh    # 一键安装 magisk 模块到设备
├── build.gradle
└── README.md
```

## 快速开始

### 1. 编译驱动 (C)

```bash
bash build_ir_emit.sh    # sdcard 无执行位，须用 bash 调用；需要 termux: clang + ndk-sysroot
```

### 2. 编译 APK

用 AIDE 打开项目构建，或命令行 gradle：
```bash
gradle :app:assembleDebug
# 产物: app/build/outputs/apk/debug/app-debug.apk
```

### 3. 安装配置

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
# LSPosed 启用模块，scope 勾选「系统框架」(android)，重启
# 打开模块 App：① 授权 Root（magisk 弹窗允许，自动释放驱动）
#             ② 驱动自检（应显示 transmit ret=0）
#             ③ 测试发射（摄像头看红外闪光）
# ④ 通知栏 & 开机自启动设置：请求通知权限 + 引导开启自启动
# 打开遥控器 App 按电源键 → 电视亮 = 成功
```

> **开机自启动**：模块已注册 `BOOT_COMPLETED` 广播接收器，开机自动拉起
> 前台服务（通知栏常驻），无需手动打开 App 或依赖 Xposed 唤醒。
> 个别国产 ROM 有自启动管理，需在系统设置中允许（App 内④按钮可引导）。

### 4. 安装 SELinux 规则 magisk 模块

system_server 连接 App 抽象 socket 需 SELinux 放行，仓库内已包含 magisk 模块：
```bash
bash install_magisk_module.sh [设备IP]   # 默认 192.168.16.9
# 或手动: push magisk_module/ 到 /data/adb/modules/ir_forward_selinux/
# 安装后重启设备
```
> 规则内容（magisk_module/sepolicy.rule）:
> `allow system_server * * *`（eng 测试机宽松放行，可自行收窄）

## 日志排查

```bash
adb logcat -d | grep IR-Forward
# system_server 侧:
#   IR-Forward: system ConsumerIrService hooked       hook 生效
#   IR-Forward: forwarded pkg=... freq=... n=...      转发成功
#   IR-Forward: forward error: ...                    转发失败（服务未运行）
# App 侧:
#   IR-Forward: listening on ir_forward               服务常驻
#   IR-Forward: cmd: <freq> <p1> <p2> ...             收到命令
#   IR-Forward: emit exit=0                           su 发射成功 ✅
```

## 已验证结果

- [x] `/dev/ir_spi` 驱动正常（open / ioctl 0x40046911 成功）
- [x] 原厂 `consumerir.lito.so` transmit 调用成功（ret=0）
- [x] Xposed 劫持 system_server `ConsumerIrService.transmit` 生效
- [x] Socket 转发 + App 请求 su + ir_emit 发射全链路 `emit exit=0`

## 开发方式

本项目开发过程使用了 **AI 编程工具（pi(deepseek-v4-flash）辅助完成**：
- 日志分析与驱动逆向（consumerir.lito.so 反汇编、ioctl 提取）
- C / Java 代码编写与调试
- 文档生成

人工负责：设备实测、方案决策、构建与验证。

## 风险提示

- 需要 root；仅在你信任的设备上使用
- 卸载 Xposed 模块 + 删除 magisk sepolicy 模块（`/data/adb/modules/ir_forward_selinux/`）即完全还原，不改系统分区
- 服务被系统回收时遥控器失效（fallback 原方法，同未装模块）
