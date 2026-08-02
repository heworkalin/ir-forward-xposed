# 红外转发 Xposed 模块 (IR Forward)

针对 **LineageOS 移植 ROM（Redmi K30 5G / picasso）** 上红外发射失效的解决方案。
无需重编内核 / 设备树 / ROM 红外 HAL，纯用户态 Xposed 劫持转发。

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

## 文件结构

```
红外xp版本/
├── app/                          # Xposed 模块 APK (Android)
│   └── src/main/
│       ├── assets/ir_emit        # 内置驱动二进制（build_ir_emit.sh 生成）
│       ├── assets/xposed_init
│       └── java/com/heworkalin/irtest/
│           ├── HookInit.java     # 劫持 system_server ConsumerIrService
│           ├── IRForwardService.java  # 后台服务：socket 接收 + su 发射
│           ├── MainActivity.java # UI：授权 root / 自检 / 测试发射
│           └── GlobalApplication.java
├── src.c/
│   └── ir_emit.c                 # C 源码：dlopen 原厂 HAL 并调用 transmit
├── build_ir_emit.sh              # 一键编译 C -> assets
├── build.gradle
└── README.md
```

## 快速开始

### 1. 编译驱动 (C)

```bash
./build_ir_emit.sh     # 需要 termux: clang + ndk-sysroot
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
# 打开遥控器 App 按电源键 → 电视亮 = 成功
```

### 4. SELinux 规则（持久化）

system_server 连接 App 抽象 socket 需放行，已固化 magisk 模块：
```
/data/adb/modules/ir_forward_selinux/sepolicy.rule
  内容: allow system_server * * *
```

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

## 风险提示

- 需要 root；仅在你信任的设备上使用
- 卸载模块 + 删除 magisk sepolicy 模块即完全还原，不改系统分区
- 服务被系统回收时遥控器失效（fallback 原方法，同未装模块）
