package com.bg.avgspeed;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements SpeedMonitorService.TelemetryListener {

    private static final int REQ_PERMS = 200;

    private TextView statusText, sectionText, avgSpeedText;
    private TextView currSpeedVal, safeSpeedVal, distVal, distLabel, alertText;
    private Button toggleBtn, simBtn, updateBtn;
    private WebView mapWebView;
    private boolean mapReady = false;
    private String pendingAction = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        SpeedMonitorService.setListener(this);
        if (SpeedMonitorService.lastUpdate != null) {
            onTelemetry(SpeedMonitorService.lastUpdate, SpeedMonitorService.isRunning);
        } else {
            updateButtons(SpeedMonitorService.isRunning);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        SpeedMonitorService.setListener(null);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0D1117"));
        root.setPadding(dp(14), dp(28), dp(14), dp(14));

        // Горна лента: Статус + бутон Обнови JSON
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        statusText = makeText("СПРЯНО", 12, "#94A3B8", true);
        statusText.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(statusText);

        updateBtn = new Button(this);
        updateBtn.setText("ОБНОВИ JSON");
        updateBtn.setTextColor(Color.WHITE);
        updateBtn.setTextSize(11);
        updateBtn.setTypeface(null, Typeface.BOLD);
        updateBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        setRoundedBg(updateBtn, "#334155");
        updateBtn.setOnClickListener(v -> showUpdateDialog());
        topBar.addView(updateBtn);
        root.addView(topBar);

        // Информация за активната или следващата отсечка
        sectionText = makeText("Натисни СТАРТ за GPS следене", 15, "#E2E8F0", true);
        sectionText.setPadding(0, dp(8), 0, dp(8));
        root.addView(sectionText);

        // Компактен ред: Средна скорост (вляво) + 3 карти (вдясно)
        LinearLayout hudRow = new LinearLayout(this);
        hudRow.setOrientation(LinearLayout.HORIZONTAL);
        hudRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout avgBox = new LinearLayout(this);
        avgBox.setOrientation(LinearLayout.VERTICAL);
        avgBox.setGravity(Gravity.CENTER);
        avgBox.setPadding(dp(10), dp(8), dp(10), dp(8));
        setRoundedBg(avgBox, "#161B22");
        LinearLayout.LayoutParams avgLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.25f);
        avgLp.setMargins(0, 0, dp(4), 0);
        avgBox.setLayoutParams(avgLp);

        avgSpeedText = makeText("--", 44, "#64748B", true);
        avgBox.addView(avgSpeedText);
        avgBox.addView(makeText("СРЕДНА КМ/Ч", 10, "#94A3B8", true));
        hudRow.addView(avgBox);

        currSpeedVal = makeText("0", 22, "#F8FAFC", true);
        safeSpeedVal = makeText("--", 22, "#38BDF8", true);
        distVal = makeText("--", 22, "#FBBF24", true);
        distLabel = makeText("ДО РАМКА", 10, "#94A3B8", true);

        hudRow.addView(makeMetricCard(makeText("ТЕКУЩА", 10, "#94A3B8", true), currSpeedVal));
        hudRow.addView(makeMetricCard(makeText("БЕЗОПАСНА", 10, "#94A3B8", true), safeSpeedVal));
        hudRow.addView(makeMetricCard(distLabel, distVal));
        root.addView(hudRow);

        // Лента за гласови/текстови известия
        alertText = makeText("Готово. Заредени отсечки: " +
                AverageSpeedEngine.loadFromJson(SectionRepository.loadSectionsJson(this)).size(),
                13, "#FBBF24", false);
        alertText.setPadding(0, dp(8), 0, dp(8));
        root.addView(alertText);

        // Вградена интерактивна карта (заема централното пространство)
        mapWebView = new WebView(this);
        LinearLayout.LayoutParams mapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        mapLp.setMargins(0, 0, 0, dp(10));
        mapWebView.setLayoutParams(mapLp);
        mapWebView.setBackgroundColor(Color.parseColor("#0D1117"));

        WebSettings ws = mapWebView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUserAgentString("BgAvgSpeedAndroidApp/1.0");
        mapWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                mapReady = true;
                pushSectionsToMap();
                if (SpeedMonitorService.lastUpdate != null) {
                    pushUserToMap(SpeedMonitorService.lastUpdate);
                }
            }
        });
        mapWebView.loadUrl("file:///android_asset/map.html");
        root.addView(mapWebView);

        // Долни бутони: СТАРТ/СТОП и СИМУЛАТОР
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        toggleBtn = makeButton("СТАРТ GPS", "#16A34A", 1.3f);
        toggleBtn.setOnClickListener(v -> {
            if (SpeedMonitorService.isRunning) {
                sendServiceAction(SpeedMonitorService.ACTION_STOP);
            } else {
                ensurePermissionsAndRun(SpeedMonitorService.ACTION_START);
            }
        });
        btnRow.addView(toggleBtn);

        simBtn = makeButton("СИМУЛАТОР", "#2563EB", 1f);
        LinearLayout.LayoutParams simLp = (LinearLayout.LayoutParams) simBtn.getLayoutParams();
        simLp.leftMargin = dp(8);
        simBtn.setLayoutParams(simLp);
        simBtn.setOnClickListener(v -> ensurePermissionsAndRun(SpeedMonitorService.ACTION_SIMULATE));
        btnRow.addView(simBtn);

        root.addView(btnRow);
        setContentView(root);
    }

    private void showUpdateDialog() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://raw.githubusercontent.com/.../sections.json");
        input.setText(SectionRepository.getSavedUrl(this));

        new AlertDialog.Builder(this)
                .setTitle("Обнови отсечките (sections.json)")
                .setMessage("Постави публичния Raw линк от GitHub или GitHub Gist:")
                .setView(input)
                .setPositiveButton("Свали и запази", (d, w) -> {
                    String url = input.getText().toString().trim();
                    alertText.setText("Сваляне на sections.json...");
                    SectionRepository.downloadAndSave(this, url, new SectionRepository.UpdateCallback() {
                        @Override
                        public void onSuccess(int count) {
                            alertText.setText("Успешно обновени: " + count + " отсечки.");
                            Toast.makeText(MainActivity.this, "Заредени " + count + " отсечки!", Toast.LENGTH_LONG).show();
                            pushSectionsToMap();
                            if (SpeedMonitorService.isRunning) {
                                sendServiceAction(SpeedMonitorService.ACTION_RELOAD_SECTIONS);
                            }
                        }

                        @Override
                        public void onError(String message) {
                            alertText.setText(message);
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                        }
                    });
                })
                .setNegativeButton("Отказ", null)
                .show();
    }

    private void pushSectionsToMap() {
        if (!mapReady) return;
        try {
            String raw = SectionRepository.loadSectionsJson(this);
            String cleanJson = new JSONArray(raw).toString();
            mapWebView.evaluateJavascript("window.setSections(" + cleanJson + ");", null);
        } catch (Exception ignored) {
        }
    }

    private void pushUserToMap(AverageSpeedEngine.TelemetryUpdate u) {
        if (!mapReady || (u.lat == 0 && u.lng == 0)) return;
        String js = String.format(Locale.US, "window.updateUser(%.6f, %.6f, %.1f, %s);",
                u.lat, u.lng, u.bearingDeg, u.isTracking ? "true" : "false");
        mapWebView.evaluateJavascript(js, null);
    }

    private void ensurePermissionsAndRun(String action) {
        List<String> missing = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!missing.isEmpty()) {
            pendingAction = action;
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        } else {
            sendServiceAction(action);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS && pendingAction != null) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                sendServiceAction(pendingAction);
            } else {
                alertText.setText("Нужен е достъп до GPS локация.");
            }
            pendingAction = null;
        }
    }

    private void sendServiceAction(String action) {
        Intent i = new Intent(this, SpeedMonitorService.class);
        i.setAction(action);
        if (SpeedMonitorService.ACTION_STOP.equals(action) ||
            SpeedMonitorService.ACTION_RELOAD_SECTIONS.equals(action)) {
            startService(i);
        } else {
            startForegroundService(i);
        }
    }

    @Override
    public void onTelemetry(AverageSpeedEngine.TelemetryUpdate u, boolean running) {
        updateButtons(running);
        statusText.setText(running ? "АКТИВНО (GPS + ЗАДЕН ФОН)" : "СПРЯНО");
        statusText.setTextColor(Color.parseColor(running ? "#22C55E" : "#94A3B8"));
        currSpeedVal.setText(String.format(Locale.US, "%.0f", u.currentSpeedKmh));

        if (u.isTracking) {
            sectionText.setText("В ОТСЕЧКА: " + u.sectionName + " (Лимит " + u.limitKmh + ")");
            avgSpeedText.setText(String.format(Locale.US, "%.0f", u.currentAvgKmh));
            boolean over = u.currentAvgKmh > u.limitKmh;
            avgSpeedText.setTextColor(Color.parseColor(over ? "#EF4444" : "#22C55E"));
            safeSpeedVal.setText(String.format(Locale.US, "%.0f", u.maxSafeSpeedKmh));
            distLabel.setText("ОСТАВАТ КМ");
            distVal.setText(String.format(Locale.US, "%.1f", u.remainingMeters / 1000.0));
        } else {
            avgSpeedText.setText("--");
            avgSpeedText.setTextColor(Color.parseColor("#64748B"));
            safeSpeedVal.setText("--");
            distLabel.setText("ДО РАМКА");
            if (u.nextGantryMeters >= 0) {
                sectionText.setText("Следваща: " + u.nextSectionName);
                distVal.setText(String.format(Locale.US, "%.1f", u.nextGantryMeters / 1000.0));
            } else {
                sectionText.setText(running ? "Няма рамка в радиус 50 км" : "Натисни СТАРТ за GPS следене");
                distVal.setText("--");
            }
        }

        if (u.alertMessage != null) {
            alertText.setText(u.alertMessage);
        }
        pushUserToMap(u);
    }

    private void updateButtons(boolean running) {
        toggleBtn.setText(running ? "СТОП" : "СТАРТ GPS");
        setRoundedBg(toggleBtn, running ? "#DC2626" : "#16A34A");
    }

    private LinearLayout makeMetricCard(TextView labelView, TextView valueView) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(4), dp(12), dp(4), dp(12));
        setRoundedBg(card, "#161B22");

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        card.setLayoutParams(lp);

        labelView.setPadding(0, 0, 0, dp(4));
        card.addView(labelView);
        card.addView(valueView);
        return card;
    }

    private TextView makeText(String text, int sp, String hex, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(Color.parseColor(hex));
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private Button makeButton(String text, String hex, float weight) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(12), dp(14), dp(12), dp(14));
        setRoundedBg(b, hex);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight));
        return b;
    }

    private void setRoundedBg(android.view.View v, String hex) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hex));
        gd.setCornerRadius(dp(12));
        v.setBackground(gd);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
