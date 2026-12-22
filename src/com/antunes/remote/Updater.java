package com.antunes.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Updates inside the app: reads versao.json from the latest release, offers the new version, downloads it with a
 * progress bar and hands it to Android's installer. Android only accepts it when it has the same signature.
 */
final class Updater {
    private static final String BASE = "https://github.com/JoaoAntunesss/TV-Remote-designUNIQUE/releases/latest/download/";
    private static final String DONE = "com.antunes.remote.INSTALL_RESULT";
    private static final long EVERY = 12 * 3600_000L;
    private static final int THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert;

    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean busy, cancelled;
    private boolean waitingPermission;
    private BroadcastReceiver result;
    private int size;

    Updater(Activity a) { act = a; }

    /** Quiet check, at most twice a day. With manual it always asks and always answers. */
    void check(boolean manual) {
        android.content.SharedPreferences p = act.getSharedPreferences("update", Context.MODE_PRIVATE);
        if (busy || (!manual && System.currentTimeMillis() - p.getLong("at", 0) < EVERY)) return;
        new Thread(() -> {
            JSONObject j = null;
            int mine = Integer.MAX_VALUE;
            try {
                mine = act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionCode;
                j = new JSONObject(new String(read(open(BASE + "versao.json")), "UTF-8"));
                p.edit().putLong("at", System.currentTimeMillis()).apply();
            } catch (Exception ignored) { }
            JSONObject found = j;
            boolean newer = j != null && j.optInt("codigo") > mine;
            ui.post(() -> {
                if (gone()) return;
                if (newer) offer(found);
                else if (manual) say(found == null ? "Não consegui procurar. Vê a ligação à internet." : "Já tens a versão mais recente.");
            });
        }).start();
    }

    /** Back from Android's "install unknown apps" screen: carries on by itself. */
    void onResume() {
        if (waitingPermission && act.getPackageManager().canRequestPackageInstalls()) { waitingPermission = false; download(); }
    }

    void onDestroy() {
        cancelled = true;
        if (result != null) { act.unregisterReceiver(result); result = null; }
    }

    private boolean gone() { return act.isFinishing() || act.isDestroyed(); }

    private void offer(JSONObject j) {
        size = j.optInt("tamanho");
        String notes = j.optString("notas").trim();
        new AlertDialog.Builder(act, THEME)
                .setTitle("Versão nova: " + j.optString("versao"))
                .setMessage((notes.isEmpty() ? "" : notes + "\n\n") + "A TV emparelhada e as definições ficam como estão.")
                .setPositiveButton("Atualizar", (d, w) -> start())
                .setNegativeButton("Mais tarde", null)
                .show();
    }

    private void start() {
        if (act.getPackageManager().canRequestPackageInstalls()) { download(); return; }
        new AlertDialog.Builder(act, THEME)
                .setTitle("Falta uma autorização")
                .setMessage("No ecrã seguinte, deixa o Comando TV instalar atualizações. Depois volta atrás e a transferência começa.")
                .setPositiveButton("Continuar", (d, w) -> {
                    waitingPermission = true;
                    act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName())));
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void download() {
        if (busy || gone()) return;
        busy = true;
        cancelled = false;
        int pad = (int) (24 * act.getResources().getDisplayMetrics().density);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad / 3, pad, 0);
        ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        TextView txt = new TextView(act);
        txt.setText("0%");
        col.addView(bar);
        col.addView(txt);
        AlertDialog dlg = new AlertDialog.Builder(act, THEME)
                .setTitle("A descarregar a atualização")
                .setView(col)
                .setCancelable(false)
                .setNegativeButton("Cancelar", (d, w) -> cancelled = true)
                .show();
        new Thread(() -> {
            PackageInstaller pi = act.getPackageManager().getPackageInstaller();
            int id = -1;
            String error = null;
            try {
                HttpURLConnection c = open(BASE + "ComandoTV.apk");
                long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : size, got = 0;
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(act.getPackageName());
                id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("ComandoTV.apk", 0, -1)) {
                        byte[] buf = new byte[64 * 1024];
                        int n, last = -1;
                        while ((n = in.read(buf)) > 0) {
                            if (cancelled) throw new InterruptedException();
                            out.write(buf, 0, n);
                            got += n;
                            int pct = total > 0 ? (int) Math.min(100, got * 100 / total) : 0;
                            if (pct != last) { last = pct; ui.post(() -> { bar.setProgress(pct); txt.setText(pct + "%"); }); }
                        }
                        if (total > 0 && got < total) throw new java.io.IOException("incompleto");
                        s.fsync(out);
                    }
                    listen();
                    Intent i = new Intent(DONE).setPackage(act.getPackageName());
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    s.commit(PendingIntent.getBroadcast(act, id, i, flags).getIntentSender());
                }
            } catch (InterruptedException e) {
                if (id >= 0) pi.abandonSession(id);
            } catch (Exception e) {
                error = "Não consegui descarregar. Vê a ligação e tenta outra vez.";
                if (id >= 0) try { pi.abandonSession(id); } catch (Exception ignored) { }
            }
            busy = false;
            String msg = error;
            ui.post(() -> {
                if (gone()) return;
                dlg.dismiss();
                if (msg != null) say(msg);
            });
        }).start();
    }

    /** Android answers here: first with the "install?" screen to show, later only if something went wrong. */
    private synchronized void listen() {
        if (result != null) return;
        result = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (ask != null && !gone()) act.startActivity(ask);
                } else if (st != PackageInstaller.STATUS_SUCCESS && st != PackageInstaller.STATUS_FAILURE_ABORTED && !gone()) {
                    say("O Android não instalou a atualização. Podes descarregá-la em awdigital.pt/tv-remote.");
                }
            }
        };
        IntentFilter f = new IntentFilter(DONE);
        if (Build.VERSION.SDK_INT >= 33) act.registerReceiver(result, f, Context.RECEIVER_NOT_EXPORTED);
        else act.registerReceiver(result, f);
    }

    private void say(String s) { new AlertDialog.Builder(act, THEME).setMessage(s).setPositiveButton("OK", null).show(); }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(20_000);
        c.setUseCaches(false);
        if (c.getResponseCode() != 200) throw new java.io.IOException("HTTP " + c.getResponseCode());
        return c;
    }

    private static byte[] read(HttpURLConnection c) throws Exception {
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }
}
