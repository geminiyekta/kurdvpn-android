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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class KurdService extends VpnService {
    private static final String STOP = "ir.kurdvpn.STOP";
    private static final String CHANNEL = "kurdvpn";
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor();
    private static volatile JSONObject connection;
    private static volatile int proxyPort;
    private static final ExecutorService PREPARATION = Executors.newFixedThreadPool(3);
    private static final ScheduledExecutorService MONITOR = Executors.newSingleThreadScheduledExecutor();
    private static Attempt pending;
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

    private static final class Attempt {
        final JSONObject request;
        final String id;
        final CompletableFuture<JSONObject> result = new CompletableFuture<>();
        final CompletableFuture<Prepared> ready = new CompletableFuture<>();
        final Engine.Probe probe = new Engine.Probe();
        volatile boolean cancelled;
        Future<?> task;
        boolean queued;

        Attempt(JSONObject request) {
            this.request = request;
            this.id = request.optString("attemptId", UUID.randomUUID().toString());
        }

        void check() throws IOException {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new IOException("@connectCancelled");
        }

        void cancel(String reason) {
            cancelled = true;
            probe.cancel();
            if (task != null) task.cancel(true);
            IOException error = new IOException(reason);
            ready.completeExceptionally(error);
            result.completeExceptionally(error);
        }
    }

    private static final class Prepared implements AutoCloseable {
        Engine.Route route;
        Engine.Master master;
        boolean ownsMaster;
        JSONObject node;
        String nodeName = "";
        String masterProfile;
        String masterName = "";
        long latency;

        @Override public void close() {
            if (route != null) route.close();
            if (ownsMaster && master != null) master.close();
        }
    }

    static synchronized CompletableFuture<JSONObject> connect(Context context, JSONObject request) {
        if (pending != null || stopping != null || (instance != null && instance.cancelled)) {
            return failed("@busyRoute");
        }
        Attempt attempt = new Attempt(request);
        pending = attempt;
        if (instance != null) {
            instance.enqueue(attempt);
        } else {
            try {
                context.startForegroundService(new Intent(context, KurdService.class).putExtra("attempt", attempt.id));
            } catch (RuntimeException exception) {
                pending = null;
                attempt.result.completeExceptionally(new IOException("@vpnStart"));
            }
        }
        return attempt.result;
    }

    static synchronized void cancelConnection(String id) {
        if (pending == null || !pending.id.equals(id)) return;
        Attempt attempt = pending;
        pending = null;
        attempt.cancel("@connectCancelled");
        if (instance != null) instance.scheduleIdleStop();
    }

    static synchronized CompletableFuture<JSONObject> disconnect() {
        if (pending != null) {
            Attempt attempt = pending;
            pending = null;
            attempt.cancel("@routeStopped");
        }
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

    static synchronized JSONObject status() throws Exception {
        return CoreConfig.object("master", true, "route", connection != null ? connection : JSONObject.NULL,
            "pendingMode", pending != null ? pending.request.optString("mode") : JSONObject.NULL,
            "pendingEngine", pending != null ? pending.request.optString("engine") : JSONObject.NULL,
            "pendingAttempt", pending != null ? pending.id : JSONObject.NULL);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            disconnect();
            return START_NOT_STICKY;
        }
        if (intent == null || intent.getStringExtra("attempt") == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        synchronized (KurdService.class) {
            if (instance != this) {
                instance = this;
                try {
                    startForeground(23, notification("connecting"));
                } catch (RuntimeException exception) {
                    endError = "@vpnBackground";
                    stopSelf();
                    return START_NOT_STICKY;
                }
            }
            if (pending != null) enqueue(pending);
            else scheduleIdleStop();
        }
        return START_NOT_STICKY;
    }

    private void enqueue(Attempt attempt) {
        if (attempt.queued) return;
        attempt.queued = true;
        WORKER.execute(() -> startRoute(attempt));
    }

    private void scheduleIdleStop() {
        WORKER.schedule(() -> {
            synchronized (KurdService.class) {
                if (instance == this && pending == null && connection == null && !cancelled) {
                    cancelled = true;
                    stopSelf();
                }
            }
        }, 3, TimeUnit.SECONDS);
    }

    private void startRoute(Attempt attempt) {
        Prepared candidate = null;
        String failure = null;
        try {
            synchronized (KurdService.class) {
                if (pending != attempt || cancelled) return;
                Engine.Master previousMaster = master;
                String previousMasterProfile = masterProfile;
                String previousMasterName = masterName;
                JSONObject previousNode = nodeConfig;
                String previousNodeName = nodeName;
                attempt.task = PREPARATION.submit(() -> prepareRoute(
                    attempt, previousNode, previousNodeName, previousMaster, previousMasterProfile, previousMasterName));
            }
            candidate = attempt.ready.get();
            synchronized (KurdService.class) {
                if (pending != attempt || cancelled) return;
                String mode = attempt.request.getString("mode");
                JSONObject result = CoreConfig.object("session", UUID.randomUUID().toString(), "alive", true,
                    "mode", mode, "label", candidate.nodeName.isEmpty() ? candidate.masterName
                        : candidate.masterName.isEmpty() ? candidate.nodeName : candidate.nodeName + " + " + candidate.masterName,
                    "ms", candidate.latency);
                if (tun == null) establishTunnel();
                switchTunnel(candidate.route);
                Engine.Route previousRoute = route;
                Engine.Master previousMaster = master;
                route = candidate.route;
                nodeConfig = candidate.node;
                nodeName = candidate.nodeName;
                master = candidate.master;
                masterProfile = candidate.masterProfile;
                masterName = candidate.masterName;
                candidate.route = null;
                candidate.ownsMaster = false;
                failedProbes = 0;
                proxyPort = route.httpPort;
                connection = result;
                pending = null;
                attempt.result.complete(result);
                if (previousRoute != null) PREPARATION.execute(previousRoute::close);
                if (previousMaster != null && previousMaster != master) PREPARATION.execute(previousMaster::close);
            }
            if (monitoring == null) monitoring = MONITOR.scheduleWithFixedDelay(this::checkRoute, 30, 30, TimeUnit.SECONDS);
            refreshNotification();
        } catch (ExecutionException exception) {
            failure = Messages.safeError(exception.getCause().getMessage(), "@coreTunnelStart");
        } catch (Exception | LinkageError exception) {
            failure = Messages.safeError(exception.getMessage(), "@coreTunnelStart");
        } finally {
            if (candidate != null) candidate.close();
        }
        if (failure != null) {
            synchronized (KurdService.class) {
                if (pending != attempt) return;
                pending = null;
                if (connection == null && tun != null) closeRoute();
                attempt.result.completeExceptionally(new IOException(failure));
                scheduleIdleStop();
            }
        }
    }

    private void prepareRoute(Attempt attempt, JSONObject previousNode, String previousNodeName,
                              Engine.Master previousMaster, String previousMasterProfile, String previousMasterName) {
        Prepared candidate = new Prepared();
        boolean handedOff = false;
        try {
            attempt.check();
            JSONObject request = attempt.request;
            String mode = request.getString("mode");
            if (!"master".equals(mode) && !"chain".equals(mode) && !"v2ray".equals(mode)) {
                throw new IllegalArgumentException("@invalidRoute");
            }
            Engine.init(this);
            if (!"v2ray".equals(mode)) {
                boolean keepMaster = request.optBoolean("keepMaster") && previousMasterProfile != null;
                JSONObject profile = keepMaster ? new JSONObject(previousMasterProfile) : request.getJSONObject("profile");
                candidate.masterName = keepMaster ? previousMasterName : request.optString("masterLabel");
                candidate.masterProfile = profile.toString();
                if (candidate.masterProfile.equals(previousMasterProfile) && previousMaster != null && previousMaster.alive()) {
                    candidate.master = previousMaster;
                } else {
                    candidate.master = new Engine.Master(this, profile, () -> attempt.cancelled || cancelled);
                    candidate.ownsMaster = true;
                }
            }
            attempt.check();
            if (!"master".equals(mode)) {
                boolean keepNode = request.optBoolean("keepV2ray") && previousNode != null;
                candidate.node = keepNode ? previousNode : request.getJSONObject("node");
                candidate.nodeName = keepNode ? previousNodeName : request.optString("nodeLabel");
            }
            candidate.route = new Engine.Route(candidate.node, candidate.master == null ? 0 : candidate.master.port, true);
            attempt.check();
            candidate.latency = candidate.route.probe(true, candidate.master == null ? 6500 : 12000, attempt.probe);
            attempt.check();
            handedOff = attempt.ready.complete(candidate);
        } catch (Exception | LinkageError exception) {
            attempt.ready.completeExceptionally(exception);
        } finally {
            if (!handedOff) candidate.close();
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
        Engine.Route active;
        int timeout;
        synchronized (KurdService.class) {
            if (cancelled || route == null || connection == null) return;
            active = route;
            timeout = master == null ? 3000 : 8000;
        }
        long ms = -1;
        try { ms = active.probe(true, timeout); } catch (Exception ignored) {}
        synchronized (KurdService.class) {
            if (cancelled || route != active || connection == null) return;
            if (ms < 0 && ++failedProbes < 2) return;
            try {
                JSONObject result = new JSONObject(connection.toString());
                if (ms >= 0) {
                    failedProbes = 0;
                    result.put("ms", ms);
                }
                connection = result.put("alive", ms >= 0 && tunnelStarted && TProxyService.TProxyIsRunning());
            } catch (Exception ignored) {}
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
            synchronized (KurdService.class) {
                closeRoute();
                endError = "@routeStopped";
                stopSelf();
            }
        });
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
        synchronized (KurdService.class) {
            if (instance == this && pending != null) {
                Attempt attempt = pending;
                pending = null;
                attempt.cancel(endError);
            }
        }
        WORKER.execute(() -> {
            synchronized (KurdService.class) {
                closeRoute();
                if (instance != this) return;
                instance = null;
                if (stopping != null) {
                    CompletableFuture<JSONObject> completed = stopping;
                    stopping = null;
                    completed.complete(new JSONObject());
                }
            }
        });
        super.onDestroy();
    }
}
