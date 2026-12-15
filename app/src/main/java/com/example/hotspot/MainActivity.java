package com.example.hotspot;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.security.SecureRandom;

/**
 * Simple on/off hotspot with a user-chosen network name and password.
 *
 * Android gives ordinary apps no way to choose the SSID/password of the system tethering
 * hotspot, and a LocalOnlyHotspot gets random credentials. A Wi-Fi Direct group owner does accept
 * both, so that is what the switch controls. Android requires its name to begin "DIRECT-xx-".
 * Neither option routes the phone's mobile data; that needs the system hotspot screen.
 */
public class MainActivity extends Activity {
    private static final int REQ_PERM = 1;
    private static final int MAX_NAME = 22; // SSID is 32 bytes; "DIRECT-xx-" takes 10.
    private static final int GREEN = Color.rgb(0x1E, 0x8E, 0x3E);
    private static final int GREY = Color.rgb(0x5F, 0x63, 0x68);
    private static final int ACCENT = Color.rgb(0x1A, 0x73, 0xE8);

    private SharedPreferences prefs;
    private WifiP2pManager p2p;
    private WifiP2pManager.Channel channel;
    private boolean running;
    private boolean busy;
    private boolean suppress;

    private LinearLayout hero;
    private TextView statusTv, subTv, errorTv;
    private Switch toggle;
    private EditText nameEt, passEt;
    private CheckBox showPass;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { refresh(); }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("hotspot", MODE_PRIVATE);
        p2p = (WifiP2pManager) getSystemService(Context.WIFI_P2P_SERVICE);
        if (p2p != null) channel = p2p.initialize(this, getMainLooper(), null);
        buildUi();
        render();
    }

    // ---------- UI ----------

    private void buildUi() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        col.setPadding(pad, pad, pad, pad);

        TextView title = text("Hotspot", 30, Color.rgb(0x20, 0x21, 0x24), true);
        title.setPadding(dp(4), dp(8), 0, dp(16));
        col.addView(title);

        // Hero card with the on/off switch
        hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(24), dp(28), dp(24), dp(28));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        statusTv = text("", 26, Color.WHITE, true);
        subTv = text("", 14, Color.argb(220, 255, 255, 255), false);
        labels.addView(statusTv);
        labels.addView(subTv);
        hero.addView(labels, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        toggle = new Switch(this);
        int[][] states = {{android.R.attr.state_checked}, {}};
        toggle.setThumbTintList(new android.content.res.ColorStateList(states,
                new int[] {Color.WHITE, Color.rgb(0xE8, 0xEA, 0xED)}));
        toggle.setTrackTintList(new android.content.res.ColorStateList(states,
                new int[] {Color.argb(150, 255, 255, 255), Color.argb(70, 255, 255, 255)}));
        toggle.setOnCheckedChangeListener((v, on) -> {
            if (suppress) return;
            if (on) start(); else stop();
        });
        hero.addView(toggle);
        col.addView(hero, matchWrap(0, 0, 0, dp(16)));

        // Settings card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(20), dp(20), dp(12));
        card.setBackground(rounded(Color.WHITE, 20));
        card.addView(text("NETWORK NAME", 12, GREY, true));
        nameEt = input(prefs.getString("name", "MyHotspot"), InputType.TYPE_CLASS_TEXT);
        card.addView(nameEt);
        card.addView(text("Shown to others as DIRECT-xx-<name>", 12, GREY, false));
        TextView pl = text("PASSWORD", 12, GREY, true);
        pl.setPadding(0, dp(20), 0, 0);
        card.addView(pl);
        passEt = input(prefs.getString("pass", randomPassword()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        card.addView(passEt);
        showPass = new CheckBox(this);
        showPass.setText("Show password");
        showPass.setOnCheckedChangeListener((v, show) -> {
            passEt.setInputType(InputType.TYPE_CLASS_TEXT | (show
                    ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            passEt.setSelection(passEt.length());
        });
        card.addView(showPass);
        errorTv = text("", 13, Color.rgb(0xD9, 0x30, 0x25), false);
        errorTv.setPadding(0, dp(4), 0, dp(4));
        card.addView(errorTv);
        col.addView(card, matchWrap(0, 0, 0, dp(16)));

        TextView link = text("Want to share mobile internet? Open system hotspot settings", 14, ACCENT, true);
        link.setGravity(Gravity.CENTER);
        link.setPadding(dp(8), dp(12), dp(8), dp(12));
        link.setOnClickListener(v -> openSystemHotspotSettings());
        col.addView(link);

        TextView note = text("This hotspot is a private Wi-Fi network with your own name and "
                + "password. Android doesn't let apps route the phone's mobile data through it; "
                + "the system hotspot does that.", 12, GREY, false);
        note.setGravity(Gravity.CENTER);
        col.addView(note);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.rgb(0xF1, 0xF3, 0xF4));
        sv.setFillViewport(true);
        sv.addView(col);
        sv.setOnApplyWindowInsetsListener((v, ins) -> {
            v.setPadding(ins.getSystemWindowInsetLeft(), ins.getSystemWindowInsetTop(),
                    ins.getSystemWindowInsetRight(), ins.getSystemWindowInsetBottom());
            return ins;
        });
        setContentView(sv);
    }

    private void render() {
        suppress = true;
        toggle.setChecked(running);
        toggle.setEnabled(!busy);
        suppress = false;
        hero.setBackground(rounded(running ? GREEN : GREY, 24));
        statusTv.setText(busy ? (running ? "Stopping…" : "Starting…")
                : running ? "Hotspot on" : "Hotspot off");
        if (!running) subTv.setText(busy ? "One moment" : "Flip the switch to start");
        nameEt.setEnabled(!running && !busy);
        passEt.setEnabled(!running && !busy);
    }

    // ---------- Hotspot control ----------

    private void start() {
        errorTv.setText("");
        String name = nameEt.getText().toString().trim();
        String pass = passEt.getText().toString();
        if (name.isEmpty() || name.getBytes().length > MAX_NAME) {
            fail("Network name must be 1–" + MAX_NAME + " characters.");
            return;
        }
        if (pass.length() < 8 || pass.length() > 63) {
            fail("Password must be 8–63 characters.");
            return;
        }
        String perm = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {perm}, REQ_PERM);
            fail("");
            return;
        }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (!wm.isWifiEnabled()) {
            fail("Turn Wi-Fi on first.");
            startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
            return;
        }
        if (channel == null) { fail("Wi-Fi Direct isn't supported on this device."); return; }

        prefs.edit().putString("name", name).putString("pass", pass).apply();
        String ssid = "DIRECT-" + randomChars(2) + "-" + name;
        WifiP2pConfig config = new WifiP2pConfig.Builder()
                .setNetworkName(ssid)
                .setPassphrase(pass)
                .enablePersistentMode(false)
                .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
                .build();
        busy = true;
        render();
        // Clear any stale group first, then create ours.
        WifiP2pManager.ActionListener create = new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { busy = false; running = true; refresh(); }
            @Override public void onFailure(int reason) { fail("Couldn't start: " + reasonText(reason)); }
        };
        try {
            p2p.removeGroup(channel, new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { p2p.createGroup(channel, config, create); }
                @Override public void onFailure(int r) { p2p.createGroup(channel, config, create); }
            });
        } catch (SecurityException e) {
            fail("Permission denied.");
        }
    }

    private void stop() {
        if (channel == null) return;
        busy = true;
        render();
        WifiP2pManager.ActionListener done = new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { busy = false; running = false; render(); }
            @Override public void onFailure(int r) { busy = false; running = false; render(); }
        };
        p2p.removeGroup(channel, done);
    }

    /** Re-reads the real group state so the UI matches what the system is doing. */
    private void refresh() {
        if (channel == null || !running) return;
        try {
            p2p.requestGroupInfo(channel, (WifiP2pGroup g) -> {
                if (g == null || !g.isGroupOwner()) {
                    running = false;
                    busy = false;
                    render();
                    return;
                }
                busy = false;
                render();
                int n = g.getClientList().size();
                subTv.setText(g.getNetworkName() + "\n" + n + (n == 1 ? " device" : " devices")
                        + " connected");
            });
        } catch (SecurityException ignored) { }
    }

    private void fail(String msg) {
        busy = false;
        running = false;
        errorTv.setText(msg);
        render();
    }

    private void openSystemHotspotSettings() {
        try {
            startActivity(new Intent().setClassName("com.android.settings",
                    "com.android.settings.TetherSettings"));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_PERM && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED) {
            suppress = true; toggle.setChecked(true); suppress = false;
            start();
        } else {
            fail("Permission is needed to start a hotspot.");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        registerReceiver(receiver,
                new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION),
                Context.RECEIVER_NOT_EXPORTED);
        refresh();
    }

    @Override protected void onPause() {
        super.onPause();
        unregisterReceiver(receiver);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (isFinishing() && running && channel != null) p2p.removeGroup(channel, null);
    }

    // ---------- helpers ----------

    private static String reasonText(int r) {
        switch (r) {
            case WifiP2pManager.P2P_UNSUPPORTED: return "Wi-Fi Direct unsupported";
            case WifiP2pManager.BUSY: return "Wi-Fi is busy, try again";
            default: return "error " + r;
        }
    }

    private static final String ALPHANUM =
            "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private static String randomChars(int n) {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(ALPHANUM.charAt(r.nextInt(ALPHANUM.length())));
        return sb.toString();
    }

    private static String randomPassword() { return randomChars(10); }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private EditText input(String value, int type) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        e.setInputType(type);
        e.setTextSize(18);
        return e;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout.LayoutParams matchWrap(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(l, t, r, b);
        return p;
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
}
