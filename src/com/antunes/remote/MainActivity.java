package com.antunes.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputFilter;
import android.text.InputType;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Comando TV: the phone remote for Android TVs and boxes. Four tabs: the remote, the apps, the TV screen and
 * sending files. Works in portrait and landscape.
 */
public class MainActivity extends Activity implements AtvClient.Listener {
    static final int BG = 0xFF0D0E10, BAR = 0xFF121316, CARD = 0xFF1C1E21, DIAL_ON = 0xFF2C2F34, TXT = 0xFFF3F2EE,
            MUT = 0xFF9A9A96, GREEN = 0xFF34C759, RED = 0xFFFF6B5E;
    private static final Locale PT = new Locale("pt", "PT");
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Updater updater;
    private Remote client;
    /** ADB to boxes without our home screen (keys too, when the box has no Google remote service). */
    private AdbClient adb;
    /** What this TV can do: our home screen (8765), Google's remote service (6466), network ADB (5555). */
    private boolean hasLauncher, hasAtv, hasAdb;
    private TextView status, tvName, nowTitle, nowSub;
    private View dot, nowCard;
    private ImageView nowArt, mirror;
    /** Live video of the TV screen (through ADB); the still picture is the fallback. */
    private android.view.TextureView video;
    private LiveScreen live;
    private boolean liveFailed;
    /** We already asked the TV to open Comando TV (screen sharing) this session. */
    private boolean askedTvShare;
    private TextView mirrorMsg;
    private GridLayout apps;
    private LinearLayout bgChips, routinesBox;
    /** The routine running now, or null. */
    private volatile Routine running;
    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private WifiManager.MulticastLock lock;
    private boolean pairing, mirrorOn, visible;
    private String appsJson;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BAR);
        loadCaps();
        setContentView(build());
        showCachedApps();
        takeShare(getIntent());
        updater = new Updater(this);
        updater.check(false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        updater.onDestroy();
        disconnect();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        takeShare(i);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        rebuild();
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        updater.onResume();
        if (listening) { // back from the voice screen: the connection was kept
            listening = false;
            if (tvReady()) { ui.post(nowLoop); ui.post(mirrorLoop); return; }
        }
        String host = host();
        if (host.isEmpty()) discover();
        else connect(host);
        ui.post(mirrorLoop);
    }

    @Override
    protected void onPause() {
        super.onPause();
        visible = false;
        if (listening) return; // the TV forgets its open text box if we leave
        if (client != null) client.stop();
        client = null;
        stopLive();
        if (adb != null) adb.stop();
        adb = null;
        stopDiscovery();
    }

    private void loadCaps() {
        String c = prefs.getString("caps:" + host(), "L");
        hasLauncher = c.contains("L"); hasAtv = c.contains("G"); hasAdb = c.contains("A");
    }

    private String host() { return prefs.getString("host", ""); }

    // ------------------------------------------------------------ look

    private static final int T_REMOTE = 0, T_APPS = 1, T_SCREEN = 2, T_SEND = 3;
    private int tab = T_REMOTE;
    private final View[] pages = new View[4];
    private final Icon[] tabIcons = new Icon[4];
    private final TextView[] tabTexts = new TextView[4];
    private LinearLayout shortcuts;

    private boolean wide() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    /** Portrait: one page per tab, with the tabs at the bottom. Landscape: the remote on the left, the other tabs on the right. */
    private View build() {
        stopLive();
        LinearLayout root = vlay();
        root.setBackgroundColor(BG);
        pages[T_APPS] = scroll(appsPage());
        pages[T_SCREEN] = scroll(screenPage());
        pages[T_SEND] = scroll(sendPage());
        FrameLayout body = new FrameLayout(this);
        for (int i = T_APPS; i <= T_SEND; i++) body.addView(pages[i], new FrameLayout.LayoutParams(-1, -1));
        if (wide()) {
            pages[T_REMOTE] = null;
            if (tab == T_REMOTE) tab = T_APPS;
            LinearLayout row = hlay();
            row.setGravity(Gravity.TOP);
            LinearLayout left = vlay();
            left.setPadding(dp(20), dp(10), dp(10), dp(10));
            left.addView(header());
            left.addView(remotePage());
            row.addView(scroll(left), new LinearLayout.LayoutParams(0, -1, 0.44f));
            LinearLayout right = vlay();
            right.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
            right.addView(tabs(), new LinearLayout.LayoutParams(-1, dp(62)));
            row.addView(right, new LinearLayout.LayoutParams(0, -1, 0.56f));
            root.addView(row, new LinearLayout.LayoutParams(-1, -1));
        } else {
            LinearLayout head = vlay();
            head.setPadding(dp(20), dp(8), dp(20), dp(4));
            head.addView(header());
            root.addView(head);
            LinearLayout rp = vlay();
            rp.setPadding(dp(20), 0, dp(20), dp(12));
            rp.addView(remotePage());
            pages[T_REMOTE] = scroll(rp);
            body.addView(pages[T_REMOTE], new FrameLayout.LayoutParams(-1, -1));
            root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
            root.addView(tabs(), new LinearLayout.LayoutParams(-1, dp(66)));
        }
        showTab(tab);
        return root;
    }

    private ScrollView scroll(View v) {
        ScrollView s = new ScrollView(this);
        s.setVerticalScrollBarEnabled(false);
        s.setFillViewport(true);
        s.addView(v);
        return s;
    }

    private View tabs() {
        LinearLayout bar = hlay();
        bar.setBackgroundColor(BAR);
        int[] icons = {Icon.REMOTE, Icon.APPS, Icon.SCREEN, Icon.SEND};
        String[] names = {"Comando", "Apps", "Ecrã", "Enviar"};
        for (int i = wide() ? 1 : 0; i < 4; i++) {
            int n = i;
            LinearLayout t = vlay();
            t.setGravity(Gravity.CENTER);
            ImageView iv = new ImageView(this);
            tabIcons[i] = new Icon(icons[i], MUT);
            iv.setImageDrawable(tabIcons[i]);
            t.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
            tabTexts[i] = text(12, MUT, "sans-serif-medium");
            tabTexts[i].setText(names[i]);
            t.addView(tabTexts[i], lp(-2, -2, 0, dp(3), 0, 0));
            t.setContentDescription(names[i]);
            t.setOnClickListener(v -> showTab(n));
            bar.addView(t, new LinearLayout.LayoutParams(0, -1, 1f));
        }
        return bar;
    }

    private void showTab(int n) {
        tab = n;
        for (int i = 0; i < 4; i++) {
            if (pages[i] != null) pages[i].setVisibility(i == n ? View.VISIBLE : View.GONE);
            if (i == T_REMOTE && wide()) continue;
            tabIcons[i].setColor(i == n ? TXT : MUT);
            tabTexts[i].setTextColor(i == n ? TXT : MUT);
        }
        // the picture of the TV only runs while its tab is open
        mirrorOn = n == T_SCREEN;
        if (mirrorOn) ui.post(mirrorLoop); else stopLive();
    }

    private View header() {
        LinearLayout head = hlay();
        LinearLayout who = vlay();
        LinearLayout line = hlay();
        tvName = text(20, TXT, "sans-serif-medium");
        tvName.setText(prefs.getString("name", "TV"));
        tvName.setSingleLine(true);
        tvName.setMaxWidth(dp(210));
        tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        line.addView(tvName);
        ImageView more = new ImageView(this);
        more.setImageDrawable(new Icon(Icon.DOWN, MUT));
        line.addView(more, lp(dp(18), dp(18), dp(6), dp(2), 0, 0));
        who.addView(line);
        LinearLayout st = hlay();
        dot = new View(this);
        GradientDrawable dd = new GradientDrawable();
        dd.setShape(GradientDrawable.OVAL);
        dd.setColor(MUT);
        dot.setBackground(dd);
        st.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        status = text(13, MUT, null);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        st.addView(status, lp(-2, -2, dp(6), 0, 0, 0));
        who.addView(st, lp(-2, -2, 0, dp(1), 0, 0));
        showStatus(client != null && client.connected() ? "Ligada" : "A ligar…", client != null && client.connected());
        who.setContentDescription("Escolher a TV e opções");
        who.setOnClickListener(v -> tvMenu());
        head.addView(who, new LinearLayout.LayoutParams(0, -2, 1f));
        View power = button(Icon.POWER, RED, dp(24), "Ligar ou desligar. Mantém para desligar mais tarde", () -> key(AtvClient.K_POWER), this::sleepMenu);
        head.addView(power, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return head;
    }

    private void showStatus(String s, boolean on) {
        status.setText(s);
        ((GradientDrawable) dot.getBackground()).setColor(on ? GREEN : MUT);
    }

    /** The remote itself: arrows, volume, channel, playing and the shortcuts to apps. */
    private View remotePage() {
        LinearLayout col = vlay();
        col.addView(nowPlaying(), lp(-1, -2, 0, dp(10), 0, 0));

        Pad pad = new Pad(this);
        pad.arrows = prefs.getBoolean("arrows", true);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        // as big as the phone allows while everything still fits without scrolling
        int size = wide() ? dp(200) : Math.max(dp(204), Math.min(dm.widthPixels - dp(72), Math.min(dp(310), dm.heightPixels - dp(546))));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(pad.arrows ? size : -1, size);
        pp.gravity = Gravity.CENTER_HORIZONTAL;
        pp.topMargin = dp(12);
        col.addView(pad, pp);

        col.addView(row(dp(54),
                named(button(Icon.RETURN, TXT, dp(18), "Voltar", () -> key(AtvClient.K_BACK), null), "Voltar"),
                named(button(Icon.HOME, TXT, dp(18), "Ecrã inicial", () -> key(AtvClient.K_HOME), null), "Início"),
                named(button(Icon.MENU, TXT, dp(18), "Menu", () -> key(AtvClient.K_MENU), null), "Menu")), lp(-1, -2, 0, dp(16), 0, 0));

        LinearLayout block = hlay();
        block.addView(rocker("Volume", Icon.PLUS, AtvClient.K_VOL_UP, Icon.MINUS, AtvClient.K_VOL_DOWN), new LinearLayout.LayoutParams(dp(72), dp(142)));
        LinearLayout mid = vlay();
        mid.addView(row(dp(66),
                named(button(Icon.MUTE, TXT, dp(18), "Sem som", () -> key(AtvClient.K_MUTE), null), "Sem som"),
                named(button(Icon.INPUT, TXT, dp(18), "Fontes HDMI", this::sources, null), "Fontes")));
        mid.addView(row(dp(66),
                named(button(Icon.SEARCH, TXT, dp(18), "Pesquisar", () -> key(AtvClient.K_SEARCH), null), "Pesquisar"),
                named(button(Icon.KEYBOARD, TXT, dp(18), "Escrever ou falar", this::typeText, null), "Escrever")), lp(-1, -2, 0, dp(10), 0, 0));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, -2, 1f);
        mp.setMargins(dp(10), 0, dp(10), 0);
        block.addView(mid, mp);
        block.addView(rocker("Canal", Icon.UP, AtvClient.K_CH_UP, Icon.DOWN, AtvClient.K_CH_DOWN), new LinearLayout.LayoutParams(dp(72), dp(142)));
        col.addView(block, lp(-1, -2, 0, dp(10), 0, 0));

        col.addView(playRow(), lp(-1, -2, 0, dp(10), 0, 0));

        shortcuts = hlay();
        col.addView(shortcuts, lp(-1, -2, 0, dp(14), 0, 0));
        fillShortcuts();
        return col;
    }

    private View playRow() {
        return row(dp(50),
                button(Icon.REW, TXT, dp(18), "Recuar", () -> key(AtvClient.K_REWIND), null),
                button(Icon.PLAY_PAUSE, TXT, dp(18), "Reproduzir ou pausar", () -> key(AtvClient.K_PLAY_PAUSE), null),
                button(Icon.FWD, TXT, dp(18), "Avançar", () -> key(AtvClient.K_FAST_FORWARD), null));
    }

    private View nowPlaying() {
        LinearLayout now = hlay();
        now.setPadding(dp(8), dp(8), dp(14), dp(8));
        now.setBackground(card(dp(16)));
        nowArt = new ImageView(this);
        nowArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        clip(nowArt, dp(10));
        now.addView(nowArt, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout nt = vlay();
        nowTitle = text(14, TXT, "sans-serif-medium");
        nowTitle.setSingleLine(true);
        nowTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nowSub = text(12, MUT, null);
        nowSub.setSingleLine(true);
        nowSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nt.addView(nowTitle);
        nt.addView(nowSub);
        now.addView(nt, lp(0, -2, dp(12), 0, 0, 0));
        ((LinearLayout.LayoutParams) nt.getLayoutParams()).weight = 1f;
        now.setVisibility(View.GONE);
        nowCard = now;
        return now;
    }

    private void sources() {
        if (hasLauncher) pickInput(false); else key(AtvClient.K_TV_INPUT);
    }

    // ------------------------------------------------------------ the other tabs

    private LinearLayout page() {
        LinearLayout col = vlay();
        col.setPadding(dp(20), dp(6), dp(20), dp(20));
        return col;
    }

    private View appsPage() {
        LinearLayout col = page();
        TextView hint = text(13, MUT, null);
        hint.setText("Toca para abrir na TV. Mantém para pôr nos atalhos.");
        col.addView(hint, lp(-1, -2, 0, dp(6), 0, dp(14)));
        apps = new GridLayout(this);
        apps.setColumnCount(3);
        col.addView(apps, new LinearLayout.LayoutParams(-1, -2));

        col.addView(section("Rotinas"));
        routinesBox = vlay();
        col.addView(routinesBox, new LinearLayout.LayoutParams(-1, -2));
        fillRoutines();

        col.addView(section("Na TV"));
        Object[][] acts = hasLauncher ? new Object[][]{
            {Icon.INPUT, "Fontes HDMI", (Runnable) this::sources},
            {Icon.GEAR, "Definições", (Runnable) () -> key(AtvClient.K_SETTINGS)},
            {Icon.APPS, "Todas as apps", (Runnable) () -> tvDo("apps")},
            {Icon.SPLIT, "Ecrã dividido", (Runnable) () -> pickInput(true)},
            {Icon.FIRE, "Lareira", (Runnable) () -> tvDo("fire")},
            {Icon.CLOCK, "Relógio", (Runnable) () -> tvDo("clock")},
        } : new Object[][]{ // any Android TV or box
            {Icon.INPUT, "Fontes HDMI", (Runnable) this::sources},
            {Icon.GEAR, "Definições", (Runnable) () -> key(AtvClient.K_SETTINGS)},
            {Icon.APPS, "Todas as apps", (Runnable) () -> key(K_ALL_APPS)},
        };
        for (Object[] a : acts) col.addView(item((int) a[0], (String) a[1], null, (Runnable) a[2]), lp(-1, dp(54), 0, 0, 0, dp(8)));
        col.addView(item(Icon.POWER, "Desligar mais tarde", null, this::sleepMenu), lp(-1, dp(54), 0, 0, 0, dp(8)));

        // background theme of the TV home screen (only with our home screen)
        bgChips = hlay();
        if (hasLauncher) col.addView(section("Fundo do ecrã inicial"));
        String[][] modes = {{"canal", "Canal"}, {"lareira", "Lareira"}, {"fotos", "Fotos"}};
        for (String[] m : modes) {
            TextView c = chip(m[1]);
            c.setTag(m[0]);
            c.setOnClickListener(v -> setBg(m[0]));
            bgChips.addView(c, lp(-2, dp(40), 0, 0, dp(8), 0));
        }
        markBg(prefs.getString("bg", ""));
        if (hasLauncher) col.addView(bgChips);
        return col;
    }

    private View screenPage() {
        LinearLayout col = page();
        FrameLayout box = new FrameLayout(this) {
            @Override protected void onMeasure(int w, int h) {
                int width = MeasureSpec.getSize(w);
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY));
            }
        };
        box.setBackground(card(dp(16)));
        clip(box, dp(16));
        video = new android.view.TextureView(this);
        video.setVisibility(View.GONE);
        box.addView(video, new FrameLayout.LayoutParams(-1, -1));
        mirror = new ImageView(this);
        mirror.setScaleType(ImageView.ScaleType.FIT_CENTER);
        box.addView(mirror, new FrameLayout.LayoutParams(-1, -1));
        mirrorMsg = text(13, MUT, null);
        mirrorMsg.setGravity(Gravity.CENTER);
        mirrorMsg.setPadding(dp(16), 0, dp(16), 0);
        mirrorMsg.setText("A ligar ao ecrã da TV…");
        box.addView(mirrorMsg, new FrameLayout.LayoutParams(-1, -1));
        // the picture also works as a touchpad
        Pad overlay = new Pad(this);
        overlay.ghost = true;
        box.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        col.addView(box, lp(-1, -2, 0, dp(6), 0, 0));
        TextView hint = text(13, MUT, null);
        hint.setText("Desliza em cima da imagem para andar na TV e toca para OK.");
        col.addView(hint, lp(-1, -2, 0, dp(12), 0, dp(14)));
        if (!wide()) { // in landscape the remote is right beside it
            col.addView(row(dp(54),
                    button(Icon.RETURN, TXT, dp(18), "Voltar", () -> key(AtvClient.K_BACK), null),
                    button(Icon.HOME, TXT, dp(18), "Ecrã inicial", () -> key(AtvClient.K_HOME), null),
                    button(Icon.MENU, TXT, dp(18), "Menu", () -> key(AtvClient.K_MENU), null)));
            col.addView(playRow(), lp(-1, -2, 0, dp(10), 0, 0));
        }
        return col;
    }

    private View sendPage() {
        LinearLayout col = page();
        TextView hint = text(13, MUT, null);
        hint.setText("Envia do telemóvel para a TV. Também podes usar «Partilhar» na galeria ou no YouTube.");
        col.addView(hint, lp(-1, -2, 0, dp(6), 0, dp(14)));
        Object[][] opts = {{Icon.IMAGE, "Fotos e vídeos", "Ver na TV ou guardar lá"}, {Icon.MUSIC, "Música", "Ouvir na TV"},
                {Icon.FILE, "Outros ficheiros", "Ficam guardados na TV"}, {Icon.LINK, "Um link", "YouTube, site…"}};
        for (int i = 0; i < opts.length; i++) {
            int n = i;
            col.addView(item((int) opts[i][0], (String) opts[i][1], (String) opts[i][2], () -> pickToSend(n)), lp(-1, dp(66), 0, 0, 0, dp(10)));
        }
        return col;
    }

    // ------------------------------------------------------------ shortcuts to apps (chosen by the user, one set per TV)

    private static final int SLOTS = 4;

    private JSONArray appList() {
        try { return new JSONArray(appsJson == null ? "[]" : appsJson); } catch (Exception e) { return new JSONArray(); }
    }

    private JSONObject appByPkg(String pkg) {
        JSONArray a = appList();
        for (int i = 0; i < a.length(); i++) { JSONObject o = a.optJSONObject(i); if (o != null && pkg.equals(o.optString("pkg"))) return o; }
        return null;
    }

    /** The packages in each place; "" is an empty place. Until the user picks, the best known apps that this TV has. */
    private String[] slots() {
        String[] out = {"", "", "", ""};
        String s = prefs.getString("fav:" + host(), null);
        if (s != null) {
            String[] p = s.split(",", -1);
            for (int i = 0; i < SLOTS && i < p.length; i++) out[i] = p[i];
            return out;
        }
        int n = 0;
        for (String k : new String[]{"com.google.android.youtube.tv", "com.netflix.ninja", "com.antunes.player", "com.amazon.amazonvideo.livingroom",
                "com.disney.disneyplus", "com.wbd.stream", "com.spotify.tv.android"})
            if (n < SLOTS && appByPkg(k) != null) out[n++] = k;
        return out;
    }

    private void setSlot(int i, String pkg) {
        String[] s = slots();
        for (int j = 0; j < SLOTS; j++) if (!pkg.isEmpty() && s[j].equals(pkg)) s[j] = s[i]; // already there: swap places
        s[i] = pkg;
        prefs.edit().putString("fav:" + host(), android.text.TextUtils.join(",", s)).apply();
        fillShortcuts();
    }

    private void fillShortcuts() {
        if (shortcuts == null) return;
        shortcuts.removeAllViews();
        String[] s = slots();
        for (int i = 0; i < SLOTS; i++) {
            int n = i;
            String pkg = s[i];
            FrameLayout f = new FrameLayout(this);
            f.setBackground(card(dp(14)));
            clip(f, dp(14));
            if (pkg.isEmpty()) {
                ImageView plus = new ImageView(this);
                plus.setImageDrawable(new Icon(Icon.PLUS, MUT));
                f.addView(plus, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
                f.setContentDescription("Escolher uma app para este atalho");
                press(f, null, null, () -> pickSlot(n), null, 0);
            } else {
                JSONObject o = appByPkg(pkg);
                String label = o == null ? appName(pkg) : o.optString("label", pkg);
                f.addView(appFace(o, pkg, label, dp(34), () -> { }), new FrameLayout.LayoutParams(-1, -1));
                f.setContentDescription("Abrir " + label + ". Mantém para mudar");
                press(f, null, null, () -> openApp(pkg), () -> pickSlot(n), 0);
            }
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(48), 1f);
            p.leftMargin = i == 0 ? 0 : dp(8);
            shortcuts.addView(f, p);
        }
    }

    /** The app's picture from the TV; without one, its official logo; its name until the logo arrives. onLogo: when it does. */
    private View appFace(JSONObject o, String pkg, String label, int logoSize, Runnable onLogo) {
        byte[] jpg = Base64.decode(o == null ? "" : o.optString("img", ""), Base64.DEFAULT);
        Bitmap bm = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
        if (bm != null) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(bm);
            onLogo.run();
            return iv;
        }
        FrameLayout f = new FrameLayout(this);
        TextView t = text(13, TXT, "sans-serif-medium");
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(5), 0, dp(5), 0);
        t.setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP);
        f.addView(t, new FrameLayout.LayoutParams(-1, -1));
        ImageView logo = new ImageView(this);
        clip(logo, logoSize / 4);
        f.addView(logo, new FrameLayout.LayoutParams(logoSize, logoSize, Gravity.CENTER));
        Logos.get(this, pkg, b -> { logo.setImageBitmap(b); t.setVisibility(View.GONE); onLogo.run(); });
        return f;
    }

    private void openApp(String pkg) {
        if (!tvReady()) { toast("A TV não está ligada"); return; }
        client.open(pkg);
    }

    private void pickSlot(int i) {
        JSONArray a = appList();
        boolean has = !slots()[i].isEmpty();
        if (a.length() == 0) { toast("Ainda não tenho a lista de apps da TV"); return; }
        List<String> names = new ArrayList<>(), pkgs = new ArrayList<>();
        if (has) { names.add("Deixar vazio"); pkgs.add(""); }
        for (int j = 0; j < a.length(); j++) {
            JSONObject o = a.optJSONObject(j);
            if (o == null) continue;
            pkgs.add(o.optString("pkg"));
            names.add(o.optString("label", o.optString("pkg")));
        }
        dialog().setTitle("App deste atalho").setItems(names.toArray(new String[0]), (d, w) -> setSlot(i, pkgs.get(w)))
                .setNegativeButton("Cancelar", null).show();
    }

    /** Holding an app in the list: which place it takes. */
    private void addShortcut(String pkg) {
        String[] s = slots();
        String[] names = new String[SLOTS];
        for (int i = 0; i < SLOTS; i++) {
            if (s[i].equals(pkg)) { toast("Já está nos atalhos"); return; }
            if (s[i].isEmpty()) { setSlot(i, pkg); toast("Ficou nos atalhos do comando"); return; }
            JSONObject o = appByPkg(s[i]);
            names[i] = o == null ? appName(s[i]) : o.optString("label", s[i]);
        }
        dialog().setTitle("Trocar com qual atalho?").setItems(names, (d, w) -> setSlot(w, pkg)).setNegativeButton("Cancelar", null).show();
    }

    // ------------------------------------------------------------ routines: several keys with one touch (one list per TV)

    private List<Routine> routines() { return Routine.parse(prefs.getString("rot:" + host(), "")); }

    private void saveRoutines(List<Routine> l) {
        prefs.edit().putString("rot:" + host(), Routine.save(l)).apply();
        fillRoutines();
    }

    private void fillRoutines() {
        if (routinesBox == null) return;
        routinesBox.removeAllViews();
        List<Routine> l = routines();
        for (int i = 0; i < l.size(); i++) {
            int n = i;
            Routine r = l.get(i);
            List<String> what = new ArrayList<>();
            for (String s : r.steps) what.add(stepName(s));
            View v = item(Icon.PLAY_PAUSE, r.name, android.text.TextUtils.join(", ", what), () -> runRoutine(r), () -> editRoutine(r, n));
            v.setContentDescription("Rotina " + r.name + ". Mantém para mudar");
            routinesBox.addView(v, lp(-1, dp(64), 0, 0, 0, dp(8)));
        }
        routinesBox.addView(item(Icon.PLUS, "Criar uma rotina", l.isEmpty() ? "Vários passos com um só toque" : null, this::newRoutine), lp(-1, l.isEmpty() ? dp(64) : dp(54), 0, 0, 0, dp(8)));
    }

    private String stepName(String s) {
        int n = Routine.kind(s).equals("app") ? 0 : Routine.number(s);
        switch (Routine.kind(s)) {
            case "app":
                JSONObject o = appByPkg(Routine.arg(s));
                return "Abrir " + (o == null ? appName(Routine.arg(s)) : o.optString("label", Routine.arg(s)));
            case "vol": return (n > 0 ? "Subir o volume " : "Baixar o volume ") + Math.abs(n);
            case "wait": return n == 1 ? "Esperar 1 segundo" : "Esperar " + n + " segundos";
            case "sleep": return "Desligar daqui a " + (n == 60 ? "1 hora" : n == 90 ? "1 hora e meia" : n == 120 ? "2 horas" : n + " minutos");
            default: return n == AtvClient.K_HOME ? "Ecrã inicial" : n == AtvClient.K_MUTE ? "Sem som" : n == AtvClient.K_TV_INPUT ? "Fontes HDMI"
                    : n == AtvClient.K_PLAY_PAUSE ? "Reproduzir ou pausar" : n == 223 ? "Desligar a TV" : "Tecla " + n;
        }
    }

    private void newRoutine() {
        if (host().isEmpty()) { toast("Primeiro junta uma TV"); return; }
        dialog().setTitle("Criar uma rotina").setItems(new String[]{"Boa noite: baixa o volume e desliga daqui a 30 minutos", "Ver uma app: abre-a e acerta o volume", "Do zero"}, (d, w) -> {
            Routine r = new Routine(w == 0 ? "Boa noite" : "");
            if (w == 0) { r.steps.add("vol=-5"); r.steps.add("sleep=30"); }
            if (w == 1) pickApp(pkg -> { r.name = Routine.clean(stepName("app=" + pkg).replace("Abrir", "Ver")); r.steps.add("app=" + pkg); r.steps.add("vol=+5"); editRoutine(r, -1); });
            else editRoutine(r, -1);
        }).setNegativeButton("Cancelar", null).show();
    }

    private void pickApp(java.util.function.Consumer<String> done) {
        JSONArray a = appList();
        List<String> names = new ArrayList<>(), pkgs = new ArrayList<>();
        for (int j = 0; j < a.length(); j++) {
            JSONObject o = a.optJSONObject(j);
            if (o == null || !Routine.valid("app=" + o.optString("pkg"))) continue;
            pkgs.add(o.optString("pkg"));
            names.add(o.optString("label", o.optString("pkg")));
        }
        if (pkgs.isEmpty()) { toast("Ainda não tenho a lista de apps da TV"); return; }
        dialog().setTitle("Que app?").setItems(names.toArray(new String[0]), (d, w) -> done.accept(pkgs.get(w))).setNegativeButton("Cancelar", null).show();
    }

    /** at: its place in the list, or -1 for a new one. Works on a copy, so that leaving changes nothing. */
    private void editRoutine(Routine from, int at) {
        Routine r = new Routine(from.name);
        r.steps.addAll(from.steps);
        LinearLayout box = vlay();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Nome, por exemplo Boa noite");
        name.setText(r.name);
        box.addView(name);
        LinearLayout list = vlay();
        box.addView(list, lp(-1, -2, 0, dp(8), 0, 0));
        Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            list.removeAllViews();
            for (int i = 0; i < r.steps.size(); i++) {
                int n = i;
                LinearLayout line = hlay();
                TextView t = text(15, TXT, null);
                t.setText((n + 1) + ". " + stepName(r.steps.get(n)));
                line.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
                TextView x = text(14, RED, "sans-serif-medium");
                x.setText("Tirar");
                x.setGravity(Gravity.CENTER);
                x.setMinHeight(dp(48));
                x.setPadding(dp(12), 0, dp(4), 0);
                x.setContentDescription("Tirar o passo " + (n + 1));
                x.setOnClickListener(v -> { r.steps.remove(n); draw[0].run(); });
                line.addView(x);
                list.addView(line);
            }
            if (r.steps.size() >= Routine.MAX_STEPS) return;
            TextView add = text(15, TXT, "sans-serif-medium");
            add.setText("+ Juntar um passo");
            add.setGravity(Gravity.CENTER_VERTICAL);
            add.setMinHeight(dp(48));
            add.setOnClickListener(v -> pickStep(s -> { r.steps.add(s); draw[0].run(); }));
            list.addView(add);
        };
        draw[0].run();
        ScrollView sc = new ScrollView(this);
        sc.addView(box);
        AlertDialog.Builder b = dialog().setTitle(at < 0 ? "Nova rotina" : "Mudar a rotina").setView(sc)
                .setNegativeButton("Cancelar", null).setPositiveButton("Guardar", null);
        if (at >= 0) b.setNeutralButton("Apagar", (d, w) -> { List<Routine> l = routines(); if (at < l.size()) l.remove(at); saveRoutines(l); });
        AlertDialog d = b.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> { // stays open while something is missing
            r.name = Routine.clean(name.getText().toString());
            if (r.name.isEmpty()) { toast("Falta o nome"); return; }
            if (r.steps.isEmpty()) { toast("Junta pelo menos um passo"); return; }
            List<Routine> l = routines();
            if (at >= 0 && at < l.size()) l.set(at, r); else l.add(r);
            saveRoutines(l);
            d.dismiss();
        });
    }

    private void pickStep(java.util.function.Consumer<String> done) {
        String[] fixed = {"vol=+5", "vol=+10", "vol=-5", "vol=-10", "key=" + AtvClient.K_MUTE, "key=" + AtvClient.K_HOME, "key=" + AtvClient.K_PLAY_PAUSE,
                "key=" + AtvClient.K_TV_INPUT, "wait=5", "wait=10", "key=223", "sleep=30", "sleep=60", "sleep=120"};
        String[] names = new String[fixed.length + 1];
        names[0] = "Abrir uma app";
        for (int i = 0; i < fixed.length; i++) names[i + 1] = stepName(fixed[i]);
        dialog().setTitle("Que passo?").setItems(names, (d, w) -> {
            if (w == 0) pickApp(p -> done.accept("app=" + p)); else done.accept(fixed[w - 1]);
        }).setNegativeButton("Cancelar", null).show();
    }

    private void runRoutine(Routine r) {
        if (running != null) { running = null; toast("Rotina parada"); return; }
        if (!tvReady()) { toast("A TV não está ligada"); return; }
        Remote tv = client;
        String h = host();
        boolean google = hasAtv || !hasAdb;
        running = r;
        toast("A fazer: " + r.name + ". Toca outra vez para parar");
        new Thread(() -> {
            boolean ok = true;
            try {
                for (String s : r.steps) {
                    if (running != r) return;
                    if (tv != client || !tv.connected()) { ok = false; break; }
                    switch (Routine.kind(s)) {
                        case "app": tv.open(Routine.arg(s)); break;
                        case "vol":
                            int n = Routine.number(s);
                            for (int i = 0; i < Math.abs(n) && running == r; i++) {
                                tv.key(n > 0 ? AtvClient.K_VOL_UP : AtvClient.K_VOL_DOWN);
                                Thread.sleep(140);
                            }
                            break;
                        case "sleep": Sleep.set(this, h, google, Routine.number(s)); break;
                        case "key": tv.key(Routine.number(s)); break;
                        default: break;
                    }
                    for (long t = Routine.pause(s); t > 0 && running == r; t -= 100) Thread.sleep(Math.min(100, t));
                }
            } catch (InterruptedException ignored) {
            } finally {
                boolean done = running == r, fine = ok;
                if (done) running = null;
                ui.post(() -> { if (done && !isDestroyed()) toast(fine ? r.name + ": feito" : "A TV desligou-se a meio da rotina"); });
            }
        }).start();
    }

    // ------------------------------------------------------------ switching TVs and options

    private AlertDialog.Builder dialog() { return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert); }

    /** TVs already used, as [host, name]. */
    private List<String[]> tvs() {
        List<String[]> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs.getString("tvs", "[]"));
            for (int i = 0; i < a.length(); i++) l.add(new String[]{a.getJSONArray(i).getString(0), a.getJSONArray(i).getString(1)});
        } catch (Exception ignored) { }
        return l;
    }

    private void saveTvs(List<String[]> l) {
        JSONArray a = new JSONArray();
        for (String[] t : l) a.put(new JSONArray().put(t[0]).put(t[1]));
        prefs.edit().putString("tvs", a.toString()).apply();
    }

    private boolean knownTv(String host) {
        for (String[] t : tvs()) if (t[0].equals(host)) return true;
        return false;
    }

    /** Keeps the TV we just connected to, so it can be picked again with one tap. */
    private void rememberTv() {
        if (host().isEmpty() || knownTv(host())) return;
        List<String[]> l = tvs();
        l.add(new String[]{host(), prefs.getString("name", "TV")});
        saveTvs(l);
    }

    private void switchTv(String host, String name) {
        stopDiscovery();
        adding = false;
        prefs.edit().putString("host", host).putString("name", name).apply();
        appsJson = null;
        loadCaps();
        setContentView(build());
        showCachedApps();
        connect(host);
    }

    private void tvMenu() {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        for (String[] t : tvs()) {
            boolean on = t[0].equals(host());
            names.add(on ? t[1] + "  (esta)" : "Mudar para " + t[1]);
            acts.add(on ? () -> connect(t[0]) : () -> switchTv(t[0], t[1]));
        }
        names.add("Juntar outra TV ou box"); acts.add(this::addTv);
        if (!host().isEmpty()) { names.add("Mudar o nome desta TV"); acts.add(this::renameTv); }
        boolean arrows = prefs.getBoolean("arrows", true), keys = prefs.getBoolean("volkeys", true);
        names.add(arrows ? "Usar deslizar em vez de setas" : "Usar setas em vez de deslizar");
        acts.add(() -> { prefs.edit().putBoolean("arrows", !arrows).apply(); rebuild(); });
        names.add(keys ? "Volume do telemóvel mexe na TV: sim" : "Volume do telemóvel mexe na TV: não");
        acts.add(() -> { prefs.edit().putBoolean("volkeys", !keys).apply(); toast(keys ? "Passam a mexer no telemóvel" : "Passam a mexer na TV"); });
        if (!host().isEmpty()) {
            names.add(hasAtv || !hasAdb ? "Emparelhar de novo" : "Pedir autorização de novo");
            acts.add(() -> { if (hasAtv || !hasAdb) pair(); else connect(host()); });
            names.add("Esquecer esta TV"); acts.add(this::forgetTv);
        }
        names.add("Procurar atualização da app"); acts.add(() -> updater.check(true));
        names.add("Ajuda e sugestões"); acts.add(() -> Help.open(this));
        dialog().setTitle("TV e opções").setItems(names.toArray(new String[0]), (d, w) -> acts.get(w).run()).show();
    }

    private void renameTv() {
        EditText t = new EditText(this);
        t.setSingleLine(true);
        t.setText(prefs.getString("name", "TV"));
        dialog().setTitle("Nome desta TV").setView(t).setNegativeButton("Cancelar", null)
                .setPositiveButton("Guardar", (d, w) -> {
                    String n = t.getText().toString().trim();
                    if (n.isEmpty()) return;
                    List<String[]> l = tvs();
                    for (String[] x : l) if (x[0].equals(host())) x[1] = n;
                    saveTvs(l);
                    prefs.edit().putString("name", n).apply();
                    tvName.setText(n);
                }).show();
    }

    private void forgetTv() {
        dialog().setTitle("Esquecer " + prefs.getString("name", "TV") + "?").setMessage("Sai da lista de TVs, com os atalhos dela. Podes voltar a juntá-la.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Esquecer", (d, w) -> {
                    String h = host();
                    List<String[]> l = tvs();
                    l.removeIf(x -> x[0].equals(h));
                    saveTvs(l);
                    prefs.edit().remove("fav:" + h).remove("rot:" + h).remove("caps:" + h).apply();
                    if (!l.isEmpty()) { switchTv(l.get(0)[0], l.get(0)[1]); return; }
                    disconnect();
                    prefs.edit().remove("host").remove("name").apply();
                    tvName.setText("Sem TV");
                    showStatus("Toca aqui para juntar uma", false);
                }).show();
    }

    private void disconnect() {
        if (client != null) client.stop();
        if (adb != null) adb.stop();
        client = null; adb = null;
        stopLive();
    }

    /** Turns the page around with the same TV still connected. */
    private void rebuild() {
        setContentView(build());
        if (appsJson != null) try { fillApps(appsJson); } catch (Exception ignored) { }
        refreshTv();
    }

    // ------------------------------------------------------------ turning the TV off later

    private void sleepMenu() {
        if (host().isEmpty()) { toast("Primeiro junta uma TV"); return; }
        long at = Sleep.at(this);
        int[] mins = {15, 30, 45, 60, 90, 120};
        List<String> names = new ArrayList<>();
        for (int m : mins) names.add(m < 60 ? m + " minutos" : m == 60 ? "1 hora" : m == 90 ? "1 hora e meia" : "2 horas");
        if (at > 0) names.add("Afinal não desligar");
        dialog().setTitle(at > 0 ? "A TV desliga-se às " + new SimpleDateFormat("H:mm", PT).format(new Date(at)) : "Desligar a TV daqui a…")
                .setItems(names.toArray(new String[0]), (d, w) -> {
                    if (w == mins.length) { Sleep.cancel(this); toast("A TV fica ligada"); return; }
                    long when = Sleep.set(this, host(), hasAtv || !hasAdb, mins[w]);
                    toast("A TV desliga-se por volta das " + new SimpleDateFormat("H:mm", PT).format(new Date(when)));
                }).show();
    }

    /** The phone's own volume buttons move the volume of the TV. */
    @Override
    public boolean onKeyDown(int code, android.view.KeyEvent e) {
        if (volumeKey(code)) { client.key(code == android.view.KeyEvent.KEYCODE_VOLUME_UP ? AtvClient.K_VOL_UP : AtvClient.K_VOL_DOWN); return true; }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, android.view.KeyEvent e) { return volumeKey(code) || super.onKeyUp(code, e); }

    private boolean volumeKey(int code) {
        return (code == android.view.KeyEvent.KEYCODE_VOLUME_UP || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)
                && tvReady() && prefs.getBoolean("volkeys", true);
    }

    // ------------------------------------------------------------ small widgets

    private LinearLayout vlay() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }

    private LinearLayout hlay() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams lp(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    /** Buttons side by side, all the same width. */
    private LinearLayout row(int height, View... v) {
        LinearLayout r = hlay();
        for (int i = 0; i < v.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, height, 1f);
            p.leftMargin = i == 0 ? 0 : dp(10);
            r.addView(v[i], p);
        }
        return r;
    }

    private TextView text(float sp, int color, String family) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (family != null) t.setTypeface(Typeface.create(family, Typeface.NORMAL));
        return t;
    }

    private TextView section(String s) {
        TextView t = text(15, TXT, "sans-serif-medium");
        t.setText(s);
        t.setPadding(0, dp(18), 0, dp(10));
        return t;
    }

    private GradientDrawable card(int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(radius);
        return g;
    }

    private void clip(View v, int radius) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), radius); }
        });
        v.setClipToOutline(true);
    }

    /** One key of the remote; light with a dark icon while pressed. */
    private View button(int icon, int color, int radius, String name, Runnable act, Runnable held) {
        FrameLayout v = new FrameLayout(this);
        Icon ic = new Icon(icon, color);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(ic);
        v.addView(iv, new FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER));
        GradientDrawable g = card(radius);
        v.setBackground(g);
        v.setContentDescription(name);
        press(v, () -> { g.setColor(TXT); ic.setColor(BG); }, () -> { g.setColor(CARD); ic.setColor(color); }, act, held, 0);
        return v;
    }

    /** Puts the name under the icon, so nobody has to try a key to know what it does. */
    private View named(View key, String label) {
        FrameLayout f = (FrameLayout) key;
        View iv = f.getChildAt(0);
        f.removeView(iv);
        LinearLayout c = vlay();
        c.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(22), dp(22));
        ip.gravity = Gravity.CENTER_HORIZONTAL;
        c.addView(iv, ip);
        TextView t = text(12, MUT, null);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f); // fixed size: the key does not grow with the phone's font
        t.setText(label);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); // the key already says its name
        c.addView(t, lp(-1, -2, 0, dp(2), 0, 0));
        f.addView(c, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        return f;
    }

    /** Tall key with two ends (volume, channel). Holding an end keeps going. */
    private View rocker(String name, int upIcon, int upKey, int downIcon, int downKey) {
        LinearLayout r = vlay();
        r.setBackground(card(dp(18)));
        clip(r, dp(18));
        r.addView(end(upIcon, name + " mais", upKey), new LinearLayout.LayoutParams(-1, 0, 1f));
        TextView t = text(12, MUT, null);
        t.setText(name);
        t.setGravity(Gravity.CENTER);
        r.addView(t, new LinearLayout.LayoutParams(-1, -2));
        r.addView(end(downIcon, name + " menos", downKey), new LinearLayout.LayoutParams(-1, 0, 1f));
        return r;
    }

    private View end(int icon, String name, int code) {
        FrameLayout v = new FrameLayout(this);
        Icon ic = new Icon(icon, TXT);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(ic);
        v.addView(iv, new FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER));
        GradientDrawable g = card(0);
        v.setBackground(g);
        v.setContentDescription(name);
        press(v, () -> { g.setColor(TXT); ic.setColor(BG); }, () -> { g.setColor(CARD); ic.setColor(TXT); }, () -> key(code), null, 130);
        return v;
    }

    private TextView chip(String label) {
        TextView c = text(14, TXT, "sans-serif-medium");
        c.setText(label);
        c.setGravity(Gravity.CENTER);
        c.setPadding(dp(16), 0, dp(16), 0);
        c.setBackground(card(dp(14)));
        return c;
    }

    private void markBg(String mode) {
        if (bgChips == null) return;
        for (int i = 0; i < bgChips.getChildCount(); i++) {
            TextView c = (TextView) bgChips.getChildAt(i);
            boolean on = mode.equals(c.getTag());
            GradientDrawable g = card(dp(14));
            if (on) g.setColor(TXT);
            c.setBackground(g);
            c.setTextColor(on ? BG : TXT);
        }
    }

    /** A line with an icon, a name and, if it helps, what it does. */
    private View item(int icon, String label, String sub, Runnable act) { return item(icon, label, sub, act, null); }

    private View item(int icon, String label, String sub, Runnable act, Runnable held) {
        LinearLayout t = hlay();
        t.setPadding(dp(16), 0, dp(16), 0);
        GradientDrawable bg = card(dp(16));
        t.setBackground(bg);
        ImageView iv = new ImageView(this);
        Icon ic = new Icon(icon, TXT);
        iv.setImageDrawable(ic);
        t.addView(iv, new LinearLayout.LayoutParams(dp(23), dp(23)));
        LinearLayout names = vlay();
        TextView l = text(15, TXT, "sans-serif-medium");
        l.setText(label);
        l.setSingleLine(true);
        names.addView(l);
        if (sub != null) {
            TextView s = text(13, MUT, null);
            s.setText(sub);
            s.setSingleLine(true);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            names.addView(s);
        }
        t.addView(names, lp(-2, -2, dp(16), 0, 0, 0));
        press(t, () -> { bg.setColor(TXT); l.setTextColor(BG); ic.setColor(BG); },
                () -> { bg.setColor(CARD); l.setTextColor(TXT); ic.setColor(TXT); }, act, held, 0);
        return t;
    }

    /**
     * Touch for every key. held: what holding does (instead of the tap). repeatMs: with more than 0, the key acts on
     * touch and keeps going while held.
     */
    private void press(View v, Runnable down, Runnable up, Runnable act, Runnable held, int repeatMs) {
        boolean[] done = {false};
        Runnable again = new Runnable() {
            @Override public void run() {
                if (!tvReady()) return;
                act.run();
                v.postDelayed(this, repeatMs);
            }
        };
        Runnable hold = () -> {
            done[0] = true;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            held.run();
        };
        // screen readers use the click, fingers use the touch below
        v.setOnClickListener(x -> act.run());
        if (held != null) v.setOnLongClickListener(x -> { held.run(); return true; });
        v.setOnTouchListener((x, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    done[0] = false;
                    if (down != null) down.run();
                    x.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70).start();
                    x.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    if (repeatMs > 0) {
                        x.getParent().requestDisallowInterceptTouchEvent(true);
                        act.run();
                        x.postDelayed(again, 420);
                    } else if (held != null) x.postDelayed(hold, 520);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    x.removeCallbacks(again);
                    x.removeCallbacks(hold);
                    if (up != null) up.run();
                    x.animate().scaleX(1f).scaleY(1f).setDuration(130).start();
                    boolean inside = e.getX() >= 0 && e.getY() >= 0 && e.getX() <= x.getWidth() && e.getY() <= x.getHeight();
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && repeatMs == 0 && !done[0] && inside) act.run();
                    return true;
            }
            return true;
        });
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    /** Swipe area: each step of the finger sends one arrow; a tap sends OK; holding sends a long OK. */
    final class Pad extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Icon[] chev = {new Icon(Icon.UP, MUT), new Icon(Icon.DOWN, MUT), new Icon(Icon.LEFT, MUT), new Icon(Icon.RIGHT, MUT)};
        private float sx, sy, lx, ly, glow;
        private long downAt;
        private boolean moved, longSent;
        boolean ghost;
        /** Arrow buttons (tap the side to move, the middle for OK) instead of swiping. */
        boolean arrows;
        private int held = -1;
        private final Runnable repeat = new Runnable() {
            @Override public void run() { if (held < 0) return; send(held); postDelayed(this, 120); }
        };
        private final Runnable longPress = () -> {
            if (moved) return;
            longSent = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (client != null) client.key(AtvClient.K_CENTER, 1);
        };

        Pad(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(1.5f));
        }

        @Override protected void onDraw(Canvas c) {
            if (ghost) return;
            float cx = getWidth() / 2f, cy = getHeight() / 2f, r = dp(36);
            if (arrows) { drawArrows(c, cx, cy); return; }
            box.set(0, 0, getWidth(), getHeight());
            fill.setColor(CARD);
            c.drawRoundRect(box, dp(26), dp(26), fill);
            line.setColor(glow > 0 ? TXT : DIAL_ON);
            c.drawCircle(cx, cy, r, line);
            int s = dp(20);
            chev[0].setBounds((int) cx - s / 2, dp(12), (int) cx + s / 2, dp(12) + s);
            chev[1].setBounds((int) cx - s / 2, getHeight() - dp(12) - s, (int) cx + s / 2, getHeight() - dp(12));
            chev[2].setBounds(dp(12), (int) cy - s / 2, dp(12) + s, (int) cy + s / 2);
            chev[3].setBounds(getWidth() - dp(12) - s, (int) cy - s / 2, getWidth() - dp(12), (int) cy + s / 2);
            for (Icon i : chev) i.draw(c);
        }

        private final Icon[] big = {new Icon(Icon.UP, TXT), new Icon(Icon.DOWN, TXT), new Icon(Icon.LEFT, TXT), new Icon(Icon.RIGHT, TXT)};
        private final int[] codes = {AtvClient.K_UP, AtvClient.K_DOWN, AtvClient.K_LEFT, AtvClient.K_RIGHT};
        private final Paint ok = new Paint(Paint.ANTI_ALIAS_FLAG);

        private float ring() { return Math.min(getWidth(), getHeight()) / 2f; }
        private float okR() { return ring() * 0.41f; }

        /** A solid ring with a light OK in the middle; the side being pressed lights up. */
        private void drawArrows(Canvas c, float cx, float cy) {
            float R = ring(), r = okR();
            fill.setColor(CARD);
            c.drawCircle(cx, cy, R, fill);
            box.set(cx - R, cy - R, cx + R, cy + R);
            float[] from = {225, 45, 135, 315};
            for (int i = 0; i < 4; i++) if (held == codes[i]) { fill.setColor(DIAL_ON); c.drawArc(box, from[i], 90, true, fill); }
            fill.setColor(BG);
            c.drawCircle(cx, cy, r + dp(5), fill);
            fill.setColor(held == AtvClient.K_CENTER ? MUT : TXT);
            c.drawCircle(cx, cy, r, fill);
            ok.setColor(BG); ok.setTextSize(dp(20)); ok.setTextAlign(Paint.Align.CENTER);
            ok.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            c.drawText("OK", cx, cy - (ok.descent() + ok.ascent()) / 2, ok);
            int s = dp(28);
            float d = (R + r) / 2f + dp(3);
            float[][] at = {{cx, cy - d}, {cx, cy + d}, {cx - d, cy}, {cx + d, cy}};
            for (int i = 0; i < 4; i++) {
                big[i].setBounds((int) at[i][0] - s / 2, (int) at[i][1] - s / 2, (int) at[i][0] + s / 2, (int) at[i][1] + s / 2);
                big[i].draw(c);
            }
        }

        /** Which button a finger is on in arrow mode. */
        private int zone(float x, float y) {
            float dx = x - getWidth() / 2f, dy = y - getHeight() / 2f;
            if (Math.hypot(dx, dy) <= okR()) return AtvClient.K_CENTER;
            if (Math.abs(dx) > Math.abs(dy)) return dx > 0 ? AtvClient.K_RIGHT : AtvClient.K_LEFT;
            return dy > 0 ? AtvClient.K_DOWN : AtvClient.K_UP;
        }

        private boolean arrowTouch(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    held = zone(e.getX(), e.getY());
                    longSent = false; moved = false;
                    if (held == AtvClient.K_CENTER) postDelayed(longPress, 650);
                    else { send(held); postDelayed(repeat, 450); }
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(repeat); removeCallbacks(longPress);
                    getParent().requestDisallowInterceptTouchEvent(false);
                    if (held == AtvClient.K_CENTER && e.getActionMasked() == MotionEvent.ACTION_UP) {
                        if (longSent) { if (client != null) client.key(AtvClient.K_CENTER, 2); }
                        else send(AtvClient.K_CENTER);
                    }
                    held = -1;
                    invalidate();
                    return true;
            }
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (arrows && !ghost) return arrowTouch(e);
            float step = dp(44);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    sx = lx = e.getX(); sy = ly = e.getY(); downAt = SystemClock.uptimeMillis(); moved = false; longSent = false;
                    postDelayed(longPress, 650);
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getX() - lx, dy = e.getY() - ly;
                    if (Math.abs(dx) >= step || Math.abs(dy) >= step) {
                        if (Math.abs(dx) > Math.abs(dy)) send(dx > 0 ? AtvClient.K_RIGHT : AtvClient.K_LEFT);
                        else send(dy > 0 ? AtvClient.K_DOWN : AtvClient.K_UP);
                        lx = e.getX(); ly = e.getY(); moved = true;
                        removeCallbacks(longPress);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPress);
                    getParent().requestDisallowInterceptTouchEvent(false);
                    if (longSent) { if (client != null) client.key(AtvClient.K_CENTER, 2); return true; }
                    if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) return true;
                    float tx = e.getX() - sx, ty = e.getY() - sy;
                    if (!moved) {
                        if (Math.hypot(tx, ty) > dp(18)) {
                            if (Math.abs(tx) > Math.abs(ty)) send(tx > 0 ? AtvClient.K_RIGHT : AtvClient.K_LEFT);
                            else send(ty > 0 ? AtvClient.K_DOWN : AtvClient.K_UP);
                        } else {
                            send(AtvClient.K_CENTER);
                            glow = 1; invalidate();
                            postDelayed(() -> { glow = 0; invalidate(); }, 150);
                        }
                    }
                    return true;
            }
            return super.onTouchEvent(e);
        }

        private void send(int code) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            key(code);
        }
    }

    // ------------------------------------------------------------ talking to the TV

    static final int K_ALL_APPS = 284;

    private void key(int code) {
        if (client == null || !client.connected()) { toast("A TV não está ligada"); return; }
        client.key(code);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void typeText() {
        if (client == null || !client.connected()) { toast("A TV não está ligada"); return; }
        EditText t = new EditText(this);
        t.setSingleLine(true);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Escrever na TV")
                .setMessage("Abre primeiro uma caixa de pesquisa ou de texto na TV.")
                .setView(t)
                .setPositiveButton("Enviar", (d, w) -> sendText(t.getText().toString()))
                .setNeutralButton("Falar", (d, w) -> speak())
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private static final int SPEAK = 42;
    private boolean listening;
    /** What was heard, waiting for the TV to be ready. */
    private String pendingText;

    /** The phone listens and the words go to the text box open on the TV. */
    private void speak() {
        Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "pt-PT")
                .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Diz o que queres escrever na TV");
        listening = true;
        try { startActivityForResult(i, SPEAK); }
        catch (Exception e) { listening = false; toast("Este telemóvel não tem reconhecimento de voz"); }
    }

    private void sendText(String text) {
        if (!hasAdb) { if (client != null) client.type(text); return; }
        if (adb == null || !adb.connected()) { toast("Falta aceitar a depuração na TV"); return; }
        // Android's "input text" only knows plain letters: "ação" goes as "acao"
        adb.type(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", ""));
    }

    /** HTTP to the TV home screen (port 8765). Callback gets null on failure. */
    private void http(String path, java.util.function.Consumer<byte[]> done) {
        String h = host();
        if (h.isEmpty() || !hasLauncher) { if (done != null) ui.post(() -> done.accept(null)); return; }
        new Thread(() -> {
            byte[] out = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("http://" + h + ":8765" + path).openConnection();
                c.setConnectTimeout(3000);
                c.setReadTimeout(15000);
                if (c.getResponseCode() == 200) try (InputStream in = c.getInputStream()) { out = readAll(in); }
            } catch (Exception ignored) { }
            byte[] r = out;
            if (done != null) ui.post(() -> done.accept(r));
        }).start();
    }

    private static String str(byte[] b) { return b == null ? null : new String(b, StandardCharsets.UTF_8); }

    /** Actions run by the TV home screen. It brings itself to the front first (Home) so it may open things. */
    private void tvDo(String action) { tvDo(action, ""); }

    private void tvDo(String action, String extra) {
        if (client != null && client.connected()) client.key(AtvClient.K_HOME);
        ui.postDelayed(() -> http("/do?a=" + action + extra, b -> {
            if (b == null) toast("A TV ainda não tem esta função (atualiza o ecrã inicial)");
        }), 700);
    }

    private void setBg(String mode) {
        http("/bg?mode=" + mode, b -> {
            if (b == null) { toast("A TV ainda não tem esta função (atualiza o ecrã inicial)"); return; }
            prefs.edit().putString("bg", mode).apply();
            markBg(mode);
        });
    }

    private void pickInput(boolean split) {
        http("/inputs", b -> {
            try {
                JSONArray a = new JSONArray(str(b));
                String[] names = new String[a.length()];
                for (int i = 0; i < a.length(); i++) names[i] = a.getJSONObject(i).getString("label");
                new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(split ? "Ecrã dividido com…" : "Mudar para…")
                        .setItems(names, (d, w) -> {
                            try {
                                String id = URLEncoder.encode(a.getJSONObject(w).getString("id"), "UTF-8");
                                tvDo(split ? "split" : "input", "&id=" + id);
                            } catch (Exception ignored) { }
                        })
                        .show();
            } catch (Exception e) {
                // older home screen: fall back to the TV's own source picker
                key(AtvClient.K_MENU);
            }
        });
    }

    private void refreshTv() {
        if (!hasLauncher) { refreshTvAdb(); return; }
        http("/now", b -> {
            try {
                JSONObject o = new JSONObject(str(b));
                String t = o.optString("title", "");
                nowCard.setVisibility(t.isEmpty() ? View.GONE : View.VISIBLE);
                nowTitle.setText(t);
                nowSub.setText(o.optString("sub", ""));
                byte[] img = Base64.decode(o.optString("img", ""), Base64.DEFAULT);
                Bitmap bm = BitmapFactory.decodeByteArray(img, 0, img.length);
                nowArt.setImageBitmap(bm);
                String pkg = o.optString("pkg", "");
                nowCard.setOnClickListener(pkg.isEmpty() ? null : v -> { if (client != null) client.open(pkg); });
                String bg = o.optString("bg", "");
                if (!bg.isEmpty()) { prefs.edit().putString("bg", bg).apply(); markBg(bg); }
            } catch (Exception e) {
                if (nowCard != null) nowCard.setVisibility(View.GONE);
            }
        });
    }

    /** "A dar na TV" read from the box's media sessions over ADB. */
    private void refreshTvAdb() {
        AdbClient a = adb;
        if (a == null || !a.connected() || nowCard == null) { if (nowCard != null) nowCard.setVisibility(View.GONE); return; }
        new Thread(() -> {
            String[] n = null;
            try { n = a.nowPlaying(); } catch (Exception ignored) { }
            String[] r = n;
            ui.post(() -> {
                if (nowCard == null) return;
                nowCard.setVisibility(r == null ? View.GONE : View.VISIBLE);
                if (r == null) return;
                nowTitle.setText(r[0]);
                nowSub.setText(r[1].isEmpty() ? appName(r[2]) : r[1]);
                ImageView art = nowArt;
                if (!r[2].equals(art.getTag())) { art.setTag(r[2]); art.setImageBitmap(letterTile(appName(r[2]))); }
                Logos.get(MainActivity.this, r[2], art::setImageBitmap);
                nowCard.setOnClickListener(v -> { if (client != null) client.open(r[2]); });
            });
        }).start();
    }

    private final Runnable nowLoop = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            refreshTv();
            ui.postDelayed(this, 10_000);
        }
    };

    /** Picture of the TV screen, refreshed a few times per second while shown. */
    private boolean mirrorBusy;
    private final Runnable mirrorLoop = new Runnable() {
        @Override public void run() {
            ui.removeCallbacks(this);
            if (!visible || !mirrorOn || mirror == null || mirrorBusy) return;
            AdbClient a = adb;
            if (a != null && a.connected() && !liveFailed) { startLive(LiveScreen.adb(a), true); return; }
            if (live != null && live.running()) return;
            if (!hasLauncher && !hasAdb) { startLive(LiveScreen.tv(host()), false); return; } // Comando TV on the TV shares its screen
            mirrorBusy = true;
            if (!hasLauncher) { mirrorAdb(); return; }
            http("/shot.jpg", b -> {
                mirrorBusy = false;
                Bitmap bm = b == null ? null : BitmapFactory.decodeByteArray(b, 0, b.length);
                if (bm != null) { mirror.setImageBitmap(bm); mirrorMsg.setVisibility(View.GONE); }
                else { mirrorMsg.setVisibility(View.VISIBLE); mirrorMsg.setText("O ecrã da TV ainda não está disponível.\nAtualiza o ecrã inicial da TV."); }
                ui.postDelayed(mirrorLoop, bm != null ? 200 : 3000);
            });
        }
    };

    /** Starts the live video of the TV screen (about 30 pictures per second). */
    private void startLive(LiveScreen.Opener source, boolean viaAdb) {
        if (live != null && live.running()) return;
        android.graphics.SurfaceTexture st = video.getSurfaceTexture();
        video.setVisibility(View.VISIBLE);
        if (st == null) { // the video surface is created once it is on screen
            video.setSurfaceTextureListener(new android.view.TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture t, int w, int h) { ui.post(mirrorLoop); }
                @Override public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture t, int w, int h) { }
                @Override public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture t) { stopLive(); return true; }
                @Override public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture t) { }
            });
            return;
        }
        st.setDefaultBufferSize(LiveScreen.W, LiveScreen.H);
        mirrorMsg.setVisibility(View.VISIBLE);
        mirrorMsg.setText("A ligar ao ecrã da TV…");
        live = new LiveScreen(source, new android.view.Surface(st), new LiveScreen.Events() {
            @Override public void onFirstFrame() { ui.post(() -> {
                if (!viaAdb) loadApps(); // Comando TV on the TV can now list every app
                if (mirror == null) return;
                mirror.setVisibility(View.GONE); mirrorMsg.setVisibility(View.GONE);
            }); }
            @Override public void onFailed() { ui.post(() -> {
                if (!viaAdb) { // Comando TV is not sharing yet: open it on the TV and keep trying
                    if (mirrorMsg == null) return;
                    mirrorMsg.setVisibility(View.VISIBLE);
                    mirrorMsg.setText("Para veres o ecrã aqui, instala o Comando TV também na TV.\nDepois abre-o na TV e escolhe «Começar agora».");
                    if (!askedTvShare && client != null && client.connected()) { askedTvShare = true; client.open("com.antunes.remote"); }
                    ui.postDelayed(mirrorLoop, 4000);
                    return;
                }
                // this box cannot record its screen: go back to pictures
                liveFailed = true;
                if (video != null) video.setVisibility(View.GONE);
                if (mirror != null) mirror.setVisibility(View.VISIBLE);
                ui.post(mirrorLoop);
            }); }
        });
        live.start();
    }

    private void stopLive() {
        if (live != null) live.stop();
        live = null;
    }

    /** Screenshot through ADB: slower than our home screen, about one picture per second. */
    private void mirrorAdb() {
        AdbClient a = adb;
        new Thread(() -> {
            Bitmap bm = null;
            if (a != null && a.connected()) try {
                byte[] png = a.screenshot();
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 2;
                bm = BitmapFactory.decodeByteArray(png, 0, png.length, o);
            } catch (Exception ignored) { }
            Bitmap r = bm;
            ui.post(() -> {
                mirrorBusy = false;
                if (mirror == null) return;
                if (r != null) { mirror.setImageBitmap(r); mirrorMsg.setVisibility(View.GONE); }
                else { mirrorMsg.setVisibility(View.VISIBLE); mirrorMsg.setText("A ligar à box…\nNa TV, aceita «Permitir depuração» se aparecer."); }
                ui.postDelayed(mirrorLoop, r != null ? 300 : 3000);
            });
        }).start();
    }

    // ------------------------------------------------------------ "Enviar para a TV"

    private static final int PICK = 41;
    /** Something shared from another app while the TV was still connecting. */
    private List<Uri> pendingUris;
    private String pendingLink;

    private boolean tvReady() { return client != null && client.connected(); }

    /** 0 photos and videos, 1 music, 2 any file, 3 a link. */
    private void pickToSend(int w) {
        if (!tvReady()) { toast("A TV não está ligada"); return; }
        if (w == 3) { askLink(); return; }
        Intent i;
        if (w == 0 && android.os.Build.VERSION.SDK_INT >= 33) {
            i = new Intent("android.provider.action.PICK_IMAGES").putExtra("android.provider.extra.PICK_IMAGES_MAX", 50);
        } else {
            i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(w == 1 ? "audio/*" : "*/*");
            if (w == 0) i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try { startActivityForResult(i, PICK); }
        catch (Exception e) { toast("Não há onde escolher ficheiros neste telemóvel"); }
    }

    private void askLink() {
        EditText t = new EditText(this);
        t.setSingleLine(true);
        t.setHint("https://…");
        t.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Abrir um link na TV")
                .setMessage("Os links do YouTube abrem na app do YouTube da TV.")
                .setView(t)
                .setPositiveButton("Abrir", (d, w) -> openLink(t.getText().toString()))
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void openLink(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("https?://\\S+").matcher(text == null ? "" : text);
        if (!m.find()) { toast("Isto não tem um link"); return; }
        client.open(m.group());
        toast("A abrir na TV…");
    }

    @Override
    protected void onActivityResult(int req, int code, Intent data) {
        super.onActivityResult(req, code, data);
        if (req == SPEAK) {
            ArrayList<String> said = data == null ? null : data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (code != RESULT_OK || said == null || said.isEmpty()) return;
            pendingText = said.get(0);
            shareTries = 0;
            ui.removeCallbacks(sharePending);
            ui.postDelayed(sharePending, 400);
            return;
        }
        if (req != PICK || code != RESULT_OK || data == null) return;
        List<Uri> l = new ArrayList<>();
        if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) l.add(data.getClipData().getItemAt(i).getUri());
        else if (data.getData() != null) l.add(data.getData());
        if (!l.isEmpty()) chooseHow(l);
    }

    /** From "Partilhar" in the gallery, the files app or YouTube. */
    @SuppressWarnings("deprecation")
    private void takeShare(Intent i) {
        if (i == null) return;
        String a = i.getAction();
        List<Uri> l = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(a)) {
            Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) l.add(u);
            else { pendingLink = i.getStringExtra(Intent.EXTRA_TEXT); }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(a)) {
            ArrayList<Uri> us = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (us != null) l.addAll(us);
        } else return;
        i.setAction(Intent.ACTION_MAIN); // do not send it again when the screen turns
        if (!l.isEmpty()) pendingUris = l;
        ui.removeCallbacks(sharePending);
        shareTries = 0;
        ui.postDelayed(sharePending, 400);
    }

    private int shareTries;
    private final Runnable sharePending = new Runnable() {
        @Override public void run() {
            if (pendingUris == null && pendingLink == null && pendingText == null) return;
            if (!tvReady()) {
                if (++shareTries == 1 && pendingText == null) toast("A ligar à TV para enviar…");
                if (shareTries < 40) ui.postDelayed(this, 500);
                else { toast("A TV não está ligada"); pendingUris = null; pendingLink = null; pendingText = null; }
                return;
            }
            if (pendingText != null) { String t = pendingText; pendingText = null; editSpoken(t); }
            if (pendingLink != null) { String t = pendingLink; pendingLink = null; openLink(t); }
            if (pendingUris != null) { List<Uri> l = pendingUris; pendingUris = null; chooseHow(l); }
        }
    };

    /** What was heard, to fix before it goes to the TV. */
    private void editSpoken(String heard) {
        if (isFinishing()) return;
        EditText t = new EditText(this);
        t.setSingleLine(true);
        t.setText(heard);
        dialog().setTitle("Escrever na TV").setView(t).setNegativeButton("Cancelar", null)
                .setPositiveButton("Enviar", (d, w) -> sendText(t.getText().toString())).show();
    }

    /** Photos, videos and music can be shown right away; any other file is kept on the TV. */
    private void chooseHow(List<Uri> uris) {
        if (!Sender.share(uris)) { toast("Não deu para ler o que escolheste"); return; }
        boolean media = true;
        for (Sender.Item it : Sender.items()) media &= it.media();
        if (!media) { cast(true); return; }
        int n = uris.size();
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(n == 1 ? Sender.items().get(0).name : n + " ficheiros")
                .setItems(new String[]{"Ver na TV agora", "Guardar na TV"}, (d, w) -> cast(w == 1))
                .show();
    }

    private void cast(boolean save) {
        if (!tvReady()) { toast("A TV não está ligada"); return; }
        String link;
        try { link = "comandotv://" + (save ? "save" : "play") + "?s=" + URLEncoder.encode(Sender.base(host()), "UTF-8"); }
        catch (Exception e) { return; }
        AdbClient a = adb;
        AlertDialog dlg = progressDialog(save);
        if (a != null && a.connected()) {
            new Thread(() -> {
                int vc = 0;
                try { vc = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; } catch (Exception ignored) { }
                ui.post(() -> setProgressText(dlg, "A preparar a TV…"));
                boolean ok = a.ensureViewer(getApplicationInfo().sourceDir, vc);
                ui.post(() -> {
                    if (!ok) { dlg.dismiss(); installHelp(); return; }
                    a.open(link);
                });
            }).start();
        } else {
            client.open(link);
        }
        // if the TV never asks for the list, it does not have Comando TV yet
        ui.postDelayed(() -> { if (Sender.helloAt == 0 && dlg.isShowing()) { dlg.dismiss(); installHelp(); } }, a != null ? 45_000 : 8_000);
    }

    private TextView progText;
    private ProgressBar progBar;

    private AlertDialog progressDialog(boolean save) {
        LinearLayout col = vlay();
        col.setPadding(dp(24), dp(8), dp(24), dp(4));
        progBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progBar.setMax(1000);
        progBar.setIndeterminate(true);
        progText = text(13, MUT, null);
        progText.setText("A abrir na TV…");
        progText.setPadding(0, dp(10), 0, 0);
        col.addView(progBar, new LinearLayout.LayoutParams(-1, -2));
        col.addView(progText);
        int n = Sender.items().size();
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle((save ? "A guardar na TV · " : "A mostrar na TV · ") + (n == 1 ? Sender.items().get(0).name : n + " ficheiros"))
                .setView(col)
                .setPositiveButton(save ? "Esconder" : "OK", null)
                .create();
        d.show();
        Runnable loop = new Runnable() {
            @Override public void run() {
                if (!d.isShowing()) return;
                long[] p = Sender.progress();
                if (Sender.helloAt != 0) {
                    if (!save) { progBar.setIndeterminate(false); progBar.setProgress(1000); progText.setText("Já está na TV. Usa o comando: OK pausa, ◀ ▶ muda."); return; }
                    if (p[1] > 0) {
                        progBar.setIndeterminate(false);
                        progBar.setProgress((int) (p[0] * 1000 / p[1]));
                        progText.setText(p[0] >= p[1] ? "Guardado na TV em Transferências › ComandoTV" : TvViewer.mb(p[0]) + " de " + TvViewer.mb(p[1]));
                        if (p[0] >= p[1]) return;
                    }
                }
                ui.postDelayed(this, 300);
            }
        };
        ui.post(loop);
        return d;
    }

    private void setProgressText(AlertDialog d, String s) { if (d.isShowing() && progText != null) progText.setText(s); }

    /** First time on TVs without network ADB: the TV needs Comando TV too. */
    private void installHelp() {
        String url = Sender.apkUrl(host());
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Falta o Comando TV na TV")
                .setMessage("Para ver e guardar ficheiros, a TV também precisa do Comando TV (só uma vez).\n\n"
                        + "Na TV, abre a app Downloader e escreve:\n" + url
                        + "\n\nou descarrega-o em awdigital.pt/tv-remote. Depois volta a enviar.")
                .setPositiveButton("OK", null)
                .show();
    }

    // ------------------------------------------------------------ connection

    private static boolean portOpen(String host, int port, int ms) {
        try (java.net.Socket s = new java.net.Socket()) { s.connect(new java.net.InetSocketAddress(host, port), ms); return true; }
        catch (Exception e) { return false; }
    }

    private static boolean launcherAt(String host) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":8765/now").openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(3000);
            return c.getResponseCode() == 200;
        } catch (Exception e) { return false; }
    }

    /** Finds out what this TV or box can do, then talks to it the best way it allows. */
    private void connect(String host) {
        if (client != null) client.stop();
        if (adb != null) adb.stop();
        client = null; adb = null;
        status.setText("A ligar…");
        new Thread(() -> {
            boolean g = portOpen(host, 6466, 2000), l = launcherAt(host), a = portOpen(host, AdbClient.PORT, 1500);
            ui.post(() -> {
                if (!host.equals(host()) || !visible) return;
                boolean changed = g != hasAtv || l != hasLauncher || a != hasAdb;
                hasAtv = g; hasLauncher = l; hasAdb = a;
                if (g || l || a) prefs.edit().putString("caps:" + host, (l ? "L" : "") + (g ? "G" : "") + (a ? "A" : "")).apply();
                if (changed) { setContentView(build()); showCachedApps(); }
                start(host);
            });
        }).start();
    }

    private void start(String host) {
        if (hasAtv || !hasAdb) {
            // with ADB we type through it, so the TV keeps showing its own keyboard
            AtvClient c = new AtvClient(host, this, !hasAdb);
            client = c;
            new Thread(c::run).start();
        }
        liveFailed = false;
        if (hasAdb) { // ADB gives keys (if needed), apps, live picture and what is playing
            boolean primary = client == null;
            AdbClient a = new AdbClient(host, primary ? this : (state, ok) -> {
                if ("ALLOW".equals(state)) ui.post(this::allowDebugging);
                if (ok) ui.post(() -> { loadApps(); refreshTv(); ui.post(mirrorLoop); });
            });
            adb = a;
            if (primary) client = a;
            new Thread(a::run).start();
        }
        loadApps();
        ui.removeCallbacks(nowLoop);
        ui.post(nowLoop);
        ui.post(mirrorLoop);
    }

    private boolean allowShown;

    private void allowDebugging() {
        if (allowShown) return;
        allowShown = true;
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Aceita na TV")
                .setMessage("Na TV aparece «Permitir depuração?». Marca «Permitir sempre a partir deste computador» e carrega em OK. Só é preciso uma vez.")
                .setPositiveButton("OK", (d, w) -> allowShown = false)
                .show();
    }

    @Override
    public void onState(String state, boolean connected) {
        ui.post(() -> {
            if ("PAIR".equals(state)) { pair(); return; }
            if ("ALLOW".equals(state)) { allowDebugging(); status.setText("Aceita na TV…"); return; }
            if (connected && client == adb && adb != null) { loadApps(); refreshTv(); ui.post(mirrorLoop); }
            if (connected) rememberTv();
            showStatus(connected ? "Ligada" : state, connected);
        });
    }

    private void pair() {
        if (pairing) return;
        pairing = true;
        status.setText("A pedir código…");
        String host = host();
        AtvClient p = new AtvClient(host, this);
        new Thread(() -> {
            try {
                p.startPairing();
                ui.post(() -> askCode(p, host));
            } catch (Exception e) {
                pairing = false;
                ui.post(() -> status.setText("Sem emparelhar"));
            }
        }).start();
    }

    private void askCode(AtvClient p, String host) {
        EditText code = new EditText(this);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6), new InputFilter.AllCaps()});
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        code.setGravity(Gravity.CENTER);
        code.setLetterSpacing(0.3f);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Código na TV")
                .setMessage("Escreve o código de 6 caracteres que apareceu na TV.")
                .setView(code)
                .setCancelable(false)
                .setPositiveButton("Emparelhar", (d, w) -> new Thread(() -> {
                    try {
                        p.finishPairing(code.getText().toString());
                        pairing = false;
                        ui.post(() -> { toast("Emparelhado"); connect(host); });
                    } catch (Exception e) {
                        p.stop();
                        pairing = false;
                        ui.post(() -> { Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show(); connect(host); });
                    }
                }).start())
                .setNegativeButton("Cancelar", (d, w) -> { p.stop(); pairing = false; status.setText("Sem emparelhar"); })
                .show();
    }

    private void discover() {
        stopDiscovery();
        status.setText("A procurar a TV…");
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        lock = wm.createMulticastLock("comando");
        lock.setReferenceCounted(false);
        lock.acquire();
        nsd = (NsdManager) getSystemService(NSD_SERVICE);
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String t, int e) { }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onServiceLost(NsdServiceInfo s) { }
            @Override public void onServiceFound(NsdServiceInfo s) {
                nsd.resolveService(s, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo s, int e) { }
                    @Override public void onServiceResolved(NsdServiceInfo s) {
                        ui.post(() -> {
                            if (!host().isEmpty()) return;
                            String host = s.getHost().getHostAddress();
                            if (adding && knownTv(host)) return; // looking for another one
                            switchTv(host, s.getServiceName());
                        });
                    }
                });
            }
        };
        nsd.discoverServices("_androidtvremote2._tcp.", NsdManager.PROTOCOL_DNS_SD, discovery);
        // boxes without Google's service do not announce themselves: look for them on the network
        ui.postDelayed(() -> { if (host().isEmpty() && visible) scanNetwork(); }, 4000);
    }

    /** Tries every address on the Wi-Fi for Google's remote service (6466) and network ADB (5555). */
    private void scanNetwork() {
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        @SuppressWarnings("deprecation") int ip = wm.getConnectionInfo().getIpAddress();
        if (ip == 0) { status.setText("Liga o telemóvel ao Wi-Fi da TV"); return; }
        String base = (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "." + ((ip >> 16) & 0xFF) + ".";
        String me = base + ((ip >> 24) & 0xFF);
        status.setText("A procurar na rede…");
        new Thread(() -> {
            java.util.List<String[]> found = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
            java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newFixedThreadPool(48);
            for (int i = 1; i < 255; i++) {
                String h = base + i;
                if (h.equals(me)) continue;
                ex.execute(() -> {
                    boolean g = portOpen(h, 6466, 400), a = !g && portOpen(h, AdbClient.PORT, 400);
                    if ((g || a) && !(adding && knownTv(h))) found.add(new String[]{h, g ? "Android TV / Google TV" : "Box Android (ADB)"});
                });
            }
            ex.shutdown();
            try { ex.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            ui.post(() -> {
                if (!host().isEmpty() || !visible) return;
                if (found.isEmpty()) { status.setText("TV não encontrada · toca aqui"); return; }
                if (found.size() == 1) { useTv(found.get(0)[0], found.get(0)[1]); return; }
                String[] items = new String[found.size()];
                for (int i = 0; i < items.length; i++) items[i] = found.get(i)[1] + "  ·  " + found.get(i)[0];
                new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Qual é a TV?")
                        .setItems(items, (d, w) -> useTv(found.get(w)[0], found.get(w)[1]))
                        .show();
            });
        }).start();
    }

    private void useTv(String host, String name) {
        switchTv(host, name.startsWith("Box") ? "Box Android" : "TV");
    }

    private void stopDiscovery() {
        try { if (nsd != null && discovery != null) nsd.stopServiceDiscovery(discovery); } catch (RuntimeException ignored) { }
        discovery = null;
        if (lock != null && lock.isHeld()) lock.release();
    }

    /** Looking for a TV that is not in the list yet. */
    private boolean adding;

    private void addTv() {
        EditText ip = new EditText(this);
        ip.setInputType(InputType.TYPE_CLASS_TEXT);
        ip.setSingleLine(true);
        ip.setHint("192.168.1.50");
        dialog().setTitle("Juntar uma TV ou box")
                .setMessage("Deixa vazio para eu procurar na rede, ou escreve o endereço IP (na TV: Definições › Rede).\n\n"
                        + "Box Android que não aparece? Na box: Definições › Acerca › carrega 7 vezes em «Compilação»; "
                        + "depois em Opções de programador liga «Depuração USB» e «Depuração por rede» (ADB por Wi-Fi).")
                .setView(ip)
                .setPositiveButton("Procurar", (d, w) -> {
                    String h = ip.getText().toString().trim();
                    if (!h.isEmpty()) { switchTv(h, "TV"); return; }
                    disconnect();
                    adding = true;
                    prefs.edit().putString("host", "").putString("name", "TV").apply();
                    tvName.setText("TV");
                    discover();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // ------------------------------------------------------------ apps (list served by the TV home screen)

    private File cache() { return new File(getFilesDir(), "apps-" + host().replaceAll("[^\\w.]", "_") + ".json"); }

    private void showCachedApps() {
        if (!hasLauncher) { loadApps(); return; }
        try (InputStream in = new FileInputStream(cache())) { fillApps(new String(readAll(in), StandardCharsets.UTF_8)); }
        catch (Exception ignored) { }
    }

    private void loadApps() {
        if (!hasLauncher) { loadAppsNoLauncher(); return; }
        http("/apps", b -> {
            if (b == null) return;
            String json = str(b);
            try (FileOutputStream o = new FileOutputStream(cache())) { o.write(b); } catch (Exception ignored) { }
            try { fillApps(json); } catch (Exception ignored) { }
        });
    }

    /** Common apps on Android TV; opened by package (only works if the app is installed on the TV). */
    private static final String[][] KNOWN = {
        {"com.netflix.ninja", "Netflix"}, {"com.google.android.youtube.tv", "YouTube"},
        {"com.amazon.amazonvideo.livingroom", "Prime Video"}, {"com.disney.disneyplus", "Disney+"},
        {"com.wbd.stream", "HBO Max"}, {"com.spotify.tv.android", "Spotify"}, {"com.plexapp.android", "Plex"},
        {"org.xbmc.kodi", "Kodi"}, {"com.google.android.youtube.tvmusic", "YouTube Music"},
        {"com.apple.atve.androidtv.appletv", "Apple TV"}, {"com.antunes.player", "AWplayer"},
        {"com.android.vending", "Play Store"}, {"com.google.android.videos", "Google TV"},
    };

    static String appName(String pkg) {
        for (String[] k : KNOWN) if (k[0].equals(pkg)) return k[1];
        String[] parts = pkg.split("\\.");
        String last = parts[parts.length - 1];
        if (parts.length > 1 && (last.equals("tv") || last.equals("android") || last.equals("app") || last.equals("ninja") || last.equals("livingroom")))
            last = parts[parts.length - 2];
        return last.isEmpty() ? pkg : Character.toUpperCase(last.charAt(0)) + last.substring(1);
    }

    private void loadAppsNoLauncher() {
        AdbClient a = adb;
        if (a == null || !a.connected()) {
            if (hasAdb) return; // waits for ADB to connect
            String h = host();
            new Thread(() -> { // Comando TV on the TV knows every app it has; otherwise the common ones
                String json = null;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL("http://" + h + ":8767/apps").openConnection();
                    c.setConnectTimeout(1500);
                    c.setReadTimeout(8000);
                    if (c.getResponseCode() == 200) json = str(readAll(c.getInputStream()));
                } catch (Exception ignored) { }
                if (json == null) {
                    JSONArray arr = new JSONArray();
                    try { for (String[] k : KNOWN) arr.put(new JSONObject().put("pkg", k[0]).put("label", k[1])); } catch (Exception ignored) { }
                    json = arr.toString();
                }
                String j = json;
                ui.post(() -> { try { fillApps(j); } catch (Exception ignored) { } });
            }).start();
            return;
        }
        new Thread(() -> {
            try {
                java.util.List<String> list = a.apps();
                JSONArray arr = new JSONArray();
                for (String pkg : list) {
                    if (pkg.startsWith("com.android.") && !pkg.equals("com.android.vending") || pkg.equals(getPackageName())) continue;
                    arr.put(new JSONObject().put("pkg", pkg).put("label", appName(pkg)));
                }
                String json = arr.toString();
                ui.post(() -> { try { fillApps(json); } catch (Exception ignored) { } });
            } catch (Exception ignored) { }
        }).start();
    }

    /** Plain card with the name, for apps without a picture. */
    private Bitmap letterTile(String label) {
        int w = 320, h = 180;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(DIAL_ON);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFFFFF);
        p.setTextSize(64);
        p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        p.setTextAlign(Paint.Align.CENTER);
        String t = label.isEmpty() ? "?" : label.length() > 10 ? label.substring(0, 1).toUpperCase(PT) : label;
        if (p.measureText(t) > w - 30) p.setTextSize(64f * (w - 30) / p.measureText(t));
        c.drawText(t, w / 2f, h / 2f - (p.descent() + p.ascent()) / 2, p);
        return b;
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private int contentWidth() {
        int w = getResources().getDisplayMetrics().widthPixels;
        return (wide() ? (int) (w * 0.56f) : w) - dp(40);
    }

    private void fillApps(String json) throws Exception {
        JSONArray a = new JSONArray(json);
        appsJson = json;
        apps.removeAllViews();
        int cols = apps.getColumnCount();
        int w = (contentWidth() - dp(10) * (cols - 1)) / cols;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            String pkg = o.getString("pkg");
            String label = o.optString("label", pkg);
            LinearLayout cell = vlay();
            FrameLayout face = new FrameLayout(this);
            face.setBackground(card(dp(14)));
            clip(face, dp(14));
            cell.addView(face, new LinearLayout.LayoutParams(w, w * 9 / 16));
            TextView t = text(12, MUT, null);
            t.setText(label);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(dp(2), dp(5), 0, 0);
            t.setVisibility(View.INVISIBLE); // until there is a picture the card itself says the name
            face.addView(appFace(o, pkg, label, dp(40), () -> t.setVisibility(View.VISIBLE)), new FrameLayout.LayoutParams(-1, -1));
            cell.addView(t, new LinearLayout.LayoutParams(w, -2));
            cell.setContentDescription("Abrir " + label);
            press(cell, null, null, () -> openApp(pkg), () -> addShortcut(pkg), 0);
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
            gp.width = w;
            gp.setMargins(i % cols == 0 ? 0 : dp(10), 0, 0, dp(12));
            apps.addView(cell, gp);
        }
        fillShortcuts();
    }
}
