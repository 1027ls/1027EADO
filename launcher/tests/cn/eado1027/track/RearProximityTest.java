package cn.eado1027.track;

import cn.eado1027.track.RearProximity.Frame;
import cn.eado1027.track.RearProximity.Result;
import cn.eado1027.track.RearProximity.Source;
import static cn.eado1027.track.RearProximity.Result.*;

public final class RearProximityTest {
    public static void main(String[] args) {
        drivingEpisode();
        queueEpisode();
        stoppedQueueEpisode();
        modeGates();
        targetContinuity();
        staleAndDuplicateSamples();
        invalidSamples();
        System.out.println("RearProximity: 7 replay groups passed");
    }

    private static void drivingEpisode() {
        RearProximity p = new RearProximity();
        expect(CLEAR, drive(p, car(0, 10, 20, 0)), "ordinary gap");
        expect(CLEAR, drive(p, car(100, 10, 5, -2)), "opening gap");
        expect(PENDING, drive(p, near(200)), "close at matching speed");
        expect(PENDING, drive(p, near(350)), "second sample");
        expect(PENDING, drive(p, near(499)), "too short even after three samples");
        expect(WARN, drive(p, near(500)), "confirmed once");
        expect(ACTIVE, drive(p, near(600)), "still close");
        expect(ACTIVE, drive(p, car(700, 10, 8.5, 0)), "threshold jitter");
        expect(ACTIVE, drive(p, car(800, 10, 12, 0)), "first outside release band");
        expect(CLEAR, drive(p, car(1200, 10, 12, 0)), "sustained separation");
        expect(PENDING, drive(p, car(1300, 10, 20, 11)), "rapid approach at longer range");
        expect(PENDING, drive(p, car(1450, 10, 18, 11)), "new episode");
        expect(WARN, drive(p, car(1600, 10, 17, 11)), "rearmed");
        p.reset();
        expect(PENDING, drive(p, near(1700)), "new session");
    }

    private static void queueEpisode() {
        for (String gear : new String[] { "D", "N" }) {
            RearProximity p = new RearProximity();
            expect(CLEAR, p.update(0, gear, car(0, 0, 1, 0), false, true), "stopped queue");
            expect(CLEAR, p.update(100, gear, car(100, 0, 2, 1), false, true), "too far");
            expect(PENDING, p.update(200, gear, car(200, 0, 1.5, 1), false, true), "closing");
            expect(PENDING, p.update(350, gear, car(350, 0, 1.35, 1), false, true), "closer");
            expect(WARN, p.update(500, gear, car(500, 0, 1.2, 1), false, true), "confirmed queue");
            expect(ACTIVE, p.update(600, gear, car(600, 0, 1.2, 0), false, true), "stopped after alert");
            expect(ACTIVE, p.update(800, gear, car(800, 0, 2.2, 0), false, true), "brief range spike");
            expect(CLEAR, p.update(1200, gear, car(1200, 0, 2.2, 0), false, true), "gap reopened");
        }
    }

    private static void stoppedQueueEpisode() {
        for (String gear : new String[] { "D", "N" }) {
            RearProximity p = new RearProximity();
            expect(CLEAR, p.update(0, gear, car(0, 0, 0.81, 0), false, true), "just outside");
            for (long t = 300; t <= 1200; t += 300) {
                expect(PENDING, p.update(t, gear, car(t, 0, 0.8, 0), false, true), "wait at rest");
                if (p.isActive(t)) throw new AssertionError("pending cannot speak");
            }
            expect(WARN, p.update(1500, gear, car(1500, 0, 0.8, 0), false, true), "stopped 1.2 s");
            if (p.isActive(1499) || !p.isActive(1900) || p.isActive(1901)) {
                throw new AssertionError("active time bounds");
            }
            for (long t = 1800; t <= 6000; t += 300) {
                double gap = (t % 1200 == 0) ? 2.1 : 0.78;
                expect(ACTIVE, p.update(t, gear, car(t, 0, gap, 0), false, true), "no repeats");
            }
            p.reset();
            if (p.isActive(6000)) throw new AssertionError("reset cancels alert");
        }
    }

    private static void modeGates() {
        RearProximity p = new RearProximity();
        for (String gear : new String[] { "P", "R", "N", null, "UNAVAILABLE" }) {
            expect(UNAVAILABLE, p.update(0, gear, near(0), true, true), "moving in " + gear);
        }
        Frame stopped = car(0, 0, 1, 1);
        for (String gear : new String[] { "P", "R", null }) {
            expect(UNAVAILABLE, p.update(0, gear, stopped, true, true), "stationary in " + gear);
        }
        expect(UNAVAILABLE, p.update(0, "D", stopped, true, false), "queue off");
        expect(UNAVAILABLE, p.update(0, "D", near(0), false, true), "driving off");
        expect(PENDING, drive(p, near(0)), "valid gear");
        expect(PENDING, drive(p, near(150)), "second frame");
        expect(UNAVAILABLE, p.update(200, "R", stopped, true, true), "reverse cancels pending");
        expect(PENDING, drive(p, near(300)), "returning to drive requires new evidence");
        expect(PENDING, drive(p, near(450)), "second frame again");
        expect(PENDING, drive(p, car(600, 1, 1, 0.5)), "queue cannot inherit driving evidence");
    }

    private static void targetContinuity() {
        RearProximity p = new RearProximity();
        expect(PENDING, drive(p, near(0)), "target 1");
        expect(PENDING, drive(p, near(150)), "target 1 second");
        expect(PENDING, drive(p, track(300, Source.REAR_RADAR, 2, true, true)), "new id");
        expect(PENDING, drive(p, track(450, Source.REAR_RADAR, 2, true, true)), "new id second");
        expect(PENDING, drive(p, track(600, Source.CALIBRATED_360, 2, true, true)), "new source");
        expect(CLEAR, drive(p, track(750, Source.CALIBRATED_360, 2, false, true)), "adjacent lane");
        expect(CLEAR, drive(p, track(900, Source.FUSED, 2, true, false)), "roadside object");
        expect(PENDING, drive(p, track(1050, Source.FUSED, 2, true, true)), "new valid target");
    }

    private static void staleAndDuplicateSamples() {
        RearProximity p = new RearProximity();
        expect(PENDING, drive(p, near(0)), "first frame");
        expect(PENDING, drive(p, near(300)), "duration alone insufficient");
        expect(PENDING, p.update(320, "D", near(300), true, true), "duplicate");
        expect(PENDING, p.update(330, "D", near(200), true, true), "out of order");
        expect(WARN, drive(p, near(350)), "new third observation");
        expect(ACTIVE, p.update(400, "D", near(350), true, true), "replaying WARN");
        expect(UNAVAILABLE, p.update(751, "D", near(350), true, true), "stale");
        expect(PENDING, drive(p, near(800)), "recovered");
        expect(PENDING, drive(p, near(950)), "fresh again");
        expect(PENDING, drive(p, near(1351)), "missing interval");
        expect(UNAVAILABLE, drive(p, near(0)), "clock rolled back");
        expect(UNAVAILABLE, p.update(1400, "D", near(1401), true, true), "future");
        expect(UNAVAILABLE, p.update(1500, "D", null, true, true), "no data");
    }

    private static void invalidSamples() {
        RearProximity p = new RearProximity();
        Frame[] invalid = {
                track(0, null, 1, true, true), track(0, Source.FUSED, -1, true, true),
                new Frame(Source.FUSED, 0, 1, 10, 5, 1, false, true, true),
                near(-1), car(0, -1, 1, 1), car(0, Double.NaN, 1, 1),
                car(0, 10, 0, 1), car(0, 10, Double.NaN, 1),
                car(0, 10, 2, Double.POSITIVE_INFINITY), car(0, 10, 2, Double.NaN)
        };
        for (Frame frame : invalid) expect(UNAVAILABLE, drive(p, frame), "invalid input");
    }

    private static Result drive(RearProximity p, Frame frame) {
        return p.update(frame.sampledAtMs, "D", frame, true, true);
    }

    private static Frame near(long t) { return car(t, 10, 7, 0); }

    private static Frame car(long t, double speed, double distance, double closing) {
        return new Frame(Source.REAR_RADAR, t, 1, speed, distance, closing, true, true, true);
    }

    private static Frame track(long t, Source source, long id, boolean sameLane, boolean vehicle) {
        return new Frame(source, t, id, 10, 7, 0, true, sameLane, vehicle);
    }

    private static void expect(Result expected, Result actual, String message) {
        if (expected != actual) throw new AssertionError(message + ": expected " + expected + ", got " + actual);
    }
}
