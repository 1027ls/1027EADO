package cn.eado1027.track;

public final class WidgetLayoutPolicyTest {
    private static int assertions;
    public static void main(String[] args) {
        if (WidgetLayoutPolicy.bottomPadding(720,720)!=120
                || WidgetLayoutPolicy.bottomPadding(720,680)!=80
                || WidgetLayoutPolicy.bottomPadding(720,624)!=24
                || WidgetLayoutPolicy.bottomPadding(720,600)!=0
                || WidgetLayoutPolicy.bottomPadding(720,560)!=0)
            throw new AssertionError("vehicle bar overlap");
        String[] ids = {WidgetLayoutPolicy.MAP, WidgetLayoutPolicy.MUSIC, WidgetLayoutPolicy.CLOCK};
        for (String id : ids) for (int preset = 0; preset < 3; preset++) {
            WidgetLayoutPolicy.Rect r = WidgetLayoutPolicy.preset(id, preset);
            inBounds(r);
            equal(r, WidgetLayoutPolicy.restore(id, r.toString(), new WidgetLayoutPolicy.Rect(0, 0, 1, 1)),
                    "persist/restore " + id);
        }
        WidgetLayoutPolicy.Rect map = WidgetLayoutPolicy.preset("map", 0);
        equal(new WidgetLayoutPolicy.Rect(0, 0, 8, 8), WidgetLayoutPolicy.move("map", map, -100, -100),
                "drag clamps at top-left");
        equal(new WidgetLayoutPolicy.Rect(4, 0, 8, 8), WidgetLayoutPolicy.move("map", map, 100, 100),
                "drag clamps at right without shrinking map");
        equal(new WidgetLayoutPolicy.Rect(0, 0, 4, 3), WidgetLayoutPolicy.resize("map", map, -100, -100),
                "map keeps usable minimum");
        WidgetLayoutPolicy.Rect music = new WidgetLayoutPolicy.Rect(8, 5, 4, 3);
        equal(music, WidgetLayoutPolicy.resize("music", music, Integer.MAX_VALUE, Integer.MAX_VALUE),
                "resize cannot extend beyond bottom/right");
        equal(new WidgetLayoutPolicy.Rect(0, 0, 4, 3),
                WidgetLayoutPolicy.move("music", music, Integer.MIN_VALUE, Integer.MIN_VALUE),
                "integer delta overflow does not wrap outside workspace");
        equal(new WidgetLayoutPolicy.Rect(8, 5, 3, 3), WidgetLayoutPolicy.resize("music", music, -50, -50),
                "music retains minimum height for playback controls");
        WidgetLayoutPolicy.Rect clock = new WidgetLayoutPolicy.Rect(1, 2, 3, 2);
        equal(new WidgetLayoutPolicy.Rect(9, 6, 3, 2), WidgetLayoutPolicy.move("clock", clock, 20, 20),
                "small component reaches bottom-right");
        equal(clock, WidgetLayoutPolicy.restore("clock", "broken", clock), "malformed preference falls back");
        equal(clock, WidgetLayoutPolicy.restore("clock", "1,2,three,4", clock), "invalid number falls back");
        equal(clock, WidgetLayoutPolicy.restore("clock", null, clock), "fresh install defaults");
        equal(new WidgetLayoutPolicy.Rect(0, 0, 12, 8),
                WidgetLayoutPolicy.restore("map", "-100,-100,999,999", map), "corrupt bounds sanitized");
        WidgetLayoutPolicy.Rect main = WidgetLayoutPolicy.preset("map", WidgetLayoutPolicy.MAP_FULL);
        equal(12, main.width, "map-main preset uses full canvas");
        equal(4, WidgetLayoutPolicy.preset("map", WidgetLayoutPolicy.MAP_RIGHT).x,
                "right preset mirrors side panel");
        for (int preset : new int[]{WidgetLayoutPolicy.MAP_LEFT, WidgetLayoutPolicy.MAP_RIGHT}) {
            WidgetLayoutPolicy.Rect m = WidgetLayoutPolicy.preset("map", preset);
            WidgetLayoutPolicy.Rect c = WidgetLayoutPolicy.preset("clock", preset);
            WidgetLayoutPolicy.Rect s = WidgetLayoutPolicy.preset("music", preset);
            equal(8, m.width, "map remains the main 8-column region");
            equal(4, c.width, "analog/date/weather has the full 4-column sidebar");
            equal(3, c.height, "clock and tracks occupy the upper three rows");
            equal(4, s.width, "music aligns with the 4-column sidebar");
            equal(5, s.height, "music has five rows for lyrics and progress");
            equal(0, c.y, "date/weather stays at top");
            equal(3, s.y, "music starts below date/weather");
            equal(c.x, s.x, "side widgets stay on the same side");
            equal(96, m.width * m.height + c.width * c.height + s.width * s.height,
                    "side preset allocates the full canvas without dead cells");
            check(!overlaps(m, c) && !overlaps(m, s) && !overlaps(c, s),
                    "left/right preset never covers map with another widget");
        }
        equal(new WidgetLayoutPolicy.Rect(8, 0, 4, 4),
                WidgetLayoutPolicy.preset("clock", WidgetLayoutPolicy.MAP_FULL), "full map clock placement");
        equal(new WidgetLayoutPolicy.Rect(8, 4, 4, 4),
                WidgetLayoutPolicy.preset("music", WidgetLayoutPolicy.MAP_FULL), "full map music placement");
        check(!overlaps(WidgetLayoutPolicy.preset("clock", 2), WidgetLayoutPolicy.preset("music", 2)),
                "full-map overlays never cover each other");
        migrationChecks();
        System.out.println("WidgetLayoutPolicyTest passed: " + assertions + " checks");
    }
    private static void migrationChecks() {
        for (int old = 0; old < 3; old++) {
            WidgetLayoutPolicy.Migration plan = WidgetLayoutPolicy.planMigration(1, (old + 1) % 3, false,
                    legacy("map", old), legacy("music", old), legacy("clock", old));
            check(plan.needsWrite && plan.replaceCoordinates, "whole old preset upgrades once");
            equal(old, plan.preset, "geometry preserves left/right direction even if the old hint was stale");
            check(!plan.userCustom && !plan.legacyFallback, "a preset is not marked as a custom layout");
            WidgetLayoutPolicy.Migration repeated = WidgetLayoutPolicy.planMigration(4, plan.preset, false,
                    WidgetLayoutPolicy.preset("map", plan.preset).toString(),
                    WidgetLayoutPolicy.preset("music", plan.preset).toString(),
                    WidgetLayoutPolicy.preset("clock", plan.preset).toString());
            check(!repeated.needsWrite && !repeated.replaceCoordinates, "schema 4 does not remigrate on return");
        }
        WidgetLayoutPolicy.Migration fresh = WidgetLayoutPolicy.planMigration(1, 1, false, null, null, null);
        check(fresh.needsWrite && fresh.replaceCoordinates && !fresh.userCustom,
                "fresh install gets new geometry without becoming custom");
        equal(WidgetLayoutPolicy.MAP_RIGHT, fresh.preset, "saved direction survives a missing coordinate set");
        WidgetLayoutPolicy.Migration custom = WidgetLayoutPolicy.planMigration(1, 1, false,
                legacy("map", 1), "0,4,4,4", legacy("clock", 1));
        check(custom.needsWrite && !custom.replaceCoordinates && custom.userCustom,
                "one genuinely changed widget prevents silent preset reset");
        check(custom.legacyFallback, "preserved v1 custom layout uses stable v1 missing-value fallbacks");
        WidgetLayoutPolicy.Migration explicitlyCustom = WidgetLayoutPolicy.planMigration(1, 0, true,
                legacy("map", 0), legacy("music", 0), legacy("clock", 0));
        check(!explicitlyCustom.replaceCoordinates && explicitlyCustom.userCustom,
                "explicit custom marker takes precedence over geometric resemblance");
        String[][] broken = {
                {legacy("map", 1), null, null},
                {legacy("map", 1), "broken", legacy("clock", 1)},
                {"-1,0,8,8", legacy("music", 0), legacy("clock", 0)},
                {"9999999999999999999,0,8,8", legacy("music", 0), legacy("clock", 0)},
                {"", "", ""},
                {legacy("map", 0), legacy("music", 1), legacy("clock", 0)}
        };
        for (String[] values : broken) {
            WidgetLayoutPolicy.Migration safe = WidgetLayoutPolicy.planMigration(1, 1, false,
                    values[0], values[1], values[2]);
            check(safe.needsWrite && !safe.replaceCoordinates && safe.userCustom && safe.legacyFallback,
                    "partial, malformed and mixed saved coordinates are retained conservatively");
        }
        WidgetLayoutPolicy.Migration future = WidgetLayoutPolicy.planMigration(5, 2, true,
                "1,1,5,5", "4,3,7,4", "0,0,4,2");
        check(!future.needsWrite && future.userCustom, "future schema is never downgraded");
        WidgetLayoutPolicy.Rect before = new WidgetLayoutPolicy.Rect(5, 3, 5, 5);
        equal(before, WidgetLayoutPolicy.move("music", before, 0, 0),
                "entering and leaving editing need not alter coordinates");
        WidgetLayoutPolicy.Rect moved = WidgetLayoutPolicy.move("music", before, 1, 0);
        check(!before.equals(moved), "a real accepted move can be distinguished from a tap");
        equal(before, WidgetLayoutPolicy.move("music", moved, -1, 0),
                "moving back before release has no net edit");
        schemaTwoChecks();
        schemaThreeChecks();
    }

    private static void schemaTwoChecks() {
        for (int old = 0; old < 3; old++) {
            WidgetLayoutPolicy.Migration complete = WidgetLayoutPolicy.planMigration(2, (old + 1) % 3, false,
                    versionTwo("map", old), versionTwo("music", old), versionTwo("clock", old));
            check(complete.needsWrite && complete.replaceCoordinates && !complete.userCustom,
                    "whole actual schema-2 preset upgrades");
            equal(old, complete.preset, "v2 actual geometry wins over stale preset hint");
            equal(4, complete.fallbackSchema, "new preset uses schema-4 missing-value defaults");
            WidgetLayoutPolicy.Migration again = WidgetLayoutPolicy.planMigration(4, complete.preset, false,
                    complete.fallbackSchema, WidgetLayoutPolicy.preset("map", old).toString(),
                    WidgetLayoutPolicy.preset("music", old).toString(), WidgetLayoutPolicy.preset("clock", old).toString());
            check(!again.needsWrite && !again.replaceCoordinates, "v2-to-v4 migration is idempotent");

            WidgetLayoutPolicy.Migration marked = WidgetLayoutPolicy.planMigration(2, old, true,
                    versionTwo("map", old), versionTwo("music", old), versionTwo("clock", old));
            check(!marked.replaceCoordinates && marked.userCustom && !marked.legacyFallback,
                    "explicit custom v2 preset resemblance is preserved");
            equal(2, marked.fallbackSchema, "marked custom schema2 retains schema2 fallbacks");
        }
        String map = versionTwo("map", 1), clock = versionTwo("clock", 1);
        WidgetLayoutPolicy.Migration partial = WidgetLayoutPolicy.planMigration(2, 1, false, map, null, clock);
        check(partial.needsWrite && !partial.replaceCoordinates && partial.userCustom,
                "schema2 partial data is preserved conservatively");
        equal(2, partial.fallbackSchema, "schema2 partial never downgrades to v1 or shifts to v3");
        WidgetLayoutPolicy.Rect fallback = WidgetLayoutPolicy.fallbackPreset("music", partial.preset, partial.fallbackSchema);
        equal(new WidgetLayoutPolicy.Rect(0, 3, 5, 5), fallback, "missing music uses exact frozen v2 geometry");
        WidgetLayoutPolicy.Migration repeated = WidgetLayoutPolicy.planMigration(4, partial.preset, partial.userCustom,
                partial.fallbackSchema, map, null, clock);
        check(!repeated.needsWrite && !repeated.replaceCoordinates, "preserved partial needs no later migration");
        equal(fallback, WidgetLayoutPolicy.fallbackPreset("music", repeated.preset, repeated.fallbackSchema),
                "integer fallback metadata keeps missing item stable after restart");
        equal(WidgetLayoutPolicy.legacyPresetV2("map", 1), WidgetLayoutPolicy.restore("map", map,
                WidgetLayoutPolicy.preset("map", 1)), "present partial coordinates stay unchanged");

        WidgetLayoutPolicy.Migration inherited = WidgetLayoutPolicy.planMigration(2, 1, true, 1, map, null, clock);
        check(inherited.legacyFallback && inherited.userCustom && !inherited.replaceCoordinates,
                "old schema2 legacy-fallback=true remains v1 instead of being guessed as v2");
        equal(1, inherited.fallbackSchema, "legacy bool maps to fallback schema1");
        equal(new WidgetLayoutPolicy.Rect(0, 3, 4, 5), WidgetLayoutPolicy.fallbackPreset("music", 1, inherited.fallbackSchema),
                "inherited v1 fallback geometry stays stable");
        WidgetLayoutPolicy.Migration inheritedAgain = WidgetLayoutPolicy.planMigration(4, 1, true,
                inherited.fallbackSchema, map, null, clock);
        equal(1, inheritedAgain.fallbackSchema, "v1 fallback remains stable after schema4 restart");

        WidgetLayoutPolicy.Migration changed = WidgetLayoutPolicy.planMigration(2, 0, false,
                versionTwo("map", 0), "7,4,5,4", versionTwo("clock", 0));
        check(!changed.replaceCoordinates && changed.userCustom, "one custom v2 change is not mistaken for a new preset");
        equal(2, changed.fallbackSchema, "true custom v2 keeps old fallback version");
        WidgetLayoutPolicy.Migration absentCustom = WidgetLayoutPolicy.planMigration(2, 0, true, null, null, null);
        check(!absentCustom.replaceCoordinates && absentCustom.userCustom,
                "a marked custom layout with all raw coordinates missing is not silently reset");
        equal(2, absentCustom.fallbackSchema, "absent marked custom uses old v2 defaults");
        WidgetLayoutPolicy.Migration absentV2 = WidgetLayoutPolicy.planMigration(2, 2, false, null, null, null);
        check(!absentV2.replaceCoordinates && absentV2.userCustom && absentV2.fallbackSchema == 2,
                "explicit schema2 with no raw coordinates keeps its already-effective v2 defaults");
        for (String[] values : new String[][]{{map, "broken", clock}, {"", "", ""},
                {versionTwo("map", 0), versionTwo("music", 1), versionTwo("clock", 0)}}) {
            WidgetLayoutPolicy.Migration safe = WidgetLayoutPolicy.planMigration(2, 1, false, values[0], values[1], values[2]);
            check(!safe.replaceCoordinates && safe.userCustom && safe.fallbackSchema == 2,
                    "schema2 malformed or mixed saved coordinates keep v2 fallback");
        }
        WidgetLayoutPolicy.Migration future = WidgetLayoutPolicy.planMigration(5, 1, false, 2, map, null, clock);
        check(!future.needsWrite && !future.replaceCoordinates && future.fallbackSchema == 2,
                "future schema and explicit fallback metadata are never overwritten");
    }

    private static void schemaThreeChecks() {
        equal(WidgetLayoutPolicy.MAP_RIGHT, WidgetLayoutPolicy.DEFAULT_PRESET,
                "fresh install and reset explicitly choose the right map");
        equal(new WidgetLayoutPolicy.Rect(4, 0, 8, 8),
                WidgetLayoutPolicy.preset("map", WidgetLayoutPolicy.DEFAULT_PRESET), "default right map fills height");
        equal(new WidgetLayoutPolicy.Rect(0, 0, 4, 3),
                WidgetLayoutPolicy.preset("clock", WidgetLayoutPolicy.DEFAULT_PRESET), "default clock/tracks upper left");
        equal(new WidgetLayoutPolicy.Rect(0, 3, 4, 5),
                WidgetLayoutPolicy.preset("music", WidgetLayoutPolicy.DEFAULT_PRESET), "default music lower left");
        for (int old = 0; old < 3; old++) {
            String m = versionThree("map", old), s = versionThree("music", old), c = versionThree("clock", old);
            WidgetLayoutPolicy.Migration complete = WidgetLayoutPolicy.planMigration(3, (old + 1) % 3,
                    false, m, s, c);
            check(complete.needsWrite && complete.replaceCoordinates && !complete.userCustom,
                    "complete stock v3 geometry migrates despite a stale hint");
            equal(old == WidgetLayoutPolicy.MAP_FULL ? WidgetLayoutPolicy.MAP_FULL : WidgetLayoutPolicy.MAP_RIGHT,
                    complete.preset, "stock v3 splits adopt right map while full map remains full");
            equal(4, complete.fallbackSchema, "upgraded preset records latest fallback geometry");
            WidgetLayoutPolicy.Migration marked = WidgetLayoutPolicy.planMigration(3, old, true, m, s, c);
            check(marked.userCustom && !marked.replaceCoordinates,
                    "explicit custom marker protects an otherwise exact v3 preset");
            equal(3, marked.fallbackSchema, "custom v3 retains frozen v3 fallbacks");
        }
        String m = versionThree("map", 1), c = versionThree("clock", 1);
        for (String[] values : new String[][]{{m, null, c}, {m, "broken", c}, {"", "", ""},
                {m, "0,4,3,4", c}, {versionThree("map", 0), versionThree("music", 1), versionThree("clock", 0)},
                {null, null, null}}) {
            WidgetLayoutPolicy.Migration kept = WidgetLayoutPolicy.planMigration(3, 1, false,
                    values[0], values[1], values[2]);
            check(kept.needsWrite && !kept.replaceCoordinates && kept.userCustom,
                    "v3 partial, custom, malformed or mixed raw coordinates are preserved");
            equal(3, kept.fallbackSchema, "v3 preserved layout never shifts missing coordinates to v4");
            equal(new WidgetLayoutPolicy.Rect(0, 4, 4, 4),
                    WidgetLayoutPolicy.fallbackPreset("music", kept.preset, kept.fallbackSchema),
                    "missing music retains old lower four-row sidebar");
            WidgetLayoutPolicy.Migration again = WidgetLayoutPolicy.planMigration(4, kept.preset, kept.userCustom,
                    kept.fallbackSchema, values[0], values[1], values[2]);
            check(!again.needsWrite && !again.replaceCoordinates, "preserved v3 layout does not migrate twice");
            equal(3, again.fallbackSchema, "frozen v3 fallback survives restart");
        }
        for (int inherited = 1; inherited <= 2; inherited++) {
            WidgetLayoutPolicy.Migration kept = WidgetLayoutPolicy.planMigration(3, 1, true, inherited, m, null, c);
            check(!kept.replaceCoordinates && kept.userCustom, "schema3 inherited custom layout stays intact");
            equal(inherited, kept.fallbackSchema, "schema3 retains inherited v1/v2 missing-value policy");
        }
        WidgetLayoutPolicy.Migration oldResemblance = WidgetLayoutPolicy.planMigration(3, 0, false,
                legacy("map", 0), legacy("music", 0), legacy("clock", 0));
        check(!oldResemblance.replaceCoordinates && oldResemblance.userCustom,
                "schema3 matches only its own frozen preset rather than older lookalike geometry");
        WidgetLayoutPolicy.Migration fresh = WidgetLayoutPolicy.planMigration(1,
                WidgetLayoutPolicy.DEFAULT_PRESET, false, null, null, null);
        equal(WidgetLayoutPolicy.MAP_RIGHT, fresh.preset, "fresh adapter default is migrated to right");
        check(fresh.replaceCoordinates && !fresh.userCustom, "fresh default is persisted as stock schema4");
    }
    private static String versionThree(String id, int preset) {
        return WidgetLayoutPolicy.legacyPresetV3(id, preset).toString();
    }
    private static String versionTwo(String id, int preset) {
        return WidgetLayoutPolicy.legacyPresetV2(id, preset).toString();
    }
    private static String legacy(String id, int preset) {
        return WidgetLayoutPolicy.legacyPresetV1(id, preset).toString();
    }
    private static boolean overlaps(WidgetLayoutPolicy.Rect a, WidgetLayoutPolicy.Rect b) {
        return a.x < b.x + b.width && a.x + a.width > b.x
                && a.y < b.y + b.height && a.y + a.height > b.y;
    }
    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }
    private static void inBounds(WidgetLayoutPolicy.Rect r) {
        assertions++;
        if (r.x < 0 || r.y < 0 || r.width < 1 || r.height < 1 || r.x + r.width > 12 || r.y + r.height > 8)
            throw new AssertionError("outside 12x8: " + r);
    }
    private static void equal(Object wanted, Object actual, String message) {
        assertions++;
        if (!wanted.equals(actual)) throw new AssertionError(message + ": " + actual + " != " + wanted);
    }
}
