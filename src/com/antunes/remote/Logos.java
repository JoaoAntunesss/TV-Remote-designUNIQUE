package com.antunes.remote;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The official logo of each app: from the phone if it is installed there, otherwise from its Play Store page. Kept on the phone. */
final class Logos {
    private static final int SIZE = 192;
    /** Phone version of some TV apps (same logo). */
    private static final Map<String, String> PHONE = Map.of(
            "com.netflix.ninja", "com.netflix.mediaclient",
            "com.google.android.youtube.tv", "com.google.android.youtube",
            "com.google.android.youtube.tvmusic", "com.google.android.apps.youtube.music",
            "com.amazon.amazonvideo.livingroom", "com.amazon.avod.thirdpartyclient",
            "com.spotify.tv.android", "com.spotify.music");
    private static final Pattern OG = Pattern.compile("property=\"og:image\"\\s+content=\"(https://play-lh\\.googleusercontent\\.com/[^\"=]+)");
    private static final Map<String, Bitmap> memory = new ConcurrentHashMap<>();
    /** No logo found, or no internet: not tried again until the app is opened again. */
    private static final Set<String> missing = ConcurrentHashMap.newKeySet();
    private static final ExecutorService pool = Executors.newFixedThreadPool(3);
    private static final Handler ui = new Handler(Looper.getMainLooper());

    private Logos() { }

    /** Calls back on the main thread, right away when we already have it, and not at all when there is no logo. */
    static void get(Context any, String pkg, Consumer<Bitmap> done) {
        Bitmap m = memory.get(pkg);
        if (m != null) { done.accept(m); return; }
        if (missing.contains(pkg) || !pkg.matches("[\\w.]+")) return;
        Context c = any.getApplicationContext();
        pool.execute(() -> {
            Bitmap b = memory.get(pkg);
            if (b == null) b = find(c, pkg);
            if (b == null) { missing.add(pkg); return; }
            memory.put(pkg, b);
            Bitmap r = b;
            ui.post(() -> done.accept(r));
        });
    }

    private static Bitmap find(Context c, String pkg) {
        if (pkg.equals("com.antunes.player")) return BitmapFactory.decodeResource(c.getResources(), R.drawable.logo_awplayer);
        if (pkg.equals(c.getPackageName())) return installed(c, pkg);
        File f = new File(c.getFilesDir(), "logo-" + pkg + ".png");
        Bitmap b = f.exists() ? BitmapFactory.decodeFile(f.getPath()) : null;
        if (b != null) return b;
        String phone = PHONE.get(pkg);
        b = installed(c, pkg);
        if (b == null && phone != null) b = installed(c, phone);
        if (b == null) b = store(pkg, f);
        if (b == null && phone != null) b = store(phone, f);
        return b;
    }

    private static Bitmap installed(Context c, String pkg) {
        try {
            Drawable d = c.getPackageManager().getApplicationIcon(pkg);
            Bitmap b = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, SIZE, SIZE);
            d.draw(new Canvas(b));
            return b;
        } catch (PackageManager.NameNotFoundException e) { return null; }
    }

    private static Bitmap store(String pkg, File keep) {
        try {
            Matcher m = OG.matcher(new String(read("https://play.google.com/store/apps/details?id=" + pkg), "UTF-8"));
            if (!m.find()) return null;
            byte[] png = read(m.group(1) + "=w" + SIZE + "-h" + SIZE);
            Bitmap b = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (b != null) Files.write(keep.toPath(), png);
            return b;
        } catch (Exception e) { return null; }
    }

    private static byte[] read(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10_000);
        if (c.getResponseCode() != 200) throw new java.io.IOException("HTTP " + c.getResponseCode());
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }
}
