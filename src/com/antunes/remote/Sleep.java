package com.antunes.remote;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Turns the TV off later, even with the app closed: an alarm wakes the phone, connects to the TV and sends the
 * "sleep" key (unlike the power key, it never turns on a TV that is already off).
 */
public class Sleep extends BroadcastReceiver {
    private static final int K_SLEEP = 223;

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("sleep", Context.MODE_PRIVATE); }

    private static PendingIntent alarm(Context c) {
        return PendingIntent.getBroadcast(c, 7, new Intent(c, Sleep.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** When the TV will be turned off, or 0. */
    static long at(Context c) {
        long t = prefs(c).getLong("at", 0);
        return t > System.currentTimeMillis() ? t : 0;
    }

    static long set(Context c, String host, boolean google, int minutes) {
        long t = System.currentTimeMillis() + minutes * 60_000L;
        prefs(c).edit().putLong("at", t).putString("host", host).putBoolean("google", google).apply();
        c.getSystemService(AlarmManager.class).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, alarm(c));
        return t;
    }

    static void cancel(Context c) {
        prefs(c).edit().remove("at").apply();
        c.getSystemService(AlarmManager.class).cancel(alarm(c));
    }

    @Override
    public void onReceive(Context c, Intent i) {
        SharedPreferences p = prefs(c);
        String host = p.getString("host", "");
        if (p.getLong("at", 0) == 0 || host.isEmpty()) return;
        p.edit().remove("at").apply();
        PendingResult r = goAsync();
        java.util.concurrent.CountDownLatch on = new java.util.concurrent.CountDownLatch(1);
        AtvClient.Listener l = (state, ok) -> { if (ok) on.countDown(); };
        Remote tv = p.getBoolean("google", true) ? new AtvClient(host, l, false) : new AdbClient(host, l);
        new Thread(tv::run).start();
        new Thread(() -> {
            try {
                if (on.await(8, java.util.concurrent.TimeUnit.SECONDS)) {
                    Thread.sleep(300);
                    tv.key(K_SLEEP);
                    Thread.sleep(700); // let it leave before closing
                }
            } catch (InterruptedException ignored) {
            } finally {
                tv.stop();
                r.finish();
            }
        }).start();
    }
}
