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
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Html;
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
import java.util.ArrayList;
import java.util.List;

/**
 * Simple on/off hotspot with a user-chosen network name and password.
 *
 * Android gives ordinary apps no way to choose the SSID/password of the system tethering
 * hotspot, and a LocalOnlyHotspot gets random credentials. A Wi-Fi Direct group owner does accept
 * both, so that is what the switch controls. Android requires its name to begin "DIRECT-xx-".
 *
 * A Wi-Fi Direct group does not route internet traffic by itself, and apps can't enable real
 * tethering. So once the group is up we start {@link ProxyService}, an HTTP/HTTPS proxy on the
 * group's address that sends other devices' traffic out over the phone's own connection. Those
 * devices just need the proxy host and port set in their Wi-Fi settings.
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
    private boolean proxyRequested;
    private long startedAt;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout hero, shareCard;
    private TextView statusTv, subTv, errorTv, shareTv;
    private Switch toggle;
    private EditText nameEt, passEt;
    private CheckBox showPass;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            refresh();
            ui.postDelayed(this, 2000);
        }
    };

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

        // How-to card, only shown while the hotspot is on
        shareCard = new LinearLayout(this);
        shareCard.setOrientation(LinearLayout.VERTICAL);
        shareCard.setPadding(dp(20), dp(20), dp(20), dp(20));
        shareCard.setBackground(rounded(Color.WHITE, 20));
        shareCard.addView(text("GET INTERNET ON THE OTHER DEVICE", 12, GREY, true));
        shareTv = text("", 15, Color.rgb(0x20, 0x21, 0x24), false);
        shareTv.setTextIsSelectable(true);
        shareTv.setPadding(0, dp(8), 0, 0);
        shareCard.addView(shareTv);
        col.addView(shareCard, matchWrap(0, 0, 0, dp(16)));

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

        // Help card (tap the heading to collapse)
        LinearLayout help = new LinearLayout(this);
        help.setOrientation(LinearLayout.VERTICAL);
        help.setPadding(dp(20), dp(16), dp(20), dp(16));
        help.setBackground(rounded(Color.WHITE, 20));
        TextView helpHead = text("HOW IT WORKS  \u25BE", 12, GREY, true);
        helpHead.setPadding(0, 0, 0, dp(4));
        TextView helpBody = text("", 14, Color.rgb(0x20, 0x21, 0x24), false);
        helpBody.setText(Html.fromHtml(HELP_HTML, Html.FROM_HTML_MODE_COMPACT));
        helpBody.setPadding(0, dp(8), 0, 0);
        helpHead.setOnClickListener(v -> {
            boolean show = helpBody.getVisibility() != View.VISIBLE;
            helpBody.setVisibility(show ? View.VISIBLE : View.GONE);
            helpHead.setText("HOW IT WORKS  " + (show ? "\u25BE" : "\u25B8"));
        });
        help.addView(helpHead);
        help.addView(helpBody);
        col.addView(help, matchWrap(0, 0, 0, dp(8)));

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
        shareCard.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running && shareTv.length() == 0) shareTv.setText("Starting internet sharing…");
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
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) need.add(perm);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("askedNotifications", false)) {
            need.add(Manifest.permission.POST_NOTIFICATIONS); // for the "sharing" notification
            prefs.edit().putBoolean("askedNotifications", true).apply();
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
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
            @Override public void onSuccess() {
                busy = false;
                running = true;
                startedAt = SystemClock.elapsedRealtime();
                render();
                ui.removeCallbacks(tick);
                ui.post(tick);
            }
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
        stopSharing();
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
                if (!running) return;
                if (g == null || !g.isGroupOwner()) {
                    // The group can take a moment to appear right after it is created.
                    if (SystemClock.elapsedRealtime() - startedAt > 6000) {
                        stopSharing();
                        running = false;
                        busy = false;
                        render();
                    }
                    return;
                }
                int n = g.getClientList().size();
                String sub = g.getNetworkName() + "\n" + n + (n == 1 ? " device" : " devices")
                        + " connected";
                p2p.requestConnectionInfo(channel, info -> {
                    if (!running) return;
                    String line;
                    String err = ProxyService.lastError();
                    ProxyServer ps = ProxyService.current();
                    if (info != null && info.groupFormed && info.isGroupOwner
                            && info.groupOwnerAddress != null) {
                        String host = info.groupOwnerAddress.getHostAddress();
                        if (!proxyRequested) {
                            proxyRequested = true;
                            ProxyService.start(this, info.groupOwnerAddress);
                        }
                        shareTv.setText(Html.fromHtml(
                                "<b>1. Join the network</b><br>On the other device, connect to <b>"
                                + Html.escapeHtml(g.getNetworkName()) + "</b> with the password "
                                + "above. If it warns \u201cno internet\u201d, that's normal; stay "
                                + "connected.<br><br>"
                                + "<b>2. Set the proxy</b><br>In that network's settings, set "
                                + "<b>Proxy</b> to <b>Manual</b> and enter:<br>"
                                + "&nbsp;&nbsp;Host: <b>" + host + "</b><br>"
                                + "&nbsp;&nbsp;Port: <b>" + ProxyService.PORT + "</b><br><br>"
                                + "<b>3. Browse</b><br>Open a web page. The data used shows in the "
                                + "green card. Steps for each kind of device are in \u201cHow it "
                                + "works\u201d below.", Html.FROM_HTML_MODE_COMPACT));
                    }
                    if (err != null) line = "Internet sharing failed: " + err;
                    else if (ps != null) line = "Internet: " + formatBytes(ps.bytesTransferred())
                            + " shared";
                    else line = "Starting internet sharing…";
                    busy = false;
                    render();
                    subTv.setText(sub + "\n" + line);
                });
            });
        } catch (SecurityException ignored) { }
    }

    private void stopSharing() {
        proxyRequested = false;
        ui.removeCallbacks(tick);
        ProxyService.stop(this);
        shareTv.setText("");
    }

    private static String formatBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format("%.1f MB", b / 1048576.0);
        return String.format("%.2f GB", b / 1073741824.0);
    }

    private void fail(String msg) {
        stopSharing();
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
        String main = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
        if (code == REQ_PERM && checkSelfPermission(main) == PackageManager.PERMISSION_GRANTED) {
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
        if (running) { ui.removeCallbacks(tick); ui.post(tick); }
    }

    @Override protected void onPause() {
        super.onPause();
        unregisterReceiver(receiver);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (isFinishing() && running && channel != null) {
            stopSharing();
            p2p.removeGroup(channel, null);
        }
    }

    // ---------- helpers ----------

    private static final String HELP_HTML =
            "<b>What this does</b><br>"
            + "It makes a Wi-Fi network with the name and password you choose. Android doesn't let "
            + "apps turn on real tethering, so the internet is shared through a built-in proxy: "
            + "other devices send their web traffic to this phone, and the phone forwards it over "
            + "its own mobile data (or Wi-Fi).<br><br>"
            + "<b>Before you start</b><br>"
            + "\u2022 Keep Wi-Fi switched on; the hotspot uses it.<br>"
            + "\u2022 The phone needs its own working internet (mobile data is fine).<br>"
            + "\u2022 Choose a password of 8 or more characters.<br><br>"
            + "<b>On the other device</b><br>"
            + "Join the network, then set its proxy to Manual using the host and port shown in the "
            + "green panel (normally 192.168.49.1 and port 8282).<br><br>"
            + "<b>Android:</b> Settings \u203A Wi-Fi \u203A tap the network\u2019s gear \u203A "
            + "Advanced \u203A Proxy \u203A Manual.<br>"
            + "<b>iPhone / iPad:</b> Settings \u203A Wi-Fi \u203A tap (i) next to the network "
            + "\u203A Configure Proxy \u203A Manual.<br>"
            + "<b>Windows 11:</b> Settings \u203A Network &amp; internet \u203A Proxy \u203A Manual "
            + "proxy setup \u203A Edit \u203A turn on, enter host and port.<br>"
            + "<b>Mac:</b> System Settings \u203A Wi-Fi \u203A Details \u203A Proxies \u203A turn on "
            + "both Web Proxy (HTTP) and Secure Web Proxy (HTTPS), enter host and port.<br><br>"
            + "<b>What works</b><br>"
            + "Web browsing and most apps that follow the system proxy. Some apps, games, VPNs and "
            + "system services ignore proxies and won\u2019t get internet. Video calls and anything "
            + "that needs UDP usually won\u2019t work.<br><br>"
            + "<b>If it doesn\u2019t work</b><br>"
            + "\u2022 Check the host and port are typed exactly as shown.<br>"
            + "\u2022 Make sure the phone itself can load a web page.<br>"
            + "\u2022 Switch the hotspot off and on again, then reconnect the other device.<br>"
            + "\u2022 \u201CNo internet\u201D on the other device is normal; try a browser anyway.<br>"
            + "\u2022 Remove the proxy setting when you leave the network, or that device will "
            + "stop loading pages elsewhere.<br><br>"
            + "<b>Need everything shared, not just proxy-aware apps?</b><br>"
            + "Use the system hotspot via the link above. It shares all traffic but can\u2019t use "
            + "a custom network name.";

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
