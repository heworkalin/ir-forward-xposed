package com.heworkalin.irtest;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 开机自启动接收器：系统启动完成后自动拉起 IRForwardService（前台服务，通知栏常驻），
 * 无需用户手动打开 App 或依赖 Xposed 唤醒。
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "IR-Forward";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action)) {
            Log.i(TAG, "boot completed, starting IRForwardService");
            try {
                context.startForegroundService(new Intent(context, IRForwardService.class));
            } catch (Throwable t) {
                try {
                    context.startService(new Intent(context, IRForwardService.class));
                } catch (Throwable t2) {
                    Log.e(TAG, "start service on boot failed: " + t2);
                }
            }
        }
    }
}
