package cn.eado1027.track;

import cn.eado1027.track.MotionPolicy.Action;

public final class MotionPolicyTest {
    public static void main(String[] args) {
        parkedJitterDoesNotStart();
        startsAfterTwoCorroboratedSpeedFixes();
        canStartWithoutReportedSpeed();
        accumulatesSmallIndividualFixesWhenSpeedIsUnavailable();
        ignoresBadAccuracyAndImplausibleJump();
        parkingDoesNotEndTrip();
        doesNotStopAtTrafficLight();
        signalLossIsNotParking();
        oldStationaryEvidenceDoesNotBridgeTunnel();
        expiresUnconfirmedStartAndCanStartNextTrip();
        System.out.println("MotionPolicy: 10 checks passed");
    }

    private static void parkedJitterDoesNotStart() {
        MotionPolicy p = new MotionPolicy();
        for (int i = 0; i < 150; i++) {
            Action a = at(p, 1000L * i, i % 5 - 2, 5, Float.NaN);
            expect(Action.NONE, a, "GPS drift must not start a trip");
        }
        check(!p.isRecording(), "parked state remains idle");
    }

    private static void startsAfterTwoCorroboratedSpeedFixes() {
        MotionPolicy p = new MotionPolicy();
        expect(Action.NONE, at(p, 0, 0, 5, 0), "stationary baseline");
        expect(Action.NONE, at(p, 2_000, 12, 5, 8), "first moving observation");
        check(p.hasPendingStart(3_000), "pending active probe");
        expect(Action.NONE, at(p, 3_000, 13, 5, 8), "speed without travel is inconclusive");
        expect(Action.START, at(p, 5_000, 31, 5, 8), "confirmed movement");
        expect(Action.RECORD, at(p, 7_000, 51, 5, 10), "record moving fix");
        check(p.isRecording() && !p.hasPendingStart(), "started only once");
    }

    private static void canStartWithoutReportedSpeed() {
        MotionPolicy p = new MotionPolicy();
        expect(Action.NONE, at(p, 0, 0, 5, Float.NaN), "first fix cannot infer speed");
        expect(Action.NONE, at(p, 5_000, 38, 5, Float.NaN), "first usable displacement");
        expect(Action.START, at(p, 10_000, 81, 5, Float.NaN), "second usable displacement");
        expect(Action.RECORD, at(p, 15_000, 115, 5, Float.NaN), "distance-based moving fix");
    }

    private static void accumulatesSmallIndividualFixesWhenSpeedIsUnavailable() {
        MotionPolicy p = new MotionPolicy();
        for (int i = 0; i < 4; i++) {
            expect(Action.NONE, at(p, 1000L * i, i * 8, 4, Float.NaN), "slow individual fixes accumulate");
        }
        expect(Action.START, at(p, 4_000, 32, 4, Float.NaN), "small continuous movement starts");
    }

    private static void ignoresBadAccuracyAndImplausibleJump() {
        MotionPolicy p = freshTrip();
        expect(Action.IGNORE, at(p, 3_000, 651, 4, 14), "implausible spike");
        expect(Action.IGNORE, at(p, 4_000, 42, 80, 10), "low-accuracy result");
        expect(Action.IGNORE, at(p, 4_000, 42, Float.NaN, 10), "missing accuracy");
        expect(Action.IGNORE, at(p, 999, 41, 4, 14), "out-of-order fix");
        expect(Action.RECORD, at(p, 5_000, 60, 4, 14), "bad fixes did not poison baseline");
    }

    private static void parkingDoesNotEndTrip() {
        MotionPolicy p = freshTrip();
        for (long t = 10_000; t <= 1_810_000; t += 15_000) {
            expect(Action.NONE, at(p, t, 26, 4, 0), "parking never ends an otherwise healthy trip");
            check(!p.shouldStop(t), "not even thirty minutes of observed parking is power-off");
        }
        check(p.isRecording(), "same trip survives prolonged parking");
        expect(Action.RECORD, at(p, 1_815_000, 55, 4, 8), "continued driving remains the same trip");
    }

    private static void doesNotStopAtTrafficLight() {
        MotionPolicy p = freshTrip();
        for (long t = 10_000; t <= 115_000; t += 15_000) {
            expect(Action.NONE, at(p, t, 26, 4, 0), "red light does not stop trip");
        }
        expect(Action.RECORD, at(p, 120_000, 40, 4, 3), "same trip resumes");
        check(p.isRecording() && !p.shouldStop(190_000), "stationary timer cleared");
    }

    private static void signalLossIsNotParking() {
        MotionPolicy p = freshTrip();
        check(!p.shouldStop(4 * 60_000L), "tunnel does not stop after three minutes");
        check(!p.shouldStop(15 * 60_000L), "still waiting for signal");
        check(p.shouldStop(16 * 60_000L + 2_000), "long signal loss seals partial trip");
        check(!p.isRecording(), "signal-loss stop recorded");
    }

    private static void oldStationaryEvidenceDoesNotBridgeTunnel() {
        MotionPolicy p = freshTrip();
        expect(Action.NONE, at(p, 5_000, 26, 4, 0), "early stationary data");
        expect(Action.NONE, at(p, 190_000, 26, 4, 0), "fresh stop after blind interval isn't three minutes");
        check(!p.shouldStop(195_000), "old stationary fix expired");
        expect(Action.RECORD, at(p, 195_000, 50, 4, 6), "valid movement resumes recording");
    }

    private static void expiresUnconfirmedStartAndCanStartNextTrip() {
        MotionPolicy p = new MotionPolicy();
        expect(Action.NONE, at(p, 1_000, 0, 4, 7), "one moving fix");
        check(!p.hasPendingStart(37_000), "candidate expires without another fix");
        expect(Action.NONE, at(p, 39_000, 90, 4, 8), "no second confirmation from expired fix");
        expect(Action.START, at(p, 41_000, 120, 4, 15), "new confirmed candidate starts");
        p.reset();
        expect(Action.NONE, at(p, 42_000, 150, 4, 15), "reset clears candidate history");
    }

    private static MotionPolicy freshTrip() {
        MotionPolicy p = new MotionPolicy();
        expect(Action.NONE, at(p, 0, 0, 4, 12), "first seed fix");
        expect(Action.START, at(p, 2_000, 25, 4, 12), "second seed fix");
        return p;
    }

    private static Action at(MotionPolicy p, long t, double metres, float accuracy, float speed) {
        return p.onFix(10.0 + metres / 111_195.0, 20.5, accuracy, speed, t);
    }

    private static void expect(Action want, Action got, String label) {
        if (want != got) throw new AssertionError(label + ": expected " + want + ", got " + got);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
