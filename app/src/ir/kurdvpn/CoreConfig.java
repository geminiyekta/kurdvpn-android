package ir.kurdvpn;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.InetAddress;
import java.util.Arrays;

final class CoreConfig {
    private CoreConfig() {}

    static JSONObject object(Object... fields) throws Exception {
        JSONObject result = new JSONObject();
        for (int i = 0; i < fields.length; i += 2) result.put((String) fields[i], fields[i + 1]);
        return result;
    }

    static JSONArray array(Object... values) {
        JSONArray result = new JSONArray();
        for (Object value : values) result.put(value);
        return result;
    }

    private static String option(JSONObject data, String key, String fallback) {
        String value = data.optString(key, "");
        return value.isEmpty() ? fallback : value;
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }

    private static int port(int port) {
        require(port > 0 && port <= 65535, "پورت معتبر نیست.");
        return port;
    }

    private static String endpoint(String host, boolean chain) throws Exception {
        require(host.matches("[a-zA-Z0-9.:-]{1,253}"), "آدرس سرور معتبر نیست.");
        if (chain && !host.contains(":") && !host.matches("[0-9.]+")) return host;
        try {
            for (InetAddress ip : InetAddress.getAllByName(host)) {
                if (ip.isAnyLocalAddress() || ip.isLinkLocalAddress() || ip.isLoopbackAddress()
                        || ip.isSiteLocalAddress() || ip.isMulticastAddress()) continue;
                byte[] octets = ip.getAddress();
                if (octets.length == 16 && ((octets[0] & 0xfe) == 0xfc)) continue;
                if (octets.length == 4 && ((octets[0] & 255) == 0 || (octets[0] & 255) >= 224
                        || ((octets[0] & 255) == 100 && (octets[1] & 192) == 64))) continue;
                return ip.getHostAddress();
            }
        } catch (java.net.UnknownHostException e) {
            throw new java.io.IOException("دامنهٔ سرور V2Ray پاسخ نداد.");
        }
        throw new IllegalArgumentException("آدرس سرور V2Ray باید عمومی باشد.");
    }

    private static JSONObject outbound(JSONObject node, int masterPort) throws Exception {
        String scheme = node.getString("protocol");
        String host = node.getString("address");
        String secret = node.getString("secret");
        require(!secret.isEmpty() && secret.length() <= 4096, "کلید کانفیگ معتبر نیست.");
        JSONObject server = object("address", endpoint(host, masterPort != 0), "port", port(node.getInt("port")));
        JSONObject settings;
        if ("vless".equals(scheme) || "vmess".equals(scheme)) {
            require(secret.matches("[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}"), "UUID معتبر نیست.");
            JSONObject user = object("id", secret);
            if ("vless".equals(scheme)) {
                String flow = node.optString("flow");
                require(flow.isEmpty() || flow.equals("xtls-rprx-vision"), "Flow پشتیبانی نمی‌شود.");
                user.put("encryption", "none").put("flow", flow);
            } else {
                require(node.optInt("alterId", 0) == 0, "VMess باید از AEAD استفاده کند.");
                user.put("alterId", 0).put("security", option(node, "cipher", "auto"));
            }
            settings = object("vnext", array(server.put("users", array(user))));
        } else {
            server.put("password", secret);
            if ("ss".equals(scheme)) {
                scheme = "shadowsocks";
                String method = node.getString("method");
                require(Arrays.asList("aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305",
                    "xchacha20-ietf-poly1305", "2022-blake3-aes-128-gcm", "2022-blake3-aes-256-gcm",
                    "2022-blake3-chacha20-poly1305").contains(method), "رمز Shadowsocks پشتیبانی نمی‌شود.");
                server.put("method", method);
            } else {
                require("trojan".equals(scheme), "پروتکل پشتیبانی نمی‌شود.");
            }
            settings = object("servers", array(server));
        }
        String transport = node.getString("transport");
        String security = node.getString("security");
        require(Arrays.asList("tcp", "ws", "grpc", "httpupgrade", "xhttp").contains(transport)
                && Arrays.asList("none", "tls", "reality").contains(security), "نوع انتقال یا امنیت پشتیبانی نمی‌شود.");
        JSONObject stream = object("network", "tcp".equals(transport) ? "raw" : transport, "security", security);
        String name = option(node, "sni", host);
        if ("tls".equals(security)) {
            JSONObject tls = object("serverName", name, "allowInsecure", false);
            if (!node.optString("fp").isEmpty()) tls.put("fingerprint", node.optString("fp"));
            if (!node.optString("alpn").isEmpty()) tls.put("alpn", new JSONArray(Arrays.asList(node.optString("alpn").split(","))));
            stream.put("tlsSettings", tls);
        } else if ("reality".equals(security)) {
            require(!node.optString("pbk").isEmpty(), "کلید عمومی REALITY لازم است.");
            stream.put("realitySettings", object("serverName", name, "password", node.getString("pbk"),
                "fingerprint", option(node, "fp", "chrome"), "shortId", node.optString("sid"), "spiderX", node.optString("spx")));
        }
        if ("grpc".equals(transport)) {
            stream.put("grpcSettings", object("serviceName", node.optString("serviceName")));
        } else if (!"tcp".equals(transport)) {
            JSONObject transportSettings = object("host", option(node, "host", host), "path", option(node, "path", "/"));
            if ("xhttp".equals(transport)) transportSettings.put("mode", option(node, "mode", "auto"));
            stream.put(transport + "Settings", transportSettings);
        }
        if (masterPort != 0) stream.put("sockopt", object("dialerProxy", "master"));
        return object("tag", "v2ray", "protocol", scheme, "settings", settings, "streamSettings", stream);
    }

    static String xray(JSONObject node, int masterPort, int httpPort, int socksPort, String socksKey) throws Exception {
        JSONArray outbounds = array();
        if (node != null) outbounds.put(outbound(node, masterPort));
        if (masterPort != 0) outbounds.put(object("tag", "master", "protocol", "socks",
                "settings", object("servers", array(object("address", "127.0.0.1", "port", masterPort)))));
        require(outbounds.length() > 0, "مسیر اتصال انتخاب نشده است.");
        JSONArray inbounds = array(object("tag", "probe", "listen", "127.0.0.1", "port", httpPort, "protocol", "http"));
        JSONObject config = object("log", object("loglevel", "none"), "inbounds", inbounds, "outbounds", outbounds);
        if (socksPort != 0) {
            inbounds.put(object("tag", "tun", "listen", "127.0.0.1", "port", socksPort, "protocol", "socks",
                "settings", object("auth", "password", "accounts", array(object("user", "kurdvpn", "pass", socksKey)), "udp", true)));
            outbounds.put(object("tag", "dns", "protocol", "dns"));
            config.put("dns", object("servers", array("https://1.1.1.1/dns-query", "https://8.8.8.8/dns-query"), "queryStrategy", "UseIP"));
            config.put("routing", object("rules", array(
                object("type", "field", "inboundTag", array("tun"), "port", "53", "network", "tcp,udp", "outboundTag", "dns"))));
        }
        return config.toString();
    }

    private static String quote(String value) {
        require(value.length() <= 1024 && value.chars().noneMatch(c -> c < 32 || c == 127), "مقدار پروفایل معتبر نیست.");
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    static String master(JSONObject profile, int listen) throws Exception {
        JSONArray domains = profile.getJSONArray("domains");
        require(domains.length() >= 1 && domains.length() <= 8, "دامنهٔ تونل را وارد کنید.");
        JSONArray names = array();
        for (int i = 0; i < domains.length(); i++) {
            String name = domains.getString(i);
            require(name.matches("(?i)[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?") && name.contains("."), "دامنهٔ تونل معتبر نیست.");
            names.put(name);
        }
        int encryption = profile.getInt("encryption");
        String key = profile.optString("key").trim();
        require(encryption >= 0 && encryption <= 5 && (encryption == 0 || !key.isEmpty()), "کلید یا رمزگذاری معتبر نیست.");
        return "DOMAINS = " + names + "\nDATA_ENCRYPTION_METHOD = " + encryption + "\nENCRYPTION_KEY = " + quote(key)
            + "\nPROTOCOL_TYPE = \"SOCKS5\"\nLISTEN_IP = \"127.0.0.1\"\nLISTEN_PORT = " + port(listen)
            + "\nLOCAL_DNS_ENABLED = false\nLOCAL_DNS_CACHE_PERSIST_TO_FILE = false\nAUTO_SAVE_RANKED_RESOLVERS = false"
            + "\nINTERACTIVE_STATS_ENABLED = false\nRECHECK_INACTIVE_SERVERS_ENABLED = true\n";
    }

    static String resolvers(JSONObject profile) throws Exception {
        JSONArray values = profile.getJSONArray("resolvers");
        require(values.length() >= 1 && values.length() <= 128, "بین ۱ تا ۱۲۸ resolver لازم است.");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < values.length(); i++) {
            String value = values.getString(i);
            require(value.matches("[0-9a-fA-F.\\[\\]:/]{1,100}"), "آدرس resolver معتبر نیست.");
            if (value.contains("/")) {
                String[] parts = value.split("/", 2);
                String prefix = parts[1].replaceFirst("^([0-9]+).*$", "$1");
                int bits = parts[0].contains(":") ? 128 : 32;
                int length = Integer.parseInt(prefix);
                require(length >= bits - 8 && length <= bits, "بازهٔ resolver حداکثر ۲۵۶ آدرس است.");
            }
            text.append(value).append('\n');
        }
        return text.toString();
    }
}
