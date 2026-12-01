package ir.kurdvpn;

import android.content.Context;
import go.Seq;
import libv2ray.CoreCallbackHandler;
import libv2ray.CoreController;
import libv2ray.Libv2ray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

final class Engine {
    static final String HEALTH = "https://www.gstatic.com/generate_204";
    static final String BACKUP = "https://www.cloudflare.com/cdn-cgi/trace";
    static final String SPEED = "https://speed.cloudflare.com/__down?bytes=262144";
    private static boolean initialized;

    private Engine() {}

    static synchronized void init(Context context) {
        if (initialized) return;
        Seq.setContext(context.getApplicationContext());
        Libv2ray.initCoreEnv(context.getFilesDir().getAbsolutePath(), "");
        initialized = true;
    }

    private static int availablePort() throws IOException {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return listener.getLocalPort();
        }
    }

    private static CoreController newCore() {
        return Libv2ray.newCoreController(new CoreCallbackHandler() {
            @Override public long onEmitStatus(long status, String message) { return 0; }
            @Override public long startup() { return 0; }
            @Override public long shutdown() { return 0; }
        });
    }

    static JSONObject test(JSONObject payload) throws Exception {
        JSONObject node = payload.getJSONObject("node");
        boolean speed = payload.optBoolean("speed");
        try (Route temporary = new Route(node, 0, false)) {
            long start = System.nanoTime();
            if (speed) {
                transfer(new URL(SPEED), temporary.httpPort, 200, 262144, 12000);
                double elapsed = (System.nanoTime() - start) / 1e9;
                return CoreConfig.object("ok", true, "mbps", Math.round(262144 * 8 / elapsed / 10_000.0) / 100.0);
            }
            return CoreConfig.object("ok", true, "ms", temporary.probe(
                payload.optBoolean("fallback"), payload.optBoolean("quick") ? 4000 : 6500));
        } catch (IllegalArgumentException exception) {
            return CoreConfig.object("ok", false, "invalid", true, "error", Messages.safeError(exception.getMessage(), "@invalidFormat"));
        } catch (Exception exception) {
            return CoreConfig.object("ok", false, "error", "@nodeTestFailed");
        }
    }

    static final class Route implements AutoCloseable {
        final CoreController controller;
        final int httpPort;
        final int socksPort;
        final String socksKey;
        Route(JSONObject node, int masterPort, boolean vpn) throws Exception {
            httpPort = availablePort();
            int candidate = vpn ? availablePort() : 0;
            while (candidate == httpPort) candidate = availablePort();
            socksPort = candidate;
            socksKey = vpn ? UUID.randomUUID().toString() : "";
            String config = CoreConfig.xray(node, masterPort, httpPort, socksPort, socksKey);
            controller = newCore();
            try {
                controller.startLoop(config, 0);
                if (!controller.getIsRunning()) throw new IOException("@xrayStart");
            } catch (Exception exception) {
                close();
                throw new IOException("@xrayStart");
            }
        }
        long probe(boolean fallback, int timeout) throws Exception {
            return probe(fallback, timeout, null);
        }
        long probe(boolean fallback, int timeout, Probe probe) throws Exception {
            long start = System.nanoTime();
            try {
                transfer(new URL(HEALTH), httpPort, 204, 0, timeout, probe);
            } catch (IOException exception) {
                if (probe != null) probe.check();
                if (!fallback) throw exception;
                start = System.nanoTime();
                transfer(new URL(BACKUP), httpPort, 200, -1, timeout, probe);
            }
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }
        @Override public void close() {
            try { controller.stopLoop(); } catch (Exception ignored) {}
        }
    }

    static final class Probe {
        private boolean cancelled;
        private HttpURLConnection connection;

        synchronized void check() throws IOException {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new IOException("@connectCancelled");
        }

        synchronized void attach(HttpURLConnection current) throws IOException {
            check();
            connection = current;
        }

        synchronized void detach() { connection = null; }

        synchronized void cancel() {
            cancelled = true;
            HttpURLConnection current = connection;
            connection = null;
            if (current != null) {
                new Thread(() -> {
                    try { current.disconnect(); } catch (RuntimeException ignored) {}
                }, "KurdVPN-abort-probe").start();
            }
        }
    }

    static final class Master implements AutoCloseable {
        private File workspace;
        private Process process;
        private volatile String stage = "";
        final int port;
        Master(Context context, JSONObject profile, BooleanSupplier canceled) throws Exception {
            port = availablePort();
            try {
                workspace = Files.createTempDirectory(context.getCacheDir().toPath(), "master-").toFile();
                File conf = new File(workspace, "client.toml");
                File resolvers = new File(workspace, "resolvers.txt");
                Files.write(conf.toPath(), CoreConfig.master(profile, port).getBytes(StandardCharsets.UTF_8));
                Files.write(resolvers.toPath(), CoreConfig.resolvers(profile).getBytes(StandardCharsets.UTF_8));
                File core = new File(context.getApplicationInfo().nativeLibraryDir, "libmasterdnsvpn.so");
                process = new ProcessBuilder(core.getAbsolutePath(), "-config", conf.getAbsolutePath(),
                    "-resolvers", resolvers.getAbsolutePath()).directory(workspace).redirectErrorStream(true).start();
                new Thread(this::readStage, "KurdVPN-master-stage").start();
                waitUntilReady(canceled);
            } catch (Exception exception) {
                close();
                throw exception;
            }
        }
        private void readStage() {
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.contains("MTU tests failed:") || line.contains("No valid connections"))
                        stage = "@masterResolversFailed";
                    else if (line.contains("Session initialization failed:"))
                        stage = "@masterSessionFailed";
                }
            } catch (IOException ignored) {}
        }
        boolean alive() { return process != null && process.isAlive(); }
        private void waitUntilReady(BooleanSupplier canceled) throws Exception {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
            while (System.nanoTime() < until) {
                if (canceled.getAsBoolean()) throw new IOException("@routeStopped");
                if (!alive()) throw new IOException("@masterQuit");
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress("127.0.0.1", port), 200);
                    return;
                } catch (IOException ignored) {
                    Thread.sleep(100);
                }
            }
            throw new IOException(stage.isEmpty() ? "@masterTimeout" : stage);
        }
        @Override public void close() {
            if (process != null && process.isAlive()) {
                process.destroy();
                try {
                    if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) process.destroyForcibly();
                } catch (InterruptedException exception) {
                    process.destroyForcibly();
                    Thread.currentThread().interrupt();
                }
            }
            if (workspace != null) {
                File[] files = workspace.listFiles();
                if (files != null) for (File file : files) file.delete();
                workspace.delete();
            }
        }
    }

    private static void transfer(URL target, int port, int expected, int size, int timeout) throws IOException {
        transfer(target, port, expected, size, timeout, null);
    }

    private static void transfer(URL target, int port, int expected, int size, int timeout, Probe probe) throws IOException {
        Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port));
        HttpURLConnection connection = (HttpURLConnection) target.openConnection(proxy);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(timeout);
            connection.setReadTimeout(timeout);
            if (probe != null) probe.attach(connection);
            if (connection.getResponseCode() != expected) throw new IOException("@probeFailed");
            if (size > 0) {
                try (InputStream input = connection.getInputStream()) {
                    int total = 0, read;
                    byte[] data = new byte[8192];
                    while ((read = input.read(data)) != -1) {
                        total += read;
                        if (total > size) throw new IOException("@speedTooLarge");
                    }
                    if (total != size) throw new IOException("@speedIncomplete");
                }
            }
        } finally {
            if (probe != null) probe.detach();
            connection.disconnect();
        }
    }

    static String download(String value, boolean subscription, int proxyPort) throws Exception {
        URL target = new URL(value);
        Proxy proxy = proxyPort == 0 ? Proxy.NO_PROXY : new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", proxyPort));
        for (int attempt = 0; attempt < 4; attempt++) {
            if (!"https".equals(target.getProtocol()) || target.getUserInfo() != null || target.getHost().isEmpty()) {
                throw new IllegalArgumentException("@httpsRequired");
            }
            for (InetAddress ip : InetAddress.getAllByName(target.getHost())) {
                if (ip.isLoopbackAddress() || ip.isSiteLocalAddress() || ip.isLinkLocalAddress() || ip.isAnyLocalAddress()) {
                    throw new IllegalArgumentException("@publicSource");
                }
            }
            HttpURLConnection connection = (HttpURLConnection) target.openConnection(proxy);
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(12000);
                if (subscription) connection.setRequestProperty("User-Agent", "v2rayNG/2.4.3");
                int code = connection.getResponseCode();
                if (subscription && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("@redirectInvalid");
                    target = new URL(target, location);
                    continue;
                }
                if (code != 200) throw new IOException("@httpError:" + code);
                try (InputStream input = connection.getInputStream()) {
                    ByteArrayOutputStream data = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (data.size() + read > 3_000_000) throw new IOException("@fileTooLarge");
                        data.write(buffer, 0, read);
                    }
                    return new String(data.toByteArray(), StandardCharsets.UTF_8);
                }
            } finally { connection.disconnect(); }
        }
        throw new IOException("@tooManyRedirects");
    }
}
