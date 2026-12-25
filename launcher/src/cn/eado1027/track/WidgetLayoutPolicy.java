package cn.eado1027.track;

/** Device-independent coordinates for the desktop's 12 by 8 workspace. */
public final class WidgetLayoutPolicy {
    static int bottomPadding(int screenHeight, int contentBottom) {
        // 120 physical pixels at 720p when the vendor bar is a separate overlay.
        int strip = Math.round(screenHeight * (120f / 720f));
        return Math.max(0, strip - Math.max(0, screenHeight - contentBottom));
    }

    public static final int COLUMNS = 12, ROWS = 8;
    public static final int MAP_LEFT = 0, MAP_RIGHT = 1, MAP_FULL = 2;
    public static final int DEFAULT_PRESET = MAP_RIGHT;
    public static final int LAYOUT_SCHEMA = 4;
    public static final String MAP = "map", MUSIC = "music", CLOCK = "clock";

    public static final class Rect {
        public final int x, y, width, height;
        public Rect(int x, int y, int width, int height) {
            this.x = x; this.y = y; this.width = width; this.height = height;
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Rect)) return false;
            Rect r = (Rect) other;
            return x == r.x && y == r.y && width == r.width && height == r.height;
        }
        @Override public int hashCode() { return ((x * 31 + y) * 31 + width) * 31 + height; }
        @Override public String toString() { return x + "," + y + "," + width + "," + height; }
    }

    public static Rect preset(String id, int preset) {
        preset = normalizePreset(preset);
        if (MAP.equals(id)) return new Rect(preset == MAP_RIGHT ? 4 : 0, 0,
                preset == MAP_FULL ? 12 : 8, 8);
        if (CLOCK.equals(id)) return new Rect(preset == MAP_RIGHT ? 0 : 8, 0, 4,
                preset == MAP_FULL ? 4 : 3);
        return new Rect(preset == MAP_RIGHT ? 0 : 8, preset == MAP_FULL ? 4 : 3, 4,
                preset == MAP_FULL ? 4 : 5);
    }

    /** Frozen v1 geometry, used only for migration/fallback, never a new preset. */
    public static Rect legacyPresetV1(String id, int preset) {
        preset = normalizePreset(preset);
        if (MAP.equals(id)) return new Rect(preset == MAP_RIGHT ? 4 : 0, 0,
                preset == MAP_FULL ? 12 : 8, 8);
        if (CLOCK.equals(id)) return new Rect(preset == MAP_RIGHT || preset == MAP_FULL ? 0 : 8,
                0, 4, 3);
        return new Rect(preset == MAP_RIGHT ? 0 : 8, preset == MAP_FULL ? 4 : 3,
                4, preset == MAP_FULL ? 4 : 5);
    }

    /** Frozen schema-2 geometry, including its split-corner full-map overlays. */
    public static Rect legacyPresetV2(String id, int preset) {
        preset = normalizePreset(preset);
        if (MAP.equals(id)) return new Rect(preset == MAP_RIGHT ? 5 : 0, 0,
                preset == MAP_FULL ? 12 : 7, 8);
        if (CLOCK.equals(id)) return new Rect(preset == MAP_LEFT ? 7 : 0, 0, 5, 3);
        return new Rect(preset == MAP_RIGHT ? 0 : 7, 3, 5, 5);
    }

    /** Frozen schema-3 geometry for unchanged custom/partial layout fallbacks. */
    public static Rect legacyPresetV3(String id, int preset) {
        preset = normalizePreset(preset);
        if (MAP.equals(id)) return new Rect(preset == MAP_RIGHT ? 4 : 0, 0,
                preset == MAP_FULL ? 12 : 8, 8);
        if (CLOCK.equals(id)) return new Rect(preset == MAP_RIGHT ? 0 : 8, 0, 4, 4);
        return new Rect(preset == MAP_RIGHT ? 0 : 8, 4, 4, 4);
    }

    public static Rect fallbackPreset(String id, int preset, int fallbackSchema) {
        if (fallbackSchema == 1) return legacyPresetV1(id, preset);
        if (fallbackSchema == 2) return legacyPresetV2(id, preset);
        if (fallbackSchema == 3) return legacyPresetV3(id, preset);
        return preset(id, preset);
    }

    public static int normalizeFallbackSchema(int fallbackSchema) {
        return Math.max(1, Math.min(LAYOUT_SCHEMA, fallbackSchema));
    }

    public static int normalizePreset(int preset) {
        return preset >= MAP_LEFT && preset <= MAP_FULL ? preset : MAP_LEFT;
    }

    /** No Android dependency: a plan never modifies a partially saved/custom layout. */
    public static final class Migration {
        public final boolean needsWrite, replaceCoordinates, userCustom, legacyFallback;
        public final int preset, fallbackSchema;
        private Migration(boolean write, boolean replace, int preset, boolean custom, int fallbackSchema) {
            needsWrite = write; replaceCoordinates = replace; this.preset = preset;
            userCustom = custom; this.fallbackSchema = normalizeFallbackSchema(fallbackSchema);
            legacyFallback = this.fallbackSchema == 1;
        }
    }

    public static Migration planMigration(int schema, int savedPreset, boolean markedCustom,
            String map, String music, String clock) {
        return planMigration(schema, savedPreset, markedCustom,
                normalizeFallbackSchema(schema), map, music, clock);
    }

    /** Explicit fallback version preserves schema-2 layouts inherited from v1 too. */
    public static Migration planMigration(int schema, int savedPreset, boolean markedCustom,
            int inheritedFallbackSchema, String map, String music, String clock) {
        int preset = normalizePreset(savedPreset);
        int fallback = normalizeFallbackSchema(inheritedFallbackSchema);
        if (schema >= LAYOUT_SCHEMA) return new Migration(false, false, preset, markedCustom, fallback);
        // A missing old schema key is represented as v1 by the adapter. An
        // explicit saved schema with no raw coordinates already had defaults;
        // treat that incomplete saved layout conservatively too.
        if (schema <= 1 && !markedCustom && map == null && music == null && clock == null) {
            return new Migration(true, true, preset, false, LAYOUT_SCHEMA);
        }
        // Compare actual stored geometry, not only the preset hint, and never
        // constrain corrupt data into something that merely resembles a preset.
        Rect oldMap = parseExact(map), oldMusic = parseExact(music), oldClock = parseExact(clock);
        if (!markedCustom && oldMap != null && oldMusic != null && oldClock != null) {
            // Existing v1/v2 migration preserves its chosen side. Only complete
            // stock v3 split layouts adopt the new right-map default; a custom
            // marker or one changed/missing rectangle always wins over presets.
            int firstVersion = schema == 3 ? 3 : 1;
            int lastVersion = schema == 3 ? 3 : 2;
            for (int version = firstVersion; version <= lastVersion; version++)
                for (int candidate = MAP_LEFT; candidate <= MAP_FULL; candidate++) {
                    if (oldMap.equals(fallbackPreset(MAP, candidate, version))
                            && oldMusic.equals(fallbackPreset(MUSIC, candidate, version))
                            && oldClock.equals(fallbackPreset(CLOCK, candidate, version)))
                        return new Migration(true, true,
                                version == 3 && candidate != MAP_FULL ? DEFAULT_PRESET : candidate,
                                false, LAYOUT_SCHEMA);
                }
        }
        // Keep raw coordinates and their original missing-value geometry. In
        // particular, schema-2/3 partial data keep their frozen missing values.
        return new Migration(true, false, preset, true, fallback);
    }

    public static Rect constrain(String id, Rect rect) {
        int minWidth = MAP.equals(id) ? 4 : 3;
        int minHeight = CLOCK.equals(id) ? 2 : 3;
        int width = bound(rect.width, minWidth, COLUMNS);
        int height = bound(rect.height, minHeight, ROWS);
        return new Rect(bound(rect.x, 0, COLUMNS - width), bound(rect.y, 0, ROWS - height),
                width, height);
    }

    public static Rect move(String id, Rect start, int dx, int dy) {
        Rect safe = constrain(id, start);
        return new Rect(bound((long) safe.x + dx, 0, COLUMNS - safe.width),
                bound((long) safe.y + dy, 0, ROWS - safe.height), safe.width, safe.height);
    }

    public static Rect resize(String id, Rect start, int dw, int dh) {
        Rect safe = constrain(id, start);
        int minWidth = MAP.equals(id) ? 4 : 3;
        int minHeight = CLOCK.equals(id) ? 2 : 3;
        return new Rect(safe.x, safe.y,
                bound((long) safe.width + dw, minWidth, COLUMNS - safe.x),
                bound((long) safe.height + dh, minHeight, ROWS - safe.y));
    }

    public static Rect restore(String id, String stored, Rect fallback) {
        Rect parsed = parseExact(stored);
        return constrain(id, parsed == null ? fallback : parsed);
    }

    private static Rect parseExact(String stored) {
        if (stored != null) try {
            String[] parts = stored.split(",", -1);
            if (parts.length != 4) return null;
            return new Rect(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
        } catch (RuntimeException ignored) { }
        return null;
    }

    private static int bound(long value, int min, int max) {
        return (int) Math.max(min, Math.min(max, value));
    }
    private WidgetLayoutPolicy() { }
}
