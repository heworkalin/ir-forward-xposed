package com.heworkalin.irtest;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;

/**
 * 红外转发模块 UI
 * - 点击"授权 Root"触发 magisk su 授权弹窗
 * - 驱动自检：确认 ir_emit 存在、su 可用、原厂 HAL 可加载
 * - 测试发射：发一次 NEC 电源码验证红外
 * - 明确提示 root 风险
 * 改动：二进制放入应用私有files目录，Java直接写入，移除cat管道；仅chmod与执行使用su
 */
public class MainActivity extends Activity {

    // 移除写死全局路径，运行时动态获取
    private String mIrEmitPath;
    private String mHalLibPath;

    private TextView mStatus;
    private TextView mServiceStatus;
    private Handler mHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 初始化私有目录路径 /data/data/包名/files/ir_emit (+ consumerir.lito.so)
        File filesDir = getFilesDir();
        mIrEmitPath = new File(filesDir, "ir_emit").getAbsolutePath();
        mHalLibPath = new File(filesDir, "consumerir.lito.so").getAbsolutePath();

        setContentView(buildUI());

        // 【完全保留原有逻辑】启动后台常驻服务，不改动
        try {
            startService(new Intent(this, IRForwardService.class));
        } catch (Throwable t) {
            try {
                startForegroundService(new Intent(this, IRForwardService.class));
            } catch (Throwable t2) {
                // 后台启动限制忽略
            }
        }
    }

    private View buildUI() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(20));

        // 标题
        TextView title = new TextView(this);
        title.setText("红外转发（Xposed）");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        // 模块激活状态
        TextView state = new TextView(this);
        boolean activated = isModuleActivated();
        state.setText(activated ? "模块状态：已激活" : "模块状态：未激活（请在 LSPosed 中启用并勾选目标应用）");
        state.setTextColor(activated ? Color.GREEN : Color.RED);
        state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        state.setPadding(0, dp(8), 0, dp(8));
        root.addView(state);

        // 服务/通知/自启动状态
        mServiceStatus = new TextView(this);
        mServiceStatus.setText("服务状态：检查中…");
        mServiceStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mServiceStatus.setTextColor(Color.DKGRAY);
        mServiceStatus.setPadding(0, dp(2), 0, dp(6));
        root.addView(mServiceStatus);

        // 说明
        TextView desc = new TextView(this);
        desc.setText(
                "原理：拦截 App 的 ConsumerIrManager.transmit 调用，\n"
                        + "通过 root 调用小米原厂 IR HAL 驱动 /dev/ir_spi 发射。\n"
                        + "二进制存放应用私有目录，第三方无法读取篡改；仅执行与赋权使用root。\n"
                        + "适用范围：所有使用系统红外接口的应用（如遥控器），无需修改应用本身。");
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        desc.setTextColor(Color.DKGRAY);
        desc.setPadding(0, dp(4), 0, dp(12));
        root.addView(desc);

        // 状态
        mStatus = new TextView(this);
        mStatus.setText("状态：--");
        mStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        mStatus.setPadding(0, dp(4), 0, dp(8));
        root.addView(mStatus);

        // 授权 Root 按钮
        Button btnRoot = new Button(this);
        btnRoot.setText("① 授权 Root（触发 su 授权弹窗）");
        btnRoot.setOnClickListener(v -> authorizeRoot());
        root.addView(btnRoot);

        // 驱动自检按钮
        Button btnCheck = new Button(this);
        btnCheck.setText("② 驱动自检");
        btnCheck.setOnClickListener(v -> checkDriver());
        root.addView(btnCheck);

        // 测试发射按钮
        Button btnTest = new Button(this);
        btnTest.setText("③ 测试发射（NEC 电源码）");
        btnTest.setOnClickListener(v -> testEmit());
        root.addView(btnTest);

        // 通知/自启动设置引导
        Button btnPerm = new Button(this);
        btnPerm.setText("④ 通知栏 & 开机自启动设置");
        btnPerm.setOnClickListener(v -> {
            requestNotificationPermission();
            openAppSettings();
        });
        root.addView(btnPerm);

        // 风险提示
        TextView risk = new TextView(this);
        risk.setText(
                "⚠ Root 风险提示\n"
                        + "· 本模块需要 root 权限，通过 su 执行系统级调用；\n"
                        + "· 仅在你信任的设备上启用；\n"
                        + "· 卸载App自动删除二进制，不修改系统分区；\n"
                        + "· 使用 magisk 授予/收回 root 权限。");
        risk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        risk.setTextColor(Color.rgb(180, 60, 0));
        risk.setPadding(0, dp(16), 0, 0);
        root.addView(risk);

        scroll.addView(root);
        return scroll;
    }

    /** 触发 magisk su 授权，检查 root 是否可用（原有逻辑完全保留） */
    private void authorizeRoot() {
        setStatus("正在请求 root 授权…（请在 magisk 弹窗中允许）");
        exec("su -c id", new Callback() {
            @Override
            public void onResult(String output, int exit) {
                boolean ok = output != null && output.contains("uid=0");
                if (ok) {
                    setStatus("Root 授权成功 ✓  " + trim(output));
                    toast("Root 已授权，正在释放驱动…");
                    releaseIrEmit();
                } else {
                    setStatus("Root 授权失败 ✗（请检查 magisk 或换 su 工具）\n" + trim(output));
                    toast("Root 授权失败");
                }
            }
        });
    }

    /**
     * 释放逻辑：ir_emit 由 Java 直接写入私有目录（自编译工具，内置 assets）；
     * 原厂 HAL 库不内置 APK，改为运行时探测设备 vendor 路径并 su 复制到私有目录
     * （跟随 ROM 版本，兼容多 SoC 库名）；仅 chmod 使用 su。
     */
    private void releaseIrEmit() {
        final String binPath = mIrEmitPath;
        final String libPath = mHalLibPath;
        new Thread(() -> {
            File binFile = new File(binPath);
            File libFile = new File(libPath);
            // 已存在直接跳过
            if (binFile.exists() && libFile.exists()) {
                mHandler.post(() -> setStatus("驱动与HAL库已存在，无需重复释放"));
                return;
            }

            try {
                // ir_emit 强制覆盖写入（自编译工具，版本可能更新；8KB 开销可忽略）
                try (InputStream is = getAssets().open("ir_emit");
                     FileOutputStream fos = new FileOutputStream(binFile)) {
                    byte[] buf = new byte[8192];
                    int len;
                    while ((len = is.read(buf)) != -1) {
                        fos.write(buf, 0, len);
                    }
                }
                if (!libFile.exists()) {
                    String src = probeVendorHal();
                    if (src == null) {
                        throw new RuntimeException("未找到原厂IR HAL库（/vendor 等路径）");
                    }
                    Process cp = Runtime.getRuntime().exec(new String[]{"su", "-c",
                            "cp \"" + src + "\" \"" + libPath + "\" && chmod 700 \"" + libPath + "\""});
                    if (cp.waitFor() != 0) {
                        throw new RuntimeException("复制原厂HAL库失败 (" + src + ")");
                    }
                    final String found = src;
                    mHandler.post(() -> setStatus("已从设备探测到原厂HAL库: " + found));
                }

                // 仅su设置权限700，禁止第三方访问
                Process chmodProc = Runtime.getRuntime().exec(new String[]{"su", "-c", "chmod 700 " + binPath + " " + libPath});
                int exitCode = chmodProc.waitFor();

                mHandler.post(() -> {
                    if (exitCode == 0) {
                        setStatus("驱动与HAL库已就绪 ✓，权限700已设置，可执行驱动自检");
                    } else {
                        setStatus("文件就绪，但权限设置失败");
                    }
                });

            } catch (final Throwable t) {
                mHandler.post(() -> setStatus("驱动释放异常: " + t.getMessage()));
            }
        }).start();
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

    /** 检查 ir_emit 存在性 + 原厂 HAL 可加载性（原有逻辑不变） */
    private void checkDriver() {
        setStatus("正在自检…");
        final String binPath = mIrEmitPath;
        new Thread(() -> {
            boolean emitExists = new File(binPath).exists();
            if (!emitExists) {
                mHandler.post(() -> setStatus("驱动未释放，正在自动释放…"));
                releaseIrEmit();
                try {
                    Thread.sleep(2500);
                } catch (InterruptedException ignored) {}
            }
            exec("su -c " + binPath + " -l " + mHalLibPath + " 38000 9000 4500", new Callback() {
                @Override
                public void onResult(String output, int exit) {
                    setStatus("自检完成（transmit ret=0 即驱动正常）：\n" + trim(output));
                }
            });
        }).start();
    }

    /** 发一次 NEC 电源码（原始码完全保留，仅替换路径变量） */
    private void testEmit() {
        setStatus("正在发射 NEC 电源码…（请用摄像头观察红外灯或对准电视）");
        String cmd = "su -c " + mIrEmitPath + " -l " + mHalLibPath + " 38000 9000 4500 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 560 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 560 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 560";
        exec(cmd, new Callback() {
            @Override
            public void onResult(String output, int exit) {
                setStatus("发射结果（ret=0 即成功）：\n" + trim(output));
            }
        });
    }

    /** 请求通知权限（Android 13+ 运行时权限；旧版本自动授予） */
    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 100);
            }
        }
    }

    /** 更新服务/通知/自启动状态显示 */
    private void updateServiceStatus() {
        StringBuilder sb = new StringBuilder("服务状态：");
        boolean notifOn = true;
        if (Build.VERSION.SDK_INT >= 33) {
            android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
            notifOn = nm != null && nm.areNotificationsEnabled();
        }
        sb.append(notifOn ? "通知已开启" : "通知被禁用");
        sb.append(" ｜ 开机自启动：已注册");
        sb.append(" ｜ 服务：");
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            boolean running = false;
            for (android.app.ActivityManager.RunningServiceInfo info : am.getRunningServices(100)) {
                if (IRForwardService.class.getName().equals(info.service.getClassName())) {
                    running = true;
                    break;
                }
            }
            sb.append(running ? "运行中（通知栏可见）" : "未运行（请在①授权Root后重启App）");
        } catch (Throwable t) {
            sb.append("未知");
        }
        mServiceStatus.setText(sb.toString());
        mServiceStatus.setTextColor(notifOn ? Color.DKGRAY : Color.RED);
    }

    /** 打开应用详情设置，引导用户开启自启动/通知（部分 ROM 需要） */
    private void openAppSettings() {
        try {
            Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable t) {
            toast("无法打开设置: " + t.getMessage());
        }
    }

    private interface Callback {
        void onResult(String output, int exit);
    }

    /** 执行shell工具，原有实现完全不动 */
    private void exec(final String cmd, final Callback cb) {
        new Thread(() -> {
            String output = null;
            int exit = -1;
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
                BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                exit = p.waitFor();
                output = sb.toString();
            } catch (Throwable t) {
                output = "异常: " + t.getMessage();
            }
            final String out = output;
            final int ex = exit;
            mHandler.post(() -> cb.onResult(out, ex));
        }).start();
    }

    private void setStatus(final String s) {
        mHandler.post(() -> mStatus.setText("状态：" + s));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private String trim(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > 200 ? t.substring(0, 200) : t;
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    public static boolean isModuleActivated() {
        return false;
    }

    /**
     * 给 IRForwardService 调用，获取ir_emit绝对路径
     * Service 中调用：String path = MainActivity.getIrEmitPath(getApplicationContext());
     */
    public static String getIrEmitPath(Context ctx) {
        return new File(ctx.getFilesDir(), "ir_emit").getAbsolutePath();
    }
}
