package com.heworkalin.irtest;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.OutputStream;

/**
 * 红外转发 Xposed 模块 —— 劫持系统服务（system_server 的 ConsumerIrService）
 *
 * 链路：
 *   App -> ConsumerIrManager.transmit -> binder -> system_server
 *        -> ConsumerIrService.transmit(pkg, freq, pattern)   [Xposed hook 点]
 *        -> 通过 LocalSocket 转发给后台常驻的模块 App (IRForwardService)
 *        -> App 进程请求 su（标准行为，magisk 授权弹窗）
 *        -> ir_emit -> consumerir.lito.so -> /dev/ir_spi -> 红外
 *
 * 注意：system_server 内不能直接 exec su（SELinux 不允许系统服务请求 su），
 * 因此转发由用户态 App 完成。
 */
public class HookInit implements IXposedHookLoadPackage {

    private static final String SOCKET = IRForwardService.SOCKET_NAME;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) throws Throwable {
        // 模块自身进程：标记已激活（UI 显示用，证明 Xposed 框架已加载本模块）
        if (BuildConfig.APPLICATION_ID.equals(lpparam.packageName)) {
            try {
                XposedHelpers.findAndHookMethod(MainActivity.class.getName(),
                        lpparam.classLoader,
                        "isModuleActivated",
                        XC_MethodReplacement.returnConstant(true));
            } catch (Throwable ignored) {
            }
            return;
        }

        // 只劫持 system_server
        if (!"android".equals(lpparam.packageName)) {
            return;
        }

        Class<?> svc = XposedHelpers.findClass("com.android.server.ConsumerIrService", lpparam.classLoader);
        if (svc == null) {
            XposedBridge.log("IR-Forward: ConsumerIrService not found");
            return;
        }

        // 1. 拦截 transmit：转发给模块 App，阻止走坏的 LineageOS lirc HAL
        XposedHelpers.findAndHookMethod(svc, "transmit", String.class, int.class, int[].class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                try {
                    String pkg = (String) param.args[0];
                    // 过滤模块自身，避免未来自身调用产生回环
                    if (pkg != null && BuildConfig.APPLICATION_ID.equals(pkg)) {
                        return;
                    }
                    int freq = ((Integer) param.args[1]).intValue();
                    int[] pattern = (int[]) param.args[2];
                    if (pattern == null || pattern.length == 0) {
                        return; // 无效数据，继续原逻辑
                    }
                    if (forward(pkg, freq, pattern)) {
                        param.setResult(null); // 转发成功，拦截原调用
                    }
                    // 转发失败（App 未运行等）则放行原方法
                } catch (Throwable t) {
                    XposedBridge.log("IR-Forward: transmit hook error: " + t);
                }
            }
        });

        // 2. hasIrEmitter 恒 true（硬件实际存在，防止上层误判）
        XposedHelpers.findAndHookMethod(svc, "hasIrEmitter", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                param.setResult(Boolean.TRUE);
            }
        });

        // 3. getCarrierFrequencies 返回 38000（原 HAL 属性为空，兜底保证 App 识别可用频率）
        XposedHelpers.findAndHookMethod(svc, "getCarrierFrequencies", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                param.setResult(new int[]{38000, 38000});
            }
        });

        XposedBridge.log("IR-Forward: system ConsumerIrService hooked, socket=" + SOCKET);
    }

    /**
     * 通过 LocalSocket 把 (freq, pattern) 发给后台模块 App。
     *
     * @return true 表示已成功送达 App
     */
    private boolean forward(String pkg, int freq, int[] pattern) {
        LocalSocket socket = null;
        try {
            socket = new LocalSocket();
            // 注意：此 ROM 的 LocalSocket.connect 不支持 timeout 参数（会抛 UnsupportedOperationException），
            // 因此使用无超时版本；抽象 socket 不存在时 connect 会立即失败，不会长期阻塞
            socket.connect(new LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
            OutputStream os = socket.getOutputStream();
            StringBuilder sb = new StringBuilder();
            sb.append(freq);
            for (int v : pattern) {
                sb.append(' ').append(v);
            }
            sb.append('\n');
            os.write(sb.toString().getBytes("UTF-8"));
            os.flush();
            os.close(); // 关闭即 EOF，App 端 readLine 返回
            socket.close();
            XposedBridge.log("IR-Forward: forwarded pkg=" + pkg + " freq=" + freq + " n=" + pattern.length);
            return true;
        } catch (Throwable t) {
            XposedBridge.log("IR-Forward: forward error: " + t);
            try { if (socket != null) socket.close(); } catch (Throwable ignored) {}
            return false;
        }
    }
}
