package com.heworkalin.irtest;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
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
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;

/**
 * 红外转发模块 UI
 * - 点击"授权 Root"触发 magisk su 授权弹窗
 * - 驱动自检：确认 ir_emit 存在、su 可用、原厂 HAL 可加载
 * - 测试发射：发一次 NEC 电源码验证红外
 * - 明确提示 root 风险
 */
public class MainActivity extends Activity {

    private static final String IR_EMIT = "/data/local/tmp/ir_emit";

    private TextView mStatus;
    private Handler mHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUI());
        // 启动后台常驻服务：接收 system_server 转发来的红外命令并执行 su
        try {
            startService(new Intent(this, IRForwardService.class));
        } catch (Throwable t) {
            try {
                startForegroundService(new Intent(this, IRForwardService.class));
            } catch (Throwable t2) {
                // 后台启动限制等，忽略（用户打开界面时通常在前台）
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
        state.setText(isModuleActivated() ? "模块状态：已激活" : "模块状态：未激活（请在 LSPosed 中启用并勾选目标应用）");
        state.setTextColor(isModuleActivated() ? Color.GREEN : Color.RED);
        state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        state.setPadding(0, dp(8), 0, dp(8));
        root.addView(state);

        // 说明
        TextView desc = new TextView(this);
        desc.setText(
            "原理：拦截 App 的 ConsumerIrManager.transmit 调用，\n"
            + "通过 root 调用小米原厂 IR HAL 驱动 /dev/ir_spi 发射。\n"
            + "适用范围：所有使用系统红外接口的应用\n"
            + "（如小米电视遥控器等），无需修改应用本身。");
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
        btnRoot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                authorizeRoot();
            }
        });
        root.addView(btnRoot);

        // 驱动自检按钮
        Button btnCheck = new Button(this);
        btnCheck.setText("② 驱动自检");
        btnCheck.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkDriver();
            }
        });
        root.addView(btnCheck);

        // 测试发射按钮
        Button btnTest = new Button(this);
        btnTest.setText("③ 测试发射（NEC 电源码）");
        btnTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testEmit();
            }
        });
        root.addView(btnTest);

        // 风险提示
        TextView risk = new TextView(this);
        risk.setText(
            "⚠ Root 风险提示\n"
            + "· 本模块需要 root 权限，通过 su 执行系统级调用；\n"
            + "· 仅在你信任的设备上启用；\n"
            + "· 卸载模块即可完全还原，不修改系统分区；\n"
            + "· 使用 magisk 授予/收回 root 权限。");
        risk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        risk.setTextColor(Color.rgb(180, 60, 0));
        risk.setPadding(0, dp(16), 0, 0);
        root.addView(risk);

        scroll.addView(root);
        return scroll;
    }

    /** 触发 magisk su 授权，检查 root 是否可用 */
    private void authorizeRoot() {
        setStatus("正在请求 root 授权…（请在 magisk 弹窗中允许）");
        exec("su -c id", new Callback() {
            @Override
            public void onResult(String output, int exit) {
                boolean ok = output != null && output.contains("uid=0");
                if (ok) {
                    setStatus("Root 授权成功 ✓  " + trim(output));
                    toast("Root 已授权，正在释放驱动…");
                    releaseIrEmit();   // 授权后自动释放内置驱动
                } else {
                    setStatus("Root 授权失败 ✗（请检查 magisk 或换 su 工具）\n" + trim(output));
                    toast("Root 授权失败");
                }
            }
        });
    }

    /** 从 APK assets 释放 ir_emit 到 /data/local/tmp（通过 su cat 写入） */
    private void releaseIrEmit() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream is = getAssets().open("ir_emit");
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                    is.close();
                    final byte[] data = bos.toByteArray();

                    Process p = Runtime.getRuntime().exec(new String[]{"su", "-c",
                            "cat > " + IR_EMIT + " && chmod 755 " + IR_EMIT});
                    OutputStream os = p.getOutputStream();
                    os.write(data);
                    os.flush();
                    os.close();
                    final int exit = p.waitFor();
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (exit == 0) {
                                setStatus("驱动已释放 ✓ (" + data.length + " 字节)，可执行驱动自检");
                            } else {
                                setStatus("驱动释放失败 (exit=" + exit + ")");
                            }
                        }
                    });
                } catch (final Throwable t) {
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setStatus("驱动释放异常: " + t);
                        }
                    });
                }
            }
        }).start();
    }

    /** 检查 ir_emit 存在性 + 原厂 HAL 可加载性 */
    private void checkDriver() {
        setStatus("正在自检…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean emitExists = new File(IR_EMIT).exists();
                if (!emitExists) {
                    // 驱动不存在，尝试释放后再自检
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setStatus("驱动未释放，正在自动释放…");
                        }
                    });
                    releaseIrEmit();
                    try { Thread.sleep(2500); } catch (InterruptedException e) {}
                }
                exec("su -c " + IR_EMIT + " 38000 9000 4500", new Callback() {
                    @Override
                    public void onResult(String output, int exit) {
                        setStatus("自检完成（transmit ret=0 即驱动正常）：\n" + trim(output));
                    }
                });
            }
        }).start();
    }

    /** 发一次 NEC 电源码 */
    private void testEmit() {
        setStatus("正在发射 NEC 电源码…（请用摄像头观察红外灯或对准电视）");
        exec("su -c " + IR_EMIT + " 38000 9000 4500 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 560 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 1690 560 560 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 560 560 1690 560 1690 560 560", new Callback() {
            @Override
            public void onResult(String output, int exit) {
                setStatus("发射结果（ret=0 即成功）：\n" + trim(output));
            }
        });
    }

    private interface Callback {
        void onResult(String output, int exit);
    }

    private void exec(final String cmd, final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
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
                    output = "异常: " + t;
                }
                final String out = output;
                final int ex = exit;
                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        cb.onResult(out, ex);
                    }
                });
            }
        }).start();
    }

    private void setStatus(final String s) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                mStatus.setText("状态：" + s);
            }
        });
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
}
