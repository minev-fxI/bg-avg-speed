package com.bg.avgspeed;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.tts.TextToSpeech;

import java.util.List;
import java.util.Locale;

public class SpeedMonitorService extends Service implements LocationListener {

    public static final String ACTION_START = "com.bg.avgspeed.START";
    public static final String ACTION_STOP = "com.bg.avgspeed.STOP";
    public static final String ACTION_SIMULATE = "com.bg.avgspeed.SIMULATE";
    public static final String ACTION_RELOAD_SECTIONS = "com.bg.avgspeed.RELOAD";

    private static final String CHANNEL_ID = "bg_avg_speed_channel";
    private static final int NOTIF_ID = 1001;

    public interface TelemetryListener {
        void onTelemetry(AverageSpeedEngine.TelemetryUpdate update, boolean running);
    }

    public static volatile boolean isRunning = false;
    public static volatile AverageSpeedEngine.TelemetryUpdate lastUpdate = null;
    private static TelemetryListener listener = null;

    public static void setListener(TelemetryListener l) {
        listener = l;
    }

    private LocationManager locationManager;
    private AverageSpeedEngine engine;
    private List<AverageSpeedEngine.Section> loadedSections;
    private TextToSpeech tts;
    private boolean ttsReady = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable simRunnable;
    private boolean isSimulating = false;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        loadedSections = AverageSpeedEngine.loadFromJson(SectionRepository.loadSectionsJson(this));
        engine = new AverageSpeedEngine(loadedSections);
        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int res = tts.setLanguage(new Locale("bg", "BG"));
                ttsReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED);
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null && intent.getAction() != null) ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            stopMonitoring();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_RELOAD_SECTIONS.equals(action)) {
            loadedSections = AverageSpeedEngine.loadFromJson(SectionRepository.loadSectionsJson(this));
            engine.reloadSections(loadedSections);
            if (!isRunning) {
                stopSelf();
            } else {
                updateNotification("Обновено: " + loadedSections.size() + " отсечки заредени");
            }
            return isRunning ? START_STICKY : START_NOT_STICKY;
        }

        Notification notif = buildNotification("Активно (" + loadedSections.size() + " отсечки заредени)");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } else {
            startForeground(NOTIF_ID, notif);
        }

        isRunning = true;
        engine.reset();

        if (ACTION_SIMULATE.equals(action)) {
            stopGpsUpdates();
            startSimulation();
        } else {
            stopSimulation();
            startGpsUpdates();
        }

        return START_STICKY;
    }

    private void startGpsUpdates() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            Location last = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (last == null) {
                last = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
            }
            if (last != null) {
                handleUpdate(engine.onGpsUpdate(
                        last.getLatitude(), last.getLongitude(), 0.0, 0.0, System.currentTimeMillis()));
            }
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this);
        } catch (Exception ignored) {
        }
    }

    private void stopGpsUpdates() {
        if (locationManager != null) {
            locationManager.removeUpdates(this);
        }
    }

    private void startSimulation() {
        stopSimulation();
        if (loadedSections == null || loadedSections.isEmpty()) return;

        isSimulating = true;
        final AverageSpeedEngine.Section s = loadedSections.get(0);
        final long startTime = System.currentTimeMillis();
        final int approachTicks = 4; // стартира ~1.4 км ПРЕДИ входната рамка
        final double rad = Math.toRadians(s.entryHeading);
        final double cosLat = Math.cos(Math.toRadians(s.startLat));
        final int[] tick = {0};
        final double[] progress = {0.0};

        simRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isSimulating) return;

                long simTimeMs = startTime + (tick[0] * 10000L);
                double lat, lng, speedKmh;

                if (tick[0] < approachTicks) {
                    speedKmh = 130.0;
                    double distBeforeStart = (approachTicks - tick[0]) * 360.0;
                    lat = s.startLat - (distBeforeStart * Math.cos(rad)) / 111320.0;
                    lng = s.startLng - (distBeforeStart * Math.sin(rad)) / (111320.0 * cosLat);
                } else {
                    int insideTick = tick[0] - approachTicks;
                    speedKmh = (insideTick < 6) ? 155.0 : 120.0;
                    if (insideTick > 0) {
                        double stepDist = (speedKmh / 3.6) * 10.0;
                        progress[0] = Math.min(1.0, progress[0] + (stepDist / s.officialLengthMeters));
                    }
                    lat = s.startLat + (s.endLat - s.startLat) * progress[0];
                    lng = s.startLng + (s.endLng - s.startLng) * progress[0];
                }

                AverageSpeedEngine.TelemetryUpdate upd = engine.onGpsUpdate(
                        lat, lng, speedKmh, s.entryHeading, simTimeMs);
                handleUpdate(upd);

                tick[0]++;
                if (progress[0] < 1.0 && tick[0] < 40) {
                    mainHandler.postDelayed(this, 1000L);
                } else {
                    isSimulating = false;
                }
            }
        };
        mainHandler.post(simRunnable);
    }

    private void stopSimulation() {
        isSimulating = false;
        if (simRunnable != null) {
            mainHandler.removeCallbacks(simRunnable);
        }
    }

    @Override
    public void onLocationChanged(Location loc) {
        if (isSimulating) return;
        if (loc.hasAccuracy() && loc.getAccuracy() > 35f) return;

        double speedKmh = loc.hasSpeed() ? loc.getSpeed() * 3.6 : 0.0;
        double bearing = loc.hasBearing() ? loc.getBearing() : 0.0;

        AverageSpeedEngine.TelemetryUpdate upd = engine.onGpsUpdate(
                loc.getLatitude(), loc.getLongitude(), speedKmh, bearing, loc.getTime());
        handleUpdate(upd);
    }

    private void handleUpdate(AverageSpeedEngine.TelemetryUpdate upd) {
        if (upd.alertMessage != null) {
            speak(upd.alertMessage);
        }
        String notifText;
        if (upd.isTracking) {
            notifText = String.format(Locale.US, "Средна: %.0f км/ч | Безопасна: %.0f | Остават %.1f км",
                    upd.currentAvgKmh, upd.maxSafeSpeedKmh, upd.remainingMeters / 1000.0);
        } else if (upd.nextGantryMeters >= 0) {
            notifText = String.format(Locale.US, "Следваща рамка след %.1f км | %.0f км/ч",
                    upd.nextGantryMeters / 1000.0, upd.currentSpeedKmh);
        } else {
            notifText = String.format(Locale.US, "Активно (%.0f км/ч) — няма близка рамка", upd.currentSpeedKmh);
        }

        updateNotification(notifText);
        notifyUi(upd);
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
    }

    private void notifyUi(AverageSpeedEngine.TelemetryUpdate upd) {
        lastUpdate = upd;
        mainHandler.post(() -> {
            if (listener != null) {
                listener.onTelemetry(upd, isRunning);
            }
        });
    }

    private void speak(String text) {
        if (ttsReady && tts != null) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "alert_" + System.currentTimeMillis());
        }
    }

    private void stopMonitoring() {
        stopSimulation();
        stopGpsUpdates();
        isRunning = false;
        lastUpdate = null;
        notifyUi(new AverageSpeedEngine.TelemetryUpdate(false, "", 0, 0, 0, 0, 0,
                "Замерването е спряно.", 0, 0, 0, "", -1));
    }

    @Override
    public void onDestroy() {
        stopMonitoring();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createNotificationChannel() {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Средна скорост (GPS)", NotificationManager.IMPORTANCE_LOW);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Средна Скорост BG")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
