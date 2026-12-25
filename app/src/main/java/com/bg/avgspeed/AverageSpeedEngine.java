package com.bg.avgspeed;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class AverageSpeedEngine {

    public static class Section {
        public final String id;
        public final String name;
        public final double startLat, startLng;
        public final double endLat, endLng;
        public final double entryHeading;
        public final double officialLengthMeters;
        public final int limitKmh;

        public Section(String id, String name, double startLat, double startLng,
                       double endLat, double endLng, double entryHeading,
                       double officialLengthMeters, int limitKmh) {
            this.id = id;
            this.name = name;
            this.startLat = startLat;
            this.startLng = startLng;
            this.endLat = endLat;
            this.endLng = endLng;
            this.entryHeading = entryHeading;
            this.officialLengthMeters = officialLengthMeters;
            this.limitKmh = limitKmh;
        }
    }

    public static class TelemetryUpdate {
        public final boolean isTracking;
        public final String sectionName;
        public final double currentSpeedKmh;
        public final double currentAvgKmh;
        public final double maxSafeSpeedKmh;
        public final double remainingMeters;
        public final int limitKmh;
        public final String alertMessage;
        public final double lat;
        public final double lng;
        public final double bearingDeg;
        public final String nextSectionName;
        public final double nextGantryMeters; // -1 ако няма близка рамка

        public TelemetryUpdate(boolean isTracking, String sectionName, double currentSpeedKmh,
                               double currentAvgKmh, double maxSafeSpeedKmh,
                               double remainingMeters, int limitKmh, String alertMessage,
                               double lat, double lng, double bearingDeg,
                               String nextSectionName, double nextGantryMeters) {
            this.isTracking = isTracking;
            this.sectionName = sectionName;
            this.currentSpeedKmh = currentSpeedKmh;
            this.currentAvgKmh = currentAvgKmh;
            this.maxSafeSpeedKmh = maxSafeSpeedKmh;
            this.remainingMeters = remainingMeters;
            this.limitKmh = limitKmh;
            this.alertMessage = alertMessage;
            this.lat = lat;
            this.lng = lng;
            this.bearingDeg = bearingDeg;
            this.nextSectionName = nextSectionName;
            this.nextGantryMeters = nextGantryMeters;
        }
    }

    private static final double TRIGGER_RADIUS_METERS = 65.0;
    private static final double HEADING_TOLERANCE_DEG = 45.0;
    private static final double MIN_TRIGGER_SPEED_KMH = 20.0;
    private static final double OFF_ROUTE_CANCEL_METERS = 1500.0;
    private static final double MAX_UPCOMING_RANGE_METERS = 50000.0;
    private static final double PRE_WARN_DISTANCE_METERS = 1000.0;
    private static final long OVERSPEED_ALERT_COOLDOWN_MS = 15000L;

    private List<Section> sections;
    private Section activeSection = null;
    private long entryTimestampMs = 0;
    private long lastTimestampMs = 0;
    private long lastOverspeedAlertMs = 0;
    private double lastLat = 0, lastLng = 0;
    private double distanceCoveredMeters = 0;
    private double minDistanceToEndMeters = Double.MAX_VALUE;
    private String lastWarnedSectionId = "";

    public AverageSpeedEngine(List<Section> sections) {
        this.sections = new ArrayList<>(sections);
    }

    public synchronized void reloadSections(List<Section> newSections) {
        this.sections = new ArrayList<>(newSections);
        reset();
    }

    public static List<Section> loadFromJson(String jsonText) {
        List<Section> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(jsonText);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                list.add(new Section(
                        o.getString("id"),
                        o.getString("name"),
                        o.getDouble("startLat"),
                        o.getDouble("startLng"),
                        o.getDouble("endLat"),
                        o.getDouble("endLng"),
                        o.getDouble("entryHeading"),
                        o.getDouble("officialLengthMeters"),
                        o.getInt("limitKmh")
                ));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public synchronized void reset() {
        activeSection = null;
        entryTimestampMs = 0;
        lastTimestampMs = 0;
        lastOverspeedAlertMs = 0;
        distanceCoveredMeters = 0;
        minDistanceToEndMeters = Double.MAX_VALUE;
        lastWarnedSectionId = "";
    }

    public synchronized TelemetryUpdate onGpsUpdate(double lat, double lng, double speedKmh,
                                                    double bearingDeg, long timestampMs) {
        if (activeSection == null) {
            if (speedKmh >= MIN_TRIGGER_SPEED_KMH) {
                for (Section s : sections) {
                    double distToStart = haversineMeters(lat, lng, s.startLat, s.startLng);
                    if (distToStart <= TRIGGER_RADIUS_METERS &&
                        angleDiff(bearingDeg, s.entryHeading) <= HEADING_TOLERANCE_DEG) {

                        activeSection = s;
                        entryTimestampMs = timestampMs;
                        lastTimestampMs = timestampMs;
                        lastOverspeedAlertMs = 0;
                        lastLat = lat;
                        lastLng = lng;
                        distanceCoveredMeters = 0;
                        minDistanceToEndMeters = haversineMeters(lat, lng, s.endLat, s.endLng);
                        lastWarnedSectionId = s.id;

                        return new TelemetryUpdate(true, s.name, speedKmh, speedKmh, s.limitKmh,
                                s.officialLengthMeters, s.limitKmh,
                                "Влязохте в отсечка. Лимит " + s.limitKmh + " километра в час.",
                                lat, lng, bearingDeg, "", -1);
                    }
                }
            }
            return buildIdleWithNearest(lat, lng, speedKmh, bearingDeg, null);
        }

        double stepMeters = haversineMeters(lastLat, lastLng, lat, lng);
        double dtSec = Math.max(0.5, (timestampMs - lastTimestampMs) / 1000.0);
        if (stepMeters / dtSec < 100.0) {
            distanceCoveredMeters += stepMeters;
        }
        lastLat = lat;
        lastLng = lng;
        lastTimestampMs = timestampMs;

        double elapsedSec = (timestampMs - entryTimestampMs) / 1000.0;
        double distToEnd = haversineMeters(lat, lng, activeSection.endLat, activeSection.endLng);

        if (distToEnd <= TRIGGER_RADIUS_METERS && elapsedSec > 10.0) {
            double finalAvg = (activeSection.officialLengthMeters / elapsedSec) * 3.6;
            String msg = String.format(Locale.US,
                    "Край на отсечката. Средна скорост %.1f км/ч.", finalAvg);
            activeSection = null;
            return buildIdleWithNearest(lat, lng, speedKmh, bearingDeg, msg);
        }

        if (distToEnd < minDistanceToEndMeters) {
            minDistanceToEndMeters = distToEnd;
        } else if (distToEnd - minDistanceToEndMeters > OFF_ROUTE_CANCEL_METERS) {
            activeSection = null;
            return buildIdleWithNearest(lat, lng, speedKmh, bearingDeg,
                    "Излязохте от маршрута. Замерването е спряно.");
        }

        double remainingMeters = Math.max(0.0, activeSection.officialLengthMeters - distanceCoveredMeters);
        double currentAvgKmh = (elapsedSec > 2.0)
                ? (distanceCoveredMeters / elapsedSec) * 3.6
                : speedKmh;

        double minLegalTimeSec = activeSection.officialLengthMeters / (activeSection.limitKmh / 3.6);
        double remainingTimeBudgetSec = minLegalTimeSec - elapsedSec;

        double maxSafeSpeedKmh;
        if (remainingTimeBudgetSec <= 1.0) {
            maxSafeSpeedKmh = activeSection.limitKmh;
        } else {
            double calculated = (remainingMeters / remainingTimeBudgetSec) * 3.6;
            maxSafeSpeedKmh = Math.min(calculated, activeSection.limitKmh);
        }

        String alert = null;
        if (elapsedSec > 8.0 && currentAvgKmh > activeSection.limitKmh + 1.0
                && (timestampMs - lastOverspeedAlertMs) >= OVERSPEED_ALERT_COOLDOWN_MS) {
            lastOverspeedAlertMs = timestampMs;
            alert = String.format(Locale.US,
                    "Намалете. Средната скорост е %.0f. Безопасна до края %.0f.",
                    currentAvgKmh, maxSafeSpeedKmh);
        }

        return new TelemetryUpdate(true, activeSection.name, speedKmh, currentAvgKmh,
                maxSafeSpeedKmh, remainingMeters, activeSection.limitKmh, alert,
                lat, lng, bearingDeg, "", -1);
    }

    private TelemetryUpdate buildIdleWithNearest(double lat, double lng, double speedKmh,
                                                 double bearingDeg, String explicitAlert) {
        Section bestAhead = null;
        double bestAheadDist = Double.MAX_VALUE;
        Section bestAny = null;
        double bestAnyDist = Double.MAX_VALUE;

        if (lat != 0 || lng != 0) {
            for (Section s : sections) {
                double dist = haversineMeters(lat, lng, s.startLat, s.startLng);
                if (dist > MAX_UPCOMING_RANGE_METERS) continue;

                if (dist < bestAnyDist) {
                    bestAnyDist = dist;
                    bestAny = s;
                }

                if (speedKmh >= 15.0) {
                    double bearingToGantry = calcBearing(lat, lng, s.startLat, s.startLng);
                    if (angleDiff(bearingDeg, s.entryHeading) <= 60.0 &&
                        angleDiff(bearingDeg, bearingToGantry) <= 75.0 &&
                        dist < bestAheadDist) {
                        bestAheadDist = dist;
                        bestAhead = s;
                    }
                }
            }
        }

        Section chosen = (bestAhead != null) ? bestAhead : bestAny;
        double chosenDist = (bestAhead != null) ? bestAheadDist : (bestAny != null ? bestAnyDist : -1);
        String chosenName = (chosen != null) ? chosen.name : "";

        String alert = explicitAlert;
        if (alert == null && bestAhead != null && bestAheadDist <= PRE_WARN_DISTANCE_METERS
                && bestAheadDist > TRIGGER_RADIUS_METERS
                && !bestAhead.id.equals(lastWarnedSectionId)) {
            lastWarnedSectionId = bestAhead.id;
            alert = "След по-малко от километър започва отсечка за средна скорост. Лимит " + bestAhead.limitKmh;
        }

        return new TelemetryUpdate(false, "", speedKmh, 0, 0, 0, 0, alert,
                lat, lng, bearingDeg, chosenName, chosenDist);
    }

    public static double calcBearing(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0;
    }

    public static double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        final double R = 6371000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    public static double angleDiff(double a, double b) {
        double diff = Math.abs(a - b) % 360.0;
        return diff > 180.0 ? 360.0 - diff : diff;
    }
}
