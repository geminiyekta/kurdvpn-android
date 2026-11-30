package ir.kurdvpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import com.v2ray.ang.service.TProxyService;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class KurdService extends VpnService {
    private static final String STOP = "ir.kurdvpn.STOP";
    private static final String CHANNEL = "kurdvpn";
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor();
    private static volatile JSONObject connection;
    private static volatile int proxyPort;
    private static CompletableFuture<JSONObject> pending;
    private static CompletableFuture<JSONObject> stopping;
    private static KurdService instance;
    private volatile boolean cancelled;
    private Engine.Route route;
    private Engine.Master master;
    private ParcelFileDescriptor tun;
    private boolean tunnelStarted;
    private File tunnelConfig;
    private ScheduledFuture<?> monitoring;
    private int failedProbes;
    private String endError = "سرویس VPN متوقف شد.";

    static synchronized CompletableFuture<JSONObject> connect(Context context, JSONObject request) {
        if (pending != null || stopping != null || instance != null) {
            return failed("ابتدا اتصال جاری را متوقف کنید.");
        }
        pending = new CompletableFuture<>();
        CompletableFuture<JSONObject> result = pending;
        try {
            context.startForegroundService(new Intent(context, KurdService.class).putExtra("payload", request.toString()));
        } catch (RuntimeException exception) {
            pending = null;
            result.completeExceptionally(new IOException("Android اجازهٔ آغاز VPN را نداد."));
        }
        return result;
    }

    static synchronized CompletableFuture<JSONObject> disconnect() {
        if (stopping != null) return stopping;
        if (instance == null) return CompletableFuture.completedFuture(new JSONObject());
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        stopping = result;
        instance.stopRoute();
        return result;
    }

    private static CompletableFuture<JSONObject> failed(String message) {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        result.completeExceptionally(new IOException(message));
        return result;
    }

    static int proxyPort() { return proxyPort; }

    static JSONObject status() throws Exception {
        return CoreConfig.object("master", true, "route", connection != null ? connection : JSONObject.NULL);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            disconnect();
            return START_NOT_STICKY;
        }
        String payload = intent == null ? null : intent.getStringExtra("payload");
        if (payload == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        synchronized (KurdService.class) {
            if (instance == this) return START_NOT_STICKY;
            instance = this;
        }
        try {
            startForeground(23, notification("در حال اتصال…"));
        } catch (RuntimeException exception) {
            endError = "Android اجازهٔ اجرای VPN در پس‌زمینه را نداد.";
            stopSelf();
            return START_NOT_STICKY;
        }
        WORKER.execute(() -> startRoute(payload));
        return START_NOT_STICKY;
    }

    private void startRoute(String payload) {
        try {
            if (cancelled) throw new IOException("اتصال متوقف شد.");
            JSONObject request = new JSONObject(payload);
            String mode = request.getString("mode");
            if (!"master".equals(mode) && !"chain".equals(mode) && !"v2ray".equals(mode)) {
                throw new IllegalArgumentException("حالت اتصال نامعتبر است.");
            }
            Engine.init(this);
            if (!"v2ray".equals(mode)) master = new Engine.Master(this, request.getJSONObject("profile"), () -> cancelled);
            JSONObject node = "master".equals(mode) ? null : request.getJSONObject("node");
            route = new Engine.Route(node, master == null ? 0 : master.port, true);
            long latency = route.probe(true, 6500);
            if (cancelled) throw new IOException("اتصال متوقف شد.");

            Builder builder = new Builder().setSession("KurdVPN").setMtu(1500)
                .addAddress("198.18.0.1", 30).addRoute("0.0.0.0", 0)
                .addAddress("fd00:6b75:7264::1", 126).addRoute("::", 0)
                .addDnsServer("1.1.1.1").addDisallowedApplication(getPackageName());
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
            tun = builder.establish();
            if (tun == null) throw new IOException("ساخت رابط VPN در Android ناموفق بود.");
            startTunnel();

            JSONObject result = CoreConfig.object("session", UUID.randomUUID().toString(), "alive", true,
                "mode", mode, "label", request.optString("label"), "ms", latency);
            synchronized (KurdService.class) {
                if (cancelled) throw new IOException("اتصال متوقف شد.");
                proxyPort = route.httpPort;
                connection = result;
                if (pending != null) {
                    pending.complete(result);
                    pending = null;
                }
            }
            monitoring = WORKER.scheduleWithFixedDelay(this::checkRoute, 30, 30, TimeUnit.SECONDS);
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(23, notification("متصل"));
        } catch (IllegalArgumentException | IOException exception) {
            closeRoute();
            endError = exception.getMessage();
            stopSelf();
        } catch (Exception | LinkageError exception) {
            closeRoute();
            endError = "هستهٔ اتصال یا رابط VPN راه‌اندازی نشد.";
            stopSelf();
        }
    }

    private void checkRoute() {
        if (cancelled || route == null || connection == null) return;
        try {
            long ms = route.probe(true, 3000);
            failedProbes = 0;
            connection = new JSONObject(connection.toString()).put("alive", true).put("ms", ms);
        } catch (Exception exception) {
            if (++failedProbes < 2) return;
            try { connection = new JSONObject(connection.toString()).put("alive", false); }
            catch (Exception ignored) {}
        }
    }

    private void startTunnel() throws IOException, InterruptedException {
        tunnelConfig = File.createTempFile("vpn-", ".yaml", getCacheDir());
        String yaml = "tunnel:\n  mtu: 1500\n  ipv4: 198.18.0.1\n  ipv6: 'fd00:6b75:7264::1'\n"
            + "socks5:\n  address: '127.0.0.1'\n  port: " + route.socksPort
            + "\n  username: 'kurdvpn'\n  password: '" + route.socksKey + "'\n  udp: 'udp'\n"
            + "misc:\n  log-level: error\n";
        Files.write(tunnelConfig.toPath(), yaml.getBytes(StandardCharsets.UTF_8));
        if (!TProxyService.TProxyStartService(tunnelConfig.getAbsolutePath(), tun.getFd())) {
            throw new IOException("انتقال ترافیک Android شروع نشد.");
        }
        tunnelStarted = true;
        for (int attempt = 0; attempt < 10; attempt++) {
            if (TProxyService.TProxyIsRunning()) return;
            Thread.sleep(50);
        }
        throw new IOException("انتقال ترافیک Android آماده نشد.");
    }

    private Notification notification(String status) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "KurdVPN", NotificationManager.IMPORTANCE_LOW));
        int pendingFlags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), pendingFlags);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, KurdService.class).setAction(STOP), pendingFlags);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(ir.kurdvpn.android.R.drawable.kurd_icon)
            .setContentTitle("KurdVPN").setContentText(status).setContentIntent(open).setOngoing(true)
            .addAction(new Notification.Action.Builder(null, "قطع اتصال", stop).build()).build();
    }

    private void stopRoute() {
        cancelled = true;
        WORKER.execute(() -> {
            closeRoute();
            endError = "اتصال متوقف شد.";
            stopSelf();
        });
    }

    private static synchronized void completeError(String message) {
        if (pending != null) {
            pending.completeExceptionally(new IOException(message));
            pending = null;
        }
    }

    private void closeRoute() {
        connection = null;
        proxyPort = 0;
        if (monitoring != null) {
            monitoring.cancel(false);
            monitoring = null;
        }
        if (tunnelStarted) {
            try { TProxyService.TProxyStopService(); } catch (LinkageError ignored) {}
            tunnelStarted = false;
        }
        if (tun != null) {
            try { tun.close(); } catch (IOException ignored) {}
            tun = null;
        }
        if (route != null) { route.close(); route = null; }
        if (master != null) { master.close(); master = null; }
        if (tunnelConfig != null) { tunnelConfig.delete(); tunnelConfig = null; }
    }

    @Override public void onRevoke() { disconnect(); }
    @Override public void onDestroy() {
        cancelled = true;
        WORKER.execute(() -> {
            closeRoute();
            synchronized (KurdService.class) {
                if (instance != this) return;
                instance = null;
                completeError(endError);
                if (stopping != null) {
                    stopping.complete(new JSONObject());
                    stopping = null;
                }
            }
        });
        super.onDestroy();
    }
}
