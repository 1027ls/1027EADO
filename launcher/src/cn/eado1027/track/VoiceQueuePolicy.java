package cn.eado1027.track;

/** Timing and replacement rules shared by the native voice and recording paths. */
final class VoiceQueuePolicy {
    private VoiceQueuePolicy() { }

    static boolean adjustment(String key) {
        return "ac_fan".equals(key) || "ac_temp".equals(key);
    }

    private static boolean acSwitch(String key) {
        return "ac_on".equals(key) || "ac_off".equals(key);
    }

    // Replace only obsolete state. A door and a different door remain separate events.
    static boolean replaces(Events.Event next, Events.Event older) {
        if (Events.G_BELT.equals(next.group)) return Events.G_BELT.equals(older.group);
        if (next.key.equals(older.key)) return true;
        if (Events.G_GEAR.equals(next.group)) return Events.G_GEAR.equals(older.group);
        if (Events.G_ENGINE.equals(next.group)) return Events.G_ENGINE.equals(older.group);
        if (acSwitch(next.key)) return Events.G_AC.equals(older.group);
        if (next.key.startsWith("headlight_")) return older.key.startsWith("headlight_");
        return false;
    }

    static boolean interrupt(Events.Event next, Events.Event playing) {
        if (Events.G_BELT.equals(playing.group) && priority(next) >= 3) return true;
        if (replaces(next, playing)) {
            // Engine already coalesced consecutive slider steps. A later reported
            // value invalidates the old adjustment even if it has begun playing.
            return adjustment(playing.key) || !next.key.equals(playing.key);
        }
        return adjustment(playing.key) && priority(next) >= 2;
    }

    static int priority(Events.Event event) {
        if (Events.G_REAR.equals(event.group) || Events.G_SPEED.equals(event.group)) return 4;
        if (Events.G_ENGINE.equals(event.group) || Events.G_CLOSURE.equals(event.group)
                || Events.G_GEAR.equals(event.group)) return 3;
        if (Events.G_LIGHT.equals(event.group)) return 2;
        return adjustment(event.key) ? 0 : 1;
    }

    static long lifetimeMs(Events.Event event) {
        if (Events.G_BELT.equals(event.group)) return 1500L;
        if (adjustment(event.key)) return 1500L;
        if (Events.G_LIGHT.equals(event.group) || Events.G_SPEED.equals(event.group)) return 1800L;
        if (Events.G_GEAR.equals(event.group) || Events.G_AC.equals(event.group)) return 2200L;
        return 3500L;
    }

    // Null source is an explicit voice preview, independent of vehicle state.
    static boolean matches(Events.Event event, CarState.Snapshot source, CarState.Snapshot latest, long ageMs) {
        if (source == null) return true;
        if (latest == null) return false;
        if (Events.G_GEAR.equals(event.group))
            return latest.gear != null && event.key.equalsIgnoreCase("gear_" + latest.gear);
        switch (event.key) {
            case "ac_on": return Boolean.TRUE.equals(latest.acOn);
            case "ac_off": return Boolean.FALSE.equals(latest.acOn);
            case "ac_fan":
                return !Boolean.FALSE.equals(latest.acOn) && source.acFan != null
                        && source.acFan.equals(latest.acFan);
            case "ac_temp":
                return !Boolean.FALSE.equals(latest.acOn) && source.acTemperature != null
                        && source.acTemperature.equals(latest.acTemperature);
            // A short tap can release before the factory TTS session binds.
            case "turn_left_on": return Boolean.TRUE.equals(latest.turnLeftOn)
                    || (ageMs <= 250 && Boolean.TRUE.equals(source.turnLeftOn) && !Boolean.TRUE.equals(latest.turnRightOn));
            case "turn_right_on": return Boolean.TRUE.equals(latest.turnRightOn)
                    || (ageMs <= 250 && Boolean.TRUE.equals(source.turnRightOn) && !Boolean.TRUE.equals(latest.turnLeftOn));
            case "hazard_on": return Boolean.TRUE.equals(latest.hazardOn);
            case "headlight_on": return Boolean.TRUE.equals(latest.headlightOn);
            case "headlight_off": return Boolean.FALSE.equals(latest.headlightOn);
            case "engine_start": return latest.power == CarState.Power.ON;
            case "engine_stop": return latest.power == CarState.Power.OFF;
            default: return true;
        }
    }

    enum Result { COMPLETE, INTERRUPTED, TIMEOUT, DISCONNECTED, FAILED, STALE }

    // A missing completion callback alone does not mean the phrase was inaudible.
    static boolean mayRetry(Result result, boolean started, boolean retried) {
        return !started && !retried && result != Result.COMPLETE && result != Result.STALE;
    }
}
