package ir.kurdvpn;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String ASSET_ORIGIN = "https://appassets.androidplatform.net";
    private static final ExecutorService TASKS = Executors.newFixedThreadPool(4);
    private WebView browser;
    private Pending permission;
    private int permissionCode = 1024;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(14, 18, 33));
        getWindow().setNavigationBarColor(Color.rgb(14, 18, 33));
        browser = new WebView(this);
        browser.setBackgroundColor(Color.rgb(14, 18, 33));
        if (Build.VERSION.SDK_INT >= 30) {
            browser.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        browser.getSettings().setJavaScriptEnabled(true);
        browser.getSettings().setDomStorageEnabled(true);
        browser.getSettings().setAllowFileAccess(false);
        browser.getSettings().setAllowContentAccess(false);
        browser.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        browser.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        browser.addJavascriptInterface(new NativeBridge(), "NativeKurd");
        browser.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                if (!url.startsWith(ASSET_ORIGIN + "/")) { result.cancel(); return true; }
                new android.app.AlertDialog.Builder(MainActivity.this)
                    .setMessage(message).setPositiveButton(Messages.text(MainActivity.this, "confirm"), (dialog, which) -> result.confirm())
                    .setNegativeButton(Messages.text(MainActivity.this, "cancel"), (dialog, which) -> result.cancel())
                    .setOnCancelListener(dialog -> result.cancel()).show();
                return true;
            }
        });
        browser.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                return !local(uri) || !("/popup.html".equals(uri.getPath()) || "/dashboard.html".equals(uri.getPath()));
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String path = uri.getPath();
                if (local(uri) && path != null && path.matches("/(?:icons/)?[a-zA-Z0-9._-]+")
                    && !path.contains("..")) {
                    try {
                        InputStream asset = getAssets().open(path.substring(1));
                        String type = path.endsWith(".html") ? "text/html" : path.endsWith(".css") ? "text/css"
                            : path.endsWith(".png") ? "image/png" : path.endsWith(".json") ? "application/json" : "text/javascript";
                        return new WebResourceResponse(type, "UTF-8", asset);
                    } catch (IOException ignored) {}
                }
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            }
        });
        setContentView(browser);
        browser.loadUrl(ASSET_ORIGIN + "/popup.html");
    }

    private boolean local(Uri uri) {
        return "https".equals(uri.getScheme()) && "appassets.androidplatform.net".equals(uri.getHost()) &&
            uri.getPort() == -1 && uri.getUserInfo() == null;
    }

    private static final class Pending {
        final String id;
        final JSONObject request;
        Pending(String id, JSONObject request) { this.id = id; this.request = request; }
    }

    private void connect(Pending action) {
        if (permission != null) { fail(action.id, "@permissionPending"); return; }
        Intent prompt = VpnService.prepare(this);
        if (prompt != null) {
            permission = action;
            permissionCode = permissionCode == 32000 ? 1024 : permissionCode + 1;
            startActivityForResult(prompt, permissionCode);
        } else startConnection(action);
    }

    private void startConnection(Pending action) {
        KurdService.connect(this, action.request).whenComplete((result, error) -> {
            if (error == null) respond(action.id, result.toString(), false);
            else fail(action.id, error.getMessage());
        });
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == permissionCode && permission != null) {
            Pending action = permission;
            permission = null;
            if (resultCode == RESULT_OK) startConnection(action);
            else fail(action.id, "@vpnDenied");
        }
    }

    @Override public void onBackPressed() {
        if (browser != null && browser.canGoBack()) browser.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (browser != null) {
            browser.removeJavascriptInterface("NativeKurd");
            browser.destroy();
            browser = null;
        }
        super.onDestroy();
    }

    private void fail(String id, String error) {
        respond(id, Messages.safeError(error, "@operationFailed"), true);
    }

    private void respond(String id, String data, boolean error) {
        runOnUiThread(() -> {
            if (browser == null || isDestroyed()) return;
            if (data.isEmpty()) {
                browser.evaluateJavascript("window.KurdNative?.receive(" + JSONObject.quote(id) + ",\"\",true," + error + ")", null);
                return;
            }
            for (int start = 0; start < data.length();) {
                int end = Math.min(start + 24_000, data.length());
                if (end < data.length() && Character.isHighSurrogate(data.charAt(end - 1))) end--;
                String chunk = JSONObject.quote(data.substring(start, end)).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
                browser.evaluateJavascript("window.KurdNative?.receive(" + JSONObject.quote(id) + "," + chunk + "," +
                    (end == data.length()) + "," + error + ")", null);
                start = end;
            }
        });
    }

    private final class NativeBridge {
        @JavascriptInterface public void invoke(String id, String operation, String payload) {
            if (id == null || !id.matches("[0-9a-f-]{36}")) return;
            if (payload == null || payload.length() > 65_536) { fail(id, "@requestTooLarge"); return; }
            JSONObject request;
            try { request = new JSONObject(payload); }
            catch (Exception exception) { fail(id, "@invalidRequest"); return; }
            if ("language".equals(operation)) {
                Messages.setLanguage(MainActivity.this, request.optString("language"));
                KurdService.updateNotificationLanguage();
                respond(id, "{}", false);
                return;
            }
            if ("/connect".equals(operation)) {
                runOnUiThread(() -> connect(new Pending(id, request)));
                return;
            }
            if ("/cancel".equals(operation)) {
                runOnUiThread(() -> {
                    String attempt = request.optString("attemptId");
                    if (permission != null && attempt.equals(permission.request.optString("attemptId"))) {
                        Pending previous = permission;
                        permission = null;
                        fail(previous.id, "@connectCancelled");
                    }
                    KurdService.cancelConnection(attempt);
                    respond(id, "{}", false);
                });
                return;
            }
            if ("/disconnect".equals(operation)) {
                KurdService.disconnect().whenComplete((result, error) -> {
                    if (error == null) respond(id, result.toString(), false);
                    else fail(id, "@disconnectFailed");
                });
                return;
            }
            if ("/status".equals(operation)) {
                try { respond(id, KurdService.status().toString(), false); }
                catch (Exception exception) { fail(id, "@coreFailed"); }
                return;
            }
            TASKS.execute(() -> {
                try {
                    switch (operation) {
                        case "/test":
                            Engine.init(getApplicationContext());
                            respond(id, Engine.test(request).toString(), false);
                            break;
                        case "fetch":
                            String value = request.getString("url");
                            if (value.length() > 4096) throw new IllegalArgumentException("@badUrl");
                            respond(id, JSONObject.quote(Engine.download(value, request.optBoolean("subscription"),
                                KurdService.proxyPort())), false);
                            break;
                        default:
                            fail(id, "@unknownAction");
                    }
                } catch (SocketTimeoutException exception) {
                    fail(id, "@readTimeout");
                } catch (UnknownHostException exception) {
                    fail(id, "@sourceDns");
                } catch (IllegalArgumentException exception) {
                    fail(id, exception.getMessage());
                } catch (IOException exception) {
                    fail(id, Messages.safeError(exception.getMessage(), "@networkFailed"));
                } catch (Exception | LinkageError exception) {
                    fail(id, "@coreFailed");
                }
            });
        }
    }
}
