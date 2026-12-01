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
    private static volatile String targetMode;
    private static volatile int proxyPort;
    private static CompletableFuture<JSONObject> pending;
    private static CompletableFuture<JSONObject> stopping;
    private static KurdService instance;
    private volatile boolean cancelled;
    private Engine.Route route;
    private JSONObject nodeConfig;
    private String nodeName = "";
    private Engine.Master master;
    private String masterProfile;
    private String masterName = "";
    private ParcelFileDescriptor tun;
    private boolean tunnelStarted;
    private File tunnelConfig;
    private ScheduledFuture<?> monitoring;
    private int failedProbes;
    private String endError = "@vpnStopped";

    static synchronized CompletableFuture<JSONObject> connect(Context context, JSONObject request) {
        if (pending != null || stopping != null || (instance != null && instance.cancelled)) {
            return failed("@busyRoute");
        }
        pending = new CompletableFuture<>();
        CompletableFuture<JSONObject> result = pending;
        targetMode = request.optString("mode");
        String payload = request.toString();
        if (instance != null) {
            KurdService active = instance;
            WORKER.execute(() -> active.startRoute(payload));
            return result;
        }
        try {
            context.startForegroundService(new Intent(context, KurdService.class).putExtra("payload", payload));
        } catch (RuntimeException exception) {
            pending = null;
            targetMode = null;
            result.completeExceptionally(new IOException("@vpnStart"));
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
        JSONObject current = connection;
        String target = targetMode;
        return CoreConfig.object("master", true, "route", current != null ? current : JSONObject.NULL,
            "pendingMode", target != null ? target : JSONObject.NULL);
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
            startForeground(23, notification("connecting"));
        } catch (RuntimeException exception) {
            endError = "@vpnBackground";
            stopSelf();
            return START_NOT_STICKY;
        }
        WORKER.execute(() -> startRoute(payload));
        return START_NOT_STICKY;
    }

    private void startRoute(String payload) {
        Engine.Route candidate = null;
        Engine.Master candidateMaster = null;
        String profileSignature = null;
        String candidateMasterName = "";
        String failure = null;
        try {
            if (cancelled) throw new IOException("@routeStopped");
            JSONObject request = new JSONObject(payload);
            String mode = request.getString("mode");
            if (!"master".equals(mode) && !"chain".equals(mode) && !"v2ray".equals(mode)) {
                throw new IllegalArgumentException("@invalidRoute");
            }
            Engine.init(this);
            if (!"v2ray".equals(mode)) {
                boolean keepMaster = request.optBoolean("keepMaster") && masterProfile != null;
                JSONObject profile = keepMaster ? new JSONObject(masterProfile) : request.getJSONObject("profile");
                candidateMasterName = keepMaster ? masterName : request.optString("masterLabel");
                profileSignature = profile.toString();
                candidateMaster = profileSignature.equals(masterProfile) && master != null && master.alive()
                    ? master : new Engine.Master(this, profile, () -> cancelled);
            }
            boolean keepNode = request.optBoolean("keepV2ray") && nodeConfig != null;
            JSONObject node = "master".equals(mode) ? null : keepNode ? nodeConfig : request.getJSONObject("node");
            String candidateNodeName = node == null ? "" : keepNode ? nodeName : request.optString("nodeLabel");
            candidate = new Engine.Route(node, candidateMaster == null ? 0 : candidateMaster.port, true);
            long latency = candidate.probe(true, candidateMaster == null ? 6500 : 12000);
            if (cancelled) throw new IOException("@routeStopped");

            JSONObject result = CoreConfig.object("session", UUID.randomUUID().toString(), "alive", true,
                "mode", mode, "label", candidateNodeName.isEmpty() ? candidateMasterName
                    : candidateMasterName.isEmpty() ? candidateNodeName : candidateNodeName + " + " + candidateMasterName,
                "ms", latency);
            if (tun == null) establishTunnel();
            switchTunnel(candidate);
            Engine.Route previousRoute = route;
            Engine.Master previousMaster = master;
            route = candidate;
            nodeConfig = node;
            nodeName = candidateNodeName;
            master = candidateMaster;
            masterProfile = profileSignature;
            masterName = candidateMasterName;
            if (previousRoute != null) previousRoute.close();
            if (previousMaster != null && previousMaster != master) previousMaster.close();
            failedProbes = 0;
            synchronized (KurdService.class) {
                if (cancelled) throw new IOException("@routeStopped");
                proxyPort = route.httpPort;
                connection = result;
                targetMode = null;
                if (pending != null) {
                    CompletableFuture<JSONObject> completed = pending;
                    pending = null;
                    completed.complete(result);
                }
            }
            if (monitoring == null) monitoring = WORKER.scheduleWithFixedDelay(this::checkRoute, 30, 30, TimeUnit.SECONDS);
            refreshNotification();
        } catch (IllegalArgumentException | IOException exception) {
            failure = Messages.safeError(exception.getMessage(), "@coreTunnelStart");
        } catch (Exception | LinkageError exception) {
            failure = "@coreTunnelStart";
        } finally {
            if (candidate != null && candidate != route) candidate.close();
            if (candidateMaster != null && candidateMaster != master) candidateMaster.close();
        }
        if (failure != null) {
            if (connection != null && !cancelled) completeError(failure);
            else {
                closeRoute();
                endError = failure;
                stopSelf();
            }
        }
    }

    private void establishTunnel() throws Exception {
        Builder builder = new Builder().setSession("KurdVPN").setMtu(1500)
            .addAddress("198.18.0.1", 30).addRoute("0.0.0.0", 0)
            .addAddress("fd00:6b75:7264::1", 126).addRoute("::", 0)
            .addDnsServer("1.1.1.1").addDisallowedApplication(getPackageName());
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
        tun = builder.establish();
        if (tun == null) throw new IOException("@tunnelCreate");
    }

    private void checkRoute() {
        if (cancelled || route == null || connection == null) return;
        try {
            long ms = route.probe(true, master == null ? 3000 : 8000);
            failedProbes = 0;
            connection = new JSONObject(connection.toString()).put("alive", tunnelStarted && TProxyService.TProxyIsRunning()).put("ms", ms);
        } catch (Exception exception) {
            if (++failedProbes < 2) return;
            try { connection = new JSONObject(connection.toString()).put("alive", false); }
            catch (Exception ignored) {}
        }
    }

    private void switchTunnel(Engine.Route next) throws Exception {
        File config = File.createTempFile("vpn-", ".yaml", getCacheDir());
        File previous = tunnelConfig;
        String yaml = "tunnel:\n  mtu: 1500\n  ipv4: 198.18.0.1\n  ipv6: 'fd00:6b75:7264::1'\n"
            + "socks5:\n  address: '127.0.0.1'\n  port: " + next.socksPort
            + "\n  username: 'kurdvpn'\n  password: '" + next.socksKey + "'\n  udp: 'udp'\n"
            + "misc:\n  log-level: error\n";
        try {
            Files.write(config.toPath(), yaml.getBytes(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            config.delete();
            throw exception;
        }
        stopTunnel();
        try {
            startTunnel(config);
        } catch (Exception | LinkageError exception) {
            stopTunnel();
            config.delete();
            if (previous != null) {
                try {
                    startTunnel(previous);
                } catch (Exception | LinkageError rollback) {
                    stopTunnel();
                    if (connection != null) connection = new JSONObject(connection.toString()).put("alive", false);
                }
            }
            throw exception;
        }
        tunnelConfig = config;
        if (previous != null) previous.delete();
    }

    private void startTunnel(File config) throws IOException, InterruptedException {
        if (!TProxyService.TProxyStartService(config.getAbsolutePath(), tun.getFd())) {
            throw new IOException("@tunnelStart");
        }
        tunnelStarted = true;
        Thread.sleep(100);
        if (!TProxyService.TProxyIsRunning()) throw new IOException("@tunnelNotReady");
    }

    private void stopTunnel() {
        if (!tunnelStarted) return;
        try { TProxyService.TProxyStopService(); } catch (LinkageError ignored) {}
        tunnelStarted = false;
    }

    static synchronized void updateNotificationLanguage() {
        KurdService service = instance;
        if (service != null && !service.cancelled) service.refreshNotification();
    }

    private void refreshNotification() {
        JSONObject status = connection;
        String key = status == null ? "connecting" : status.optBoolean("alive") ? "connected" : "interrupted";
        try {
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(23, notification(key));
        } catch (RuntimeException ignored) {}
    }

    private Notification notification(String status) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "KurdVPN", NotificationManager.IMPORTANCE_LOW));
        int pendingFlags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), pendingFlags);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, KurdService.class).setAction(STOP), pendingFlags);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(ir.kurdvpn.android.R.drawable.kurd_icon)
            .setContentTitle("KurdVPN").setContentText(Messages.text(this, status)).setContentIntent(open).setOngoing(true)
            .addAction(new Notification.Action.Builder(null, Messages.text(this, "disconnect"), stop).build()).build();
    }

    private void stopRoute() {
        cancelled = true;
        WORKER.execute(() -> {
            closeRoute();
            endError = "@routeStopped";
            stopSelf();
        });
    }

    private static synchronized void completeError(String message) {
        targetMode = null;
        if (pending != null) {
            CompletableFuture<JSONObject> completed = pending;
            pending = null;
            completed.completeExceptionally(new IOException(message));
        }
    }

    private void closeRoute() {
        connection = null;
        proxyPort = 0;
        if (monitoring != null) {
            monitoring.cancel(false);
            monitoring = null;
        }
        stopTunnel();
        if (tun != null) {
            try { tun.close(); } catch (IOException ignored) {}
            tun = null;
        }
        if (route != null) { route.close(); route = null; }
        nodeConfig = null;
        nodeName = "";
        if (master != null) { master.close(); master = null; }
        masterProfile = null;
        masterName = "";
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
