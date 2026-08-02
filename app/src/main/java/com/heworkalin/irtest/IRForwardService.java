package com.heworkalin.irtest;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

/**
 * 后台常驻服务：监听本地 socket，接收 system_server 侧 Xposed hook
 * 转发来的红外命令（"freq p1 p2 ..."），由本 App（正常进程）请求 su
 * 执行 ir_emit 发射。App 请求 su 是标准行为，magisk 会弹授权窗口。
 */
public class IRForwardService extends Service {

    private static final String TAG = "IR-Forward";
    /** 抽象 socket 名（system_server hook 端连接此名字） */
    public static final String SOCKET_NAME = "ir_forward";

    private android.net.LocalServerSocket mServer;

    /** 私有目录中的驱动路径（与 MainActivity 保持一致，避免公有目录风险） */
    private String irEmitPath() {
        return new File(getFilesDir(), "ir_emit").getAbsolutePath();
    }

    /** 私有目录中的原厂 HAL 库路径（/data 路径在 linker permitted 内，可 dlopen） */
    private String halLibPath() {
        return new File(getFilesDir(), "consumerir.lito.so").getAbsolutePath();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // 前台服务：保证后台常驻，等待 system_server 转发命令
        try {
            android.app.NotificationChannel ch = new android.app.NotificationChannel(
                    "ir_fwd", "红外转发", android.app.NotificationManager.IMPORTANCE_LOW);
            android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
            nm.createNotificationChannel(ch);
            android.app.Notification n = new android.app.Notification.Builder(this, "ir_fwd")
                    .setContentTitle("红外转发服务运行中")
                    .setSmallIcon(android.R.drawable.ic_menu_compass)
                    .build();
            startForeground(1, n);
        } catch (Throwable t) {
            Log.w(TAG, "startForeground: " + t);
        }
        startServer();
    }

    private void startServer() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    mServer = new android.net.LocalServerSocket(SOCKET_NAME);
                    Log.i(TAG, "listening on " + SOCKET_NAME);
                    while (!Thread.currentThread().isInterrupted()) {
                        android.net.LocalSocket client = mServer.accept();
                        handleClient(client);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "server error: " + t);
                }
            }
        }).start();
    }

    private void handleClient(final android.net.LocalSocket client) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(client.getInputStream()));
                    String line = br.readLine();
                    if (line != null && line.length() > 0) {
                        Log.i(TAG, "cmd: " + line);
                        emit(line);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "client error: " + t);
                } finally {
                    try { client.close(); } catch (Throwable ignored) {}
                }
            }
        }).start();
    }

    /** 执行红外发射：确保驱动存在 -> su 执行 ir_emit -l <hal_lib> */
    private void emit(String line) {
        try {
            final String binPath = irEmitPath();
            final String libPath = halLibPath();
            ensureIrEmit();
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c",
                    binPath + " -l " + libPath + " " + line});
            // 关闭 stdin，避免 su 等待
            OutputStream os = p.getOutputStream();
            os.write('\n');
            os.flush();
            os.close();
            if (p.waitFor(5000, TimeUnit.MILLISECONDS)) {
                Log.i(TAG, "emit exit=" + p.exitValue());
            } else {
                p.destroy();
                Log.w(TAG, "emit timeout");
            }
        } catch (Throwable t) {
            Log.e(TAG, "emit error: " + t);
        }
    }

    /**
     * 确保私有目录中的驱动与 HAL 库存在：ir_emit 由 Java 直接写入；
     * 原厂 HAL 库运行时探测 vendor 路径并 su 复制到私有目录；仅 chmod 使用 su。
     */
    private void ensureIrEmit() {
        final File ir = new File(irEmitPath());
        final File so = new File(halLibPath());
        if (ir.exists() && ir.length() > 1000 && so.exists() && so.length() > 1000) return;
        try {
            // 释放 ir_emit（自编译工具，内置 assets）
            if (!ir.exists() || ir.length() <= 1000) {
                writeAsset("ir_emit", ir);
                Log.i(TAG, "ir_emit written");
            }
            // 释放原厂 HAL 库：探测 + su 复制（不内置 APK，跟随 ROM）
            if (!so.exists() || so.length() <= 1000) {
                String src = probeVendorHal();
                if (src == null) {
                    Log.e(TAG, "原厂IR HAL库未找到");
                    return;
                }
                Process cp = Runtime.getRuntime().exec(new String[]{"su", "-c",
                        "cp \"" + src + "\" \"" + so.getAbsolutePath() + "\" && chmod 700 \"" + so.getAbsolutePath() + "\""});
                cp.waitFor(5000, TimeUnit.MILLISECONDS);
                Log.i(TAG, "hal copied from " + src + " exit=" + cp.exitValue());
            }
            // 仅 chmod 使用 su（root 设置 700，禁止第三方访问）
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c",
                    "chmod 700 " + ir.getAbsolutePath() + " " + so.getAbsolutePath()});
            p.waitFor(5000, TimeUnit.MILLISECONDS);
            Log.i(TAG, "chmod exit=" + p.exitValue());
        } catch (Throwable t) {
            Log.e(TAG, "release error: " + t);
        }
    }

    /** 探测设备上的原厂 IR HAL 库路径（按候选路径，取第一个存在的） */
    private String probeVendorHal() {
        try {
            String cmd = "for p in /vendor/lib64/hw/consumerir*.so /vendor/lib/hw/consumerir*.so "
                    + "/system/lib64/hw/consumerir*.so /system/lib/hw/consumerir*.so "
                    + "/odm/lib64/hw/consumerir*.so; do [ -f \"$p\" ] && echo \"$p\" && break; done";
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.length() > 0 && line.endsWith(".so")) {
                    return line;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void writeAsset(String name, File target) throws Exception {
        InputStream is = getAssets().open(name);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
        is.close();
        FileOutputStream fos = new FileOutputStream(target);
        fos.write(bos.toByteArray());
        fos.flush();
        fos.close();
    }

    @Override
    public void onDestroy() {
        try { if (mServer != null) mServer.close(); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
