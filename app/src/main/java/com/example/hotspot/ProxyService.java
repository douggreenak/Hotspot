package com.example.hotspot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.IBinder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Keeps the {@link ProxyServer} alive (as a foreground service) while the hotspot is on.
 * Traffic from hotspot clients leaves through whatever internet connection the phone is
 * currently using, mobile data or Wi-Fi.
 */
public class ProxyService extends Service {
    public static final int PORT = 8282;
    private static final String CHANNEL = "sharing";
    private static final String EXTRA_ADDR = "addr";

    private static volatile ProxyServer current;
    private static volatile String lastError;

    public static ProxyServer current() { return current; }
    public static String lastError() { return lastError; }

    public static void start(Context c, InetAddress bindAddr) {
        lastError = null;
        c.startForegroundService(new Intent(c, ProxyService.class)
                .putExtra(EXTRA_ADDR, bindAddr.getHostAddress()));
    }

    public static void stop(Context c) {
        c.stopService(new Intent(c, ProxyService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Internet sharing",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle("Hotspot is sharing internet")
                .setContentText("Tap to open")
                .setOngoing(true)
                .setContentIntent(open)
                .build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);

        stopServer();
        String addr = intent == null ? null : intent.getStringExtra(EXTRA_ADDR);
        if (addr == null) {
            lastError = "no hotspot address";
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            ProxyServer s = new ProxyServer(InetAddress.getByName(addr), PORT,
                    new PhoneOutbound(getSystemService(ConnectivityManager.class)));
            s.start();
            current = s;
        } catch (IOException e) {
            lastError = e.getMessage();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        stopServer();
        super.onDestroy();
    }

    private static void stopServer() {
        ProxyServer s = current;
        current = null;
        if (s != null) s.stop();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    /** Sends each connection out over the phone's current default internet network. */
    private static class PhoneOutbound implements ProxyServer.Outbound {
        private final ConnectivityManager cm;
        PhoneOutbound(ConnectivityManager cm) { this.cm = cm; }

        private Network net() throws IOException {
            Network n = cm.getActiveNetwork();
            if (n == null) throw new IOException("phone has no internet connection");
            return n;
        }

        @Override public InetAddress[] resolve(String host) throws IOException {
            return net().getAllByName(host);
        }

        @Override public Socket connect(InetAddress a, int port, int timeoutMs) throws IOException {
            Network n = net();
            Socket s = new Socket();
            try {
                n.bindSocket(s);
                s.connect(new InetSocketAddress(a, port), timeoutMs);
                return s;
            } catch (IOException e) {
                s.close();
                throw e;
            }
        }
    }
}
