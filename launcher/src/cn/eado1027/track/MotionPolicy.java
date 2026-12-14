package cn.eado1027.track;

/** GPS motion debounce; parking alone never ends a trip. Power-down is handled by the service. */
public final class MotionPolicy {
    public enum Action { NONE, START, RECORD, STOP, IGNORE }

    private static final long LOST_FIX_MS = 16 * 60_000L;
    private static final long START_WINDOW_MS = 35_000L;
    private static final long MAX_BASELINE_MS = 65_000L;
    private static final long MIN_INTERVAL_MS = 900L;
    private static final double MAX_PLAUSIBLE_MPS = 67.0;
    private static final float MAX_ACCURACY_M = 32.0f;

    private Fix lastFix;
    private Fix baseline;
    private Fix candidate;
    private int candidateObservations;
    private boolean recording;

    public Action onFix(double latitude, double longitude, float accuracyMeters,
                        float speedMps, long elapsedMs) {
        if (elapsedMs < 0 || !(latitude >= -90 && latitude <= 90)
                || !(longitude >= -180 && longitude <= 180)
                || !(accuracyMeters > 0 && accuracyMeters <= MAX_ACCURACY_M)) {
            return Action.IGNORE;
        }
        final Fix fix = new Fix(latitude, longitude, accuracyMeters, elapsedMs);
        final Fix previous = lastFix;
        if (previous != null) {
            final long intervalMs = elapsedMs - previous.time;
            if (intervalMs < MIN_INTERVAL_MS) return Action.IGNORE;
            if (intervalMs <= 120_000L && distance(previous, fix)
                    > MAX_PLAUSIBLE_MPS * (intervalMs / 1000.0) + previous.accuracy + fix.accuracy + 15.0) {
                return Action.IGNORE;
            }
        }
        lastFix = fix;
        if (baseline == null || elapsedMs - baseline.time > MAX_BASELINE_MS) baseline = fix;
        final double displacement = distance(baseline, fix);
        final long baselineMs = elapsedMs - baseline.time;
        final double uncertainty = baseline.accuracy + fix.accuracy;
        final boolean speedKnown = speedMps >= 0 && speedMps <= MAX_PLAUSIBLE_MPS;
        final double minimumDisplacement = Math.max(recording ? 10.0 : 15.0, uncertainty * 0.85);
        final boolean positionMotion = baselineMs >= MIN_INTERVAL_MS && displacement >= minimumDisplacement
                && displacement / (baselineMs / 1000.0) >= (recording ? 0.85 : 1.6);
        // Reported GNSS speed is preferable to false position jumps while parked. With no
        // speed reading, require a displacement larger than the position uncertainty instead.
        final boolean moving = speedKnown ? speedMps >= (recording ? 1.15 : 2.5) : positionMotion;

        if (!recording) {
            if (!hasPendingStart(elapsedMs)) clearCandidate();
            if (moving) {
                if (candidate == null) candidate = fix;
                candidateObservations++;
                final double evidence = distance(candidate, fix);
                final double startDistance = Math.max(8.0, (candidate.accuracy + fix.accuracy) * 0.5);
                if (candidateObservations >= 2 && evidence >= startDistance) {
                    recording = true;
                    baseline = fix;
                    clearCandidate();
                    return Action.START;
                }
            } else if (speedKnown || baselineMs >= 12_000L) {
                // With no reported speed, short intermediate fixes can be too close to
                // the baseline to describe motion yet. Preserve the candidate until the
                // next usable displacement or a clear period of stationarity.
                clearCandidate();
            }
            if (moving || baselineMs >= 20_000L) baseline = fix;
            return Action.NONE;
        }

        if (moving) {
            baseline = fix;
            return Action.RECORD;
        }

        if (baselineMs >= 20_000L) baseline = fix;
        return Action.NONE;
    }

    public boolean isRecording() { return recording; }

    public boolean hasPendingStart() { return candidate != null; }

    public boolean hasPendingStart(long elapsedMs) {
        return candidate != null && elapsedMs >= candidate.time && elapsedMs - candidate.time <= START_WINDOW_MS;
    }

    /** Only a prolonged absence of reliable GPS seals the partial trip as a fault fallback. */
    public boolean shouldStop(long elapsedMs) {
        if (!recording || lastFix == null || elapsedMs < lastFix.time) return false;
        if (elapsedMs - lastFix.time < LOST_FIX_MS) return false;
        recording = false;
        baseline = null;
        clearCandidate();
        return true;
    }

    public void reset() {
        lastFix = null;
        baseline = null;
        recording = false;
        clearCandidate();
    }

    private void clearCandidate() {
        candidate = null;
        candidateObservations = 0;
    }

    private static double distance(Fix a, Fix b) {
        final double lat = Math.toRadians(b.latitude - a.latitude) / 2;
        final double lon = Math.toRadians(b.longitude - a.longitude) / 2;
        final double sLat = Math.sin(lat);
        final double sLon = Math.sin(lon);
        final double hav = sLat * sLat + sLon * sLon * Math.cos(Math.toRadians(a.latitude))
                * Math.cos(Math.toRadians(b.latitude));
        return 12_742_000.0 * Math.asin(Math.sqrt(Math.min(1.0, Math.max(0.0, hav))));
    }

    private static final class Fix {
        final double latitude;
        final double longitude;
        final float accuracy;
        final long time;

        Fix(double latitude, double longitude, float accuracy, long time) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.accuracy = accuracy;
            this.time = time;
        }
    }
}
