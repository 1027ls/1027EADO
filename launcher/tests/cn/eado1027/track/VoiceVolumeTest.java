package cn.eado1027.track;

import java.util.Arrays;

public final class VoiceVolumeTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        check(VoiceVolume.upgrade(5) == 8 && VoiceVolume.vehicle(5) == 5);
        for (int i = 1; i < 5; i++) check(VoiceVolume.upgrade(i) == i);
        check(VoiceVolume.phone(9) == 5 && VoiceVolume.vehicle(0) == 1);
        check(VoiceVolume.tagged("test", 20).equals("[v9]test[v5]"));
        for (int i = 0; i < 100; i++) {
            int level = 1 + i % 9;
            check(VoiceVolume.tagged("A", level).equals("[v" + level + "]A[v5]"));
            check(VoiceVolume.tagged("B", 8).equals("[v8]B[v5]"));
            byte[] stereo = {100,0,-100,-1};
            check(VoiceVolume.recordingGain(stereo, 8) == 1f);
            check(Arrays.equals(stereo, new byte[]{-96,0,96,-1}));
        }
        byte[] full = {0,-128,-1,127};
        check(VoiceVolume.recordingGain(full, 9) == 1f);
        check(Arrays.equals(full, new byte[]{0,-128,-1,127}));
        byte[] hot = {0,100,0,-100};
        VoiceVolume.recordingGain(hot, 9);
        check(Arrays.equals(hot, new byte[]{-1,127,1,-128}));
        check(VoiceVolume.recordingGain(hot, 2) == 0.4f);
        System.out.println("VoiceVolumeTest passed");
    }
}
