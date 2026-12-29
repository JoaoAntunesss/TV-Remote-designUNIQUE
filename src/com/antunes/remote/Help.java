package com.antunes.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Scanner;
import java.util.UUID;
import org.json.JSONObject;

/** Help request sent from inside the app to the AW support list: what the person wrote, app version and phone model. */
final class Help {
    private static final String URL_ = "https://europe-west1-aw-sites-e31c3.cloudfunctions.net/playerSuporte?app=comando";

    static void open(Activity a) {
        int p = Math.round(20 * a.getResources().getDisplayMetrics().density);
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(p, p / 2, p, 0);
        EditText t = new EditText(a), c = new EditText(a);
        t.setHint("O que aconteceu ou o que falta?");
        t.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        t.setMinLines(4);
        t.setGravity(android.view.Gravity.TOP);
        c.setHint("Email ou telemóvel para te respondermos");
        c.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        c.setSingleLine(true);
        TextView n = new TextView(a);
        n.setText("Vai junto a versão da app e o modelo do telemóvel.");
        n.setPadding(0, p / 2, 0, 0);
        l.addView(t);
        l.addView(c);
        l.addView(n);
        AlertDialog d = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Ajuda e sugestões").setView(l).setNegativeButton("Cancelar", null).setPositiveButton("Enviar", null).show();
        android.widget.Button go = d.getButton(AlertDialog.BUTTON_POSITIVE);
        go.setOnClickListener(v -> {
            String tx = t.getText().toString().trim(), ct = c.getText().toString().trim();
            if (tx.length() < 5) { n.setText("Escreve um pouco mais, por favor."); return; }
            go.setEnabled(false);
            n.setText("A enviar…");
            new Thread(() -> {
                String e = send(a, tx, ct);
                a.runOnUiThread(() -> {
                    if (a.isFinishing() || !d.isShowing()) return;
                    if (e == null) { d.dismiss(); Toast.makeText(a, "Recebido, obrigado", Toast.LENGTH_LONG).show(); }
                    else { go.setEnabled(true); n.setText(e); }
                });
            }).start();
        });
    }

    /** Null when it worked; otherwise what to tell the person. */
    private static String send(Activity a, String text, String contact) {
        String bad = "Não deu para enviar. Confirma a internet e tenta outra vez.";
        HttpURLConnection c = null;
        try {
            SharedPreferences p = a.getSharedPreferences("help", 0);
            String id = p.getString("id", "");
            if (id.isEmpty()) p.edit().putString("id", id = UUID.randomUUID().toString().replace("-", "").substring(0, 16)).apply();
            String model = (Build.MANUFACTURER + " " + Build.MODEL).trim(), ver = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
            JSONObject j = new JSONObject().put("texto", text).put("contacto", contact).put("dev", id)
                    .put("diag", new JSONObject().put("app", "Comando TV " + ver).put("aparelho", model).put("android", Build.VERSION.RELEASE));
            c = (HttpURLConnection) new URL(URL_).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.getOutputStream().write(j.toString().getBytes("UTF-8"));
            if (c.getResponseCode() == 200) return null;
            try (InputStream i = c.getErrorStream(); Scanner s = new Scanner(i, "UTF-8").useDelimiter("\\A")) {
                String m = new JSONObject(s.next()).optString("erro");
                return m.isEmpty() ? bad : m;
            }
        } catch (Exception e) { return bad; } finally { if (c != null) c.disconnect(); }
    }
}
