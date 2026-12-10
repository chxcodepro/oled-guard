package com.oledguard.ui;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import com.oledguard.Keys;
import com.oledguard.R;

import java.util.Locale;

/**
 * 接收系统框架里的引擎发来的事件并发通知。
 * Manifest 里要求发送方持有 PERM_CONTROL：系统进程天然通过，其他应用伪造不了。
 */
public class EventReceiver extends BroadcastReceiver {
    private static final String CH_REMIND = "remind";
    private static final String CH_SUMMARY = "summary";
    private static final int ID_REMIND = 1;
    private static final int ID_SUMMARY = 2;

    @Override
    public void onReceive(Context c, Intent i) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        nm.createNotificationChannel(new NotificationChannel(CH_REMIND, "长时间静止提醒",
                NotificationManager.IMPORTANCE_DEFAULT));
        nm.createNotificationChannel(new NotificationChannel(CH_SUMMARY, "游戏结束小结",
                NotificationManager.IMPORTANCE_LOW));

        String label = appLabel(c, i.getStringExtra("pkg"));
        String channel;
        String title;
        String text;
        int id;
        if (Keys.ACTION_REMIND.equals(i.getAction())) {
            int minutes = i.getIntExtra("minutes", 0);
            int dim = i.getIntExtra("dim", 0);
            channel = CH_REMIND;
            id = ID_REMIND;
            title = "屏幕停在同一画面太久了";
            text = String.format(Locale.CHINA, "「%s」在高亮度下已经停了约 %d 分钟。%s", label, minutes,
                    dim > 0 ? "屏幕已自动调暗 " + dim + "%，画面一动就会恢复。" : "建议调低亮度或换个画面。");
        } else if (Keys.ACTION_SUMMARY.equals(i.getAction())) {
            channel = CH_SUMMARY;
            id = ID_SUMMARY;
            title = label + "：本次防烧屏小结";
            text = String.format(Locale.CHINA,
                    "游戏 %d 分钟，其中高亮度 %d 分钟；亮度封顶生效 %d 分钟，静态按键压暗 %d 分钟（最多 %d 格）。",
                    min(i.getIntExtra("total", 0)), min(i.getIntExtra("high", 0)),
                    min(i.getIntExtra("cap", 0)), min(i.getIntExtra("hud", 0)), i.getIntExtra("cells", 0));
        } else {
            return;
        }
        PendingIntent pi = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, channel)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try {
            nm.notify(id, n);
        } catch (SecurityException ignored) {
            // 用户没给通知权限
        }
    }

    private static int min(int sec) {
        return Math.round(sec / 60f);
    }

    private static String appLabel(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return "当前应用";
        }
        try {
            PackageManager pm = c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable t) {
            return pkg;
        }
    }
}
