package com.bg.avgspeed;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements SpeedMonitorService.TelemetryListener {

    private static final int REQ_PERMS = 200;

    private TextView statusText, sectionText, avgSpeedText, avgLabelText;
    private TextView currSpeedVal, safeSpeedVal, remainVal, alertText;
    private Button toggleBtn, simBtn;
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

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0D1117"));
        root.setPadding(dp(20), dp(40), dp(20), dp(24));
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        statusText = makeText("СПРЯНО", 13, "#94A3B8", true);
        root.addView(statusText);

        sectionText = makeText("Натисни СТАРТ за GPS следене", 18, "#E2E8F0", true);
        sectionText.setGravity(Gravity.CENTER);
        sectionText.setPadding(0, dp(12), 0, dp(24));
        root.addView(sectionText);

        avgSpeedText = makeText("--", 96, "#64748B", true);
        root.addView(avgSpeedText);

        avgLabelText = makeText("СРЕДНА СКОРОСТ (КМ/Ч)", 13, "#94A3B8", true);
        avgLabelText.setPadding(0, 0, 0, dp(32));
        root.addView(avgLabelText);

        // Ред с 3 карти: Текуща / Безопасна / Остават
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        currSpeedVal = makeText("0", 26, "#F8FAFC", true);
        safeSpeedVal = makeText("--", 26, "#38BDF8", true);
        remainVal = makeText("--", 26, "#F8FAFC", true);

        row.addView(makeMetricCard("ТЕКУЩА", currSpeedVal));
        row.addView(makeMetricCard("БЕЗОПАСНА", safeSpeedVal));
        row.addView(makeMetricCard("ОСТАВАТ КМ", remainVal));
        root.addView(row);

        alertText = makeText("", 15, "#FBBF24", false);
        alertText.setGravity(Gravity.CENTER);
        alertText.setPadding(0, dp(24), 0, dp(24));
        root.addView(alertText);

        // Spacer
        LinearLayout spacer = new LinearLayout(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(spacer);

        toggleBtn = makeButton("СТАРТ GPS НА ЗАДЕН ФОН", "#16A34A");
        toggleBtn.setOnClickListener(v -> {
            if (SpeedMonitorService.isRunning) {
                sendServiceAction(SpeedMonitorService.ACTION_STOP);
            } else {
                ensurePermissionsAndRun(SpeedMonitorService.ACTION_START);
            }
        });
        root.addView(toggleBtn);

        simBtn = makeButton("ТЕСТ СИМУЛАТОР (5 КМ)", "#2563EB");
        LinearLayout.LayoutParams simLp = (LinearLayout.LayoutParams) simBtn.getLayoutParams();
        simLp.topMargin = dp(12);
        simBtn.setLayoutParams(simLp);
        simBtn.setOnClickListener(v -> ensurePermissionsAndRun(SpeedMonitorService.ACTION_SIMULATE));
        root.addView(simBtn);

        setContentView(root);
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
                alertText.setText("Нужен е достъп до GPS локация, за да работи приложението.");
            }
            pendingAction = null;
        }
    }

    private void sendServiceAction(String action) {
        Intent i = new Intent(this, SpeedMonitorService.class);
        i.setAction(action);
        if (SpeedMonitorService.ACTION_STOP.equals(action)) {
            startService(i);
        } else {
            startForegroundService(i);
        }
    }

    @Override
    public void onTelemetry(AverageSpeedEngine.TelemetryUpdate u, boolean running) {
        updateButtons(running);
        statusText.setText(running ? "АКТИВНО (РАБОТИ И НА ЗАДЕН ФОН)" : "СПРЯНО");
        statusText.setTextColor(Color.parseColor(running ? "#22C55E" : "#94A3B8"));

        currSpeedVal.setText(String.format(Locale.US, "%.0f", u.currentSpeedKmh));

        if (u.isTracking) {
            sectionText.setText(u.sectionName + " (Лимит " + u.limitKmh + ")");
            avgSpeedText.setText(String.format(Locale.US, "%.0f", u.currentAvgKmh));
            boolean over = u.currentAvgKmh > u.limitKmh;
            avgSpeedText.setTextColor(Color.parseColor(over ? "#EF4444" : "#22C55E"));
            safeSpeedVal.setText(String.format(Locale.US, "%.0f", u.maxSafeSpeedKmh));
            remainVal.setText(String.format(Locale.US, "%.1f", u.remainingMeters / 1000.0));
        } else {
            sectionText.setText(running ? "Търсене на тол рамка..." : "Натисни СТАРТ за GPS следене");
            avgSpeedText.setText("--");
            avgSpeedText.setTextColor(Color.parseColor("#64748B"));
            safeSpeedVal.setText("--");
            remainVal.setText("--");
        }

        if (u.alertMessage != null) {
            alertText.setText(u.alertMessage);
        }
    }

    private void updateButtons(boolean running) {
        toggleBtn.setText(running ? "СТОП" : "СТАРТ GPS НА ЗАДЕН ФОН");
        setRoundedBg(toggleBtn, running ? "#DC2626" : "#16A34A");
    }

    private LinearLayout makeMetricCard(String label, TextView valueView) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(8), dp(14), dp(8), dp(14));
        setRoundedBg(card, "#161B22");

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        card.setLayoutParams(lp);

        TextView lbl = makeText(label, 11, "#94A3B8", true);
        lbl.setPadding(0, 0, 0, dp(4));
        card.addView(lbl);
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

    private Button makeButton(String text, String hex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(16), dp(16), dp(16), dp(16));
        setRoundedBg(b, hex);
        b.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private void setRoundedBg(android.view.View v, String hex) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hex));
        gd.setCornerRadius(dp(14));
        v.setBackground(gd);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
