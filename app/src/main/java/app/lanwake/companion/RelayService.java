package app.lanwake.companion;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.IBinder;
import android.os.PowerManager;
import org.json.JSONObject;

import java.io.IOException;
import java.net.Inet4Address;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

public final class RelayService extends Service {
    static final String CONNECTING = "正在连接唤醒服务…";
    private static final String CHANNEL = "wake_receive";
    private static final int NOTIFICATION_ID = 1;
    private static final long LOCK_TIMEOUT = 6 * 60_000L;
    private static volatile boolean running;

    private SharedPreferences settings;
    private NotificationManager notifications;
    private ConnectivityManager networking;
    private PowerManager.WakeLock wakeLock;
    private Thread worker;
    private volatile boolean active;
    private volatile Network defaultNetwork;
    private volatile Ntfy.Stream subscription;
    private ConnectivityManager.NetworkCallback networkCallback;

    static boolean isRunning() {
        return running;
    }

    static boolean start(Context context) {
        try {
            context.startForegroundService(new Intent(context, RelayService.class));
            return true;
        } catch (IllegalStateException | SecurityException e) {
            AppSettings.of(context).edit().putString(AppSettings.STATUS,
                    "系统限制了后台启动。打开应用后重新开启接收。").apply();
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        settings = AppSettings.of(this);
        notifications = getSystemService(NotificationManager.class);
        networking = getSystemService(ConnectivityManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "后台接收",
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        notifications.createNotificationChannel(channel);
        wakeLock = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WakePhone:Receive");
        wakeLock.setReferenceCounted(false);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (active) {
            return START_STICKY;
        }
        try {
            startForeground(NOTIFICATION_ID, notification(CONNECTING));
        } catch (IllegalStateException | SecurityException e) {
            settings.edit().putString(AppSettings.STATUS,
                    "系统限制了后台接收，请检查应用权限。").apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!AppSettings.shouldReceive(settings)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        byte[] mac;
        Inet4Address target;
        WakeProtocol protocol;
        try {
            mac = LanWake.mac(settings.getString(AppSettings.MAC, ""));
            target = LanWake.targetIpv4(settings.getString(AppSettings.IPV4, ""));
            protocol = new WakeProtocol(settings.getString(AppSettings.KEY, ""));
        } catch (IllegalArgumentException e) {
            settings.edit().putBoolean(AppSettings.RECEIVE, false)
                    .putString(AppSettings.STATUS, "请检查账号、电脑 MAC 和 IPv4。").apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        active = true;
        running = true;
        updateStatus(CONNECTING);
        renewWakeLock();
        watchNetwork();
        worker = new Thread(() -> receive(protocol, mac, target), "WakeReceive");
        worker.start();
        return START_STICKY;
    }

    private void watchNetwork() {
        defaultNetwork = networking.getActiveNetwork();
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                Network previous = defaultNetwork;
                defaultNetwork = network;
                if (!Objects.equals(previous, network)) {
                    closeSubscription();
                }
            }

            @Override
            public void onLost(Network network) {
                if (network.equals(defaultNetwork)) {
                    defaultNetwork = null;
                    closeSubscription();
                }
            }
        };
        try {
            networking.registerDefaultNetworkCallback(callback);
            networkCallback = callback;
        } catch (RuntimeException ignored) {
            // A read timeout also returns the service to its reconnect loop.
        }
    }

    private void receive(WakeProtocol protocol, byte[] mac, Inet4Address target) {
        String commandTopic = protocol.topic("wake");
        String replyTopic = protocol.topic("ack");
        int retry = 1_000;
        while (shouldContinue()) {
            renewWakeLock();
            try (Ntfy.Stream input = Ntfy.subscribe(commandTopic, 45, 70_000)) {
                subscription = input;
                retry = 1_000;
                updateStatus("后台接收已连接");
                while (shouldContinue()) {
                    JSONObject event = input.next();
                    renewWakeLock();
                    if ("message".equals(event.optString("event"))) {
                        handleRequest(event, protocol, replyTopic, mac, target);
                    }
                }
            } catch (IOException e) {
                updateStatus("连接中断，正在重连…");
            } finally {
                subscription = null;
            }
            if (!shouldContinue()) {
                break;
            }
            try {
                Thread.sleep(retry);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            retry = Math.min(retry * 2, 25_000);
        }
    }

    private void handleRequest(JSONObject event, WakeProtocol protocol, String replyTopic,
                               byte[] mac, Inet4Address target) {
        long now = WakeProtocol.now();
        String request = protocol.verifyWake(event.optString("message"), now);
        if (request == null || !shouldContinue() || !remember(request, now)) {
            return;
        }
        String result = LanWake.send(this, mac, target);
        if (WakeProtocol.SENT.equals(result)) {
            updateStatus("已提交唤醒包，后台接收仍在线");
        } else if (WakeProtocol.NO_LAN.equals(result)) {
            updateStatus("请检查辅助机的 Wi-Fi 和电脑 IP");
        } else {
            String detail = LanWake.lastFailure();
            updateStatus(detail.isEmpty() ? "局域网发包失败，等待下一次请求"
                    : "局域网发包失败：" + detail);
        }
        if (shouldContinue()) {
            try {
                Ntfy.publish(replyTopic, protocol.acknowledgement(
                        WakeProtocol.now(), request, result));
            } catch (IOException ignored) {
                // The local packet can succeed even if the acknowledgement cannot be delivered.
            }
        }
    }

    private boolean remember(String request, long now) {
        Set<String> previous = settings.getStringSet(AppSettings.SEEN, Collections.emptySet());
        Set<String> entries = new HashSet<>();
        for (String item : previous) {
            int delimiter = item.lastIndexOf('/');
            if (delimiter <= 0) {
                continue;
            }
            try {
                long age = now - Long.parseLong(item.substring(delimiter + 1));
                if (age >= -90 && age <= 90) {
                    if (item.substring(0, delimiter).equals(request)) {
                        return false;
                    }
                    entries.add(item);
                }
            } catch (NumberFormatException ignored) {
                // Ignore malformed local history.
            }
        }
        entries.add(request + "/" + now);
        return settings.edit().putStringSet(AppSettings.SEEN, entries).commit();
    }

    private boolean shouldContinue() {
        return active && settings.getBoolean(AppSettings.RECEIVE, false);
    }

    private synchronized void renewWakeLock() {
        if (shouldContinue()) {
            wakeLock.acquire(LOCK_TIMEOUT);
        }
    }

    private synchronized void updateStatus(String text) {
        if (active) {
            settings.edit().putString(AppSettings.STATUS, text).apply();
            notifications.notify(NOTIFICATION_ID, notification(text));
        }
    }

    private Notification notification(String status) {
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.OPEN_HELPER, true);
        PendingIntent click = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_power)
                .setContentTitle("电脑唤醒 3.4 · 后台接收")
                .setContentText(status)
                .setContentIntent(click)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build();
    }

    private void closeSubscription() {
        Ntfy.Stream current = subscription;
        if (current != null) {
            new Thread(current::close, "WakeDisconnect").start();
        }
    }

    @Override
    public void onDestroy() {
        synchronized (this) {
            active = false;
            running = false;
            if (wakeLock.isHeld()) {
                wakeLock.release();
            }
        }
        if (networkCallback != null) {
            networking.unregisterNetworkCallback(networkCallback);
        }
        if (worker != null) {
            worker.interrupt();
        }
        closeSubscription();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
