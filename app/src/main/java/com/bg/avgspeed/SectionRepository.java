package com.bg.avgspeed;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class SectionRepository {

    private static final String PREFS = "bg_avg_speed_prefs";
    private static final String KEY_URL = "sections_url";
    private static final String LOCAL_FILE = "sections.json";

    public interface UpdateCallback {
        void onSuccess(int count);
        void onError(String message);
    }

    public static String getSavedUrl(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return sp.getString(KEY_URL, "");
    }

    public static void saveUrl(Context ctx, String url) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_URL, url.trim())
                .apply();
    }

    public static String loadSectionsJson(Context ctx) {
        File local = new File(ctx.getFilesDir(), LOCAL_FILE);
        if (local.exists() && local.length() > 2) {
            try (FileInputStream fis = new FileInputStream(local)) {
                return readStream(fis);
            } catch (Exception ignored) {
            }
        }
        try (InputStream is = ctx.getAssets().open(LOCAL_FILE)) {
            return readStream(is);
        } catch (Exception ignored) {
        }
        return "[]";
    }

    public static void downloadAndSave(Context ctx, String rawUrl, UpdateCallback cb) {
        final String cleanUrl = rawUrl.trim();
        final Handler main = new Handler(Looper.getMainLooper());

        if (!cleanUrl.startsWith("https://") && !cleanUrl.startsWith("http://")) {
            main.post(() -> cb.onError("Линкът трябва да започва с https://"));
            return;
        }

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(cleanUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestMethod("GET");

                int code = conn.getResponseCode();
                if (code != 200) {
                    main.post(() -> cb.onError("Грешка при сваляне (HTTP " + code + "). Провери дали линкът е публичен Raw линк."));
                    return;
                }

                String body = readStream(conn.getInputStream());
                JSONArray check = new JSONArray(body); // валидация на JSON
                List<AverageSpeedEngine.Section> parsed = AverageSpeedEngine.loadFromJson(check.toString());
                if (parsed.isEmpty()) {
                    main.post(() -> cb.onError("Файлът не съдържа валидни отсечки."));
                    return;
                }

                File local = new File(ctx.getFilesDir(), LOCAL_FILE);
                try (FileOutputStream fos = new FileOutputStream(local)) {
                    fos.write(check.toString().getBytes(StandardCharsets.UTF_8));
                }
                saveUrl(ctx, cleanUrl);

                main.post(() -> cb.onSuccess(parsed.size()));
            } catch (Exception e) {
                main.post(() -> cb.onError("Неуспешно обновяване: " + e.getMessage()));
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private static String readStream(InputStream is) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }
}
