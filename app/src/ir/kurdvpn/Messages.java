package ir.kurdvpn;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

final class Messages {
    private static volatile JSONObject messages;

    private Messages() {}

    static void setLanguage(Context context, String language) {
        if (language.equals("ckb") || language.equals("fa") || language.equals("en")) {
            context.getSharedPreferences("kurdvpn-ui", Context.MODE_PRIVATE).edit()
                .putString("language", language).apply();
        }
    }

    private static synchronized JSONObject catalog(Context context) {
        if (messages != null) return messages;
        try (InputStream input = context.getAssets().open("strings.json");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int count; (count = input.read(buffer)) != -1;) bytes.write(buffer, 0, count);
            messages = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            return messages;
        } catch (Exception exception) {
            return new JSONObject();
        }
    }

    static String text(Context context, String key) {
        String language = context.getSharedPreferences("kurdvpn-ui", Context.MODE_PRIVATE)
            .getString("language", "ckb");
        int index = "en".equals(language) ? 2 : "fa".equals(language) ? 1 : 0;
        JSONArray values = catalog(context).optJSONArray(key);
        return values == null ? key : values.optString(index, key);
    }

    static String safeError(String value, String fallback) {
        return value != null && value.matches("@[a-zA-Z]+(?::[0-9]{3})?") ? value : fallback;
    }
}
