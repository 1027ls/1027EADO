package cn.eado1027.track;

import java.util.Arrays;

public final class MusicRhythmPolicyTest {
    private static int checks;
    public static void main(String[] args) {
        quiet(MusicRhythmPolicy.fft(null, 44100000));
        quiet(MusicRhythmPolicy.fft(new byte[0], 44100000));
        quiet(MusicRhythmPolicy.fft(new byte[7], 44100000));
        quiet(MusicRhythmPolicy.fft(new byte[1024], 44100000));
        quiet(MusicRhythmPolicy.fft(new byte[1024], 0));
        quiet(MusicRhythmPolicy.fft(new byte[1024], -1));
        byte[] dc = new byte[1024]; dc[0] = 127; dc[1] = -128;
        quiet(MusicRhythmPolicy.fft(dc, 44100000));
        byte[] low = new byte[1024], high = new byte[1024];
        low[23 * 2] = 100; high[180 * 2 + 1] = -100;
        MusicRhythmPolicy.Spectrum lo = MusicRhythmPolicy.fft(low, 44100000);
        MusicRhythmPolicy.Spectrum hi = MusicRhythmPolicy.fft(high, 44100000);
        require(lo.hasSignal && hi.hasSignal, "signed real/imaginary signals are recognized");
        require(peak(lo.bands) < peak(hi.bands), "frequency increases toward higher bands");
        require(lo.bands.length == 24 && hi.bands.length == 24, "exactly 24 bands");
        require(lo.rms > 0 && hi.rms > 0, "real FFT energy is positive");
        byte[] equivalent = new byte[512]; equivalent[23 * 2] = 100;
        require(peak(lo.bands) == peak(MusicRhythmPolicy.fft(equivalent, 22050000).bands),
                "milliHertz and FFT length preserve physical frequency");
        byte[] broadband = new byte[1024];
        for (int bin = 1; bin < broadband.length / 2; bin++) broadband[bin * 2] = 64;
        MusicRhythmPolicy.Spectrum continuous = MusicRhythmPolicy.fft(broadband, 44100000);
        for (int band = 0; band < 24; band++)
            require(continuous.bands[band] > 0f, "real broadband has no permanent empty log bucket " + band);
        near(continuous.rms, .5f, .000001f, "display interpolation does not add physical FFT energy");
        broadband[2] = 0; // 43Hz is sampled in group1; groups2/3 have NO FFT sample.
        MusicRhythmPolicy.Spectrum notched = MusicRhythmPolicy.fft(broadband, 44100000);
        require(notched.bands[1] == 0f, "sampled silent bucket remains exactly zero");
        require(notched.bands[2] > 0f && notched.bands[3] > notched.bands[2]
                        && notched.bands[3] < notched.bands[4],
                "only missing buckets interpolate between the measured silent/loud neighbors");
        MusicRhythmPolicy.Spectrum lowRate = MusicRhythmPolicy.fft(broadband, 16000000);
        require(lowRate.bands[22] == 0f && lowRate.bands[23] == 0f,
                "frequencies beyond device Nyquist are not invented");
        byte[] unsigned = new byte[1024]; Arrays.fill(unsigned, (byte) -128);
        near(MusicRhythmPolicy.waveformRms(unsigned), 0f, .000001f, "unsigned midpoint is silence");
        near(MusicRhythmPolicy.waveformRms(new byte[1024]), 0f, .000001f, "all-zero fallback has no false DC energy");
        near(MusicRhythmPolicy.waveformRms(null), 0f, .000001f, "null waveform");
        byte[] tone = new byte[1024];
        for (int i = 0; i < tone.length; i++) tone[i] = (byte) Math.round(128 + 64 * Math.sin(i * Math.PI / 16));
        near(MusicRhythmPolicy.waveformRms(tone), (float) (.5 / Math.sqrt(2)), .006f,
                "unsigned sine produces expected physical RMS");
        require(MusicRhythmPolicy.displayLevel(0) == 0, "display mapping does not invent silence energy");
        require(MusicRhythmPolicy.displayLevel(.01f) < MusicRhythmPolicy.displayLevel(.25f), "louder audio maps higher");
        require(MusicRhythmPolicy.visibleMagnitude(0f) == 0f && MusicRhythmPolicy.visibleMagnitude(1f) == 1f,
                "drawing gain preserves silence and full scale");
        require(MusicRhythmPolicy.visibleMagnitude(.04f) > .32f, "quiet beats use more of the drawing area");
        float previous = 0f;
        for (int sample = 1; sample <= 100; sample++) {
            float magnitude = MusicRhythmPolicy.visibleMagnitude(sample / 100f);
            require(magnitude > previous && magnitude <= 1f, "amplified drawing retains loudness differences");
            previous = magnitude;
        }
        require(MusicRhythmPolicy.clamp(Float.NaN) == 0 && MusicRhythmPolicy.clamp(Float.POSITIVE_INFINITY) == 0,
                "non-finite values cannot reach drawing");
        require(MusicRhythmPolicy.clamp(-1f) == 0 && MusicRhythmPolicy.clamp(2f) == 1f, "range clamp");
        require(MusicRhythmPolicy.captureSize(128, 2048) == 1024, "bounded native capture size");
        require(MusicRhythmPolicy.captureSize(128, 256) == 256, "small device capture range");
        require(MusicRhythmPolicy.captureSize(2048, 4096) == 0, "unsupported large minimum is explicit");
        require(MusicRhythmPolicy.captureSize(0, 1024) == 0 && MusicRhythmPolicy.captureSize(512, 128) == 0,
                "invalid native ranges rejected");
        quiet(MusicRhythmPolicy.waveform(new byte[1024]));
        quiet(MusicRhythmPolicy.waveform(unsigned));
        quiet(MusicRhythmPolicy.waveform(null));
        byte[] firstHalf = new byte[1024], secondHalf = new byte[1024], dcShift = new byte[1024];
        Arrays.fill(firstHalf, (byte) 128); Arrays.fill(secondHalf, (byte) 128); Arrays.fill(dcShift, (byte) 150);
        for (int i = 0; i < 512; i++) {
            firstHalf[i] = (byte) Math.round(128 + 64 * Math.sin(i * Math.PI / 16));
            secondHalf[i + 512] = firstHalf[i];
            dcShift[i] = (byte) Math.round(150 + 64 * Math.sin(i * Math.PI / 16));
        }
        MusicRhythmPolicy.Spectrum wave = MusicRhythmPolicy.waveform(firstHalf);
        MusicRhythmPolicy.Spectrum reversed = MusicRhythmPolicy.waveform(secondHalf);
        require(wave.hasSignal && wave.bands.length == 24, "actual waveform remains useful when FFT is missing");
        near(wave.rms, .25f, .006f, "half-length physical sine has expected global RMS");
        near(MusicRhythmPolicy.waveform(dcShift).rms, wave.rms, .0001f, "DC offset adds no invented energy");
        for (int i = 0; i < 12; i++) {
            require(wave.bands[i] > 0, "measured active time windows retain real audio energy");
            require(wave.bands[i + 12] == 0, "silent time windows stay zero rather than fabricated frequency bars");
            require(reversed.bands[i] == 0 && reversed.bands[i + 12] > 0, "moving the actual signal changes corresponding measured windows");
        }
        MusicRhythmPolicy.Capture waveOnly = MusicRhythmPolicy.choose(wave, 10000, null, 0, 10000);
        require(waveOnly.spectrum.hasSignal && !waveOnly.fromFft, "waveform-only callback produces a real frame source");
        require(MusicRhythmPolicy.choose(wave, 10000, lo, 10000, 10000).fromFft, "fresh real frequency data takes precedence");
        require(!MusicRhythmPolicy.choose(wave, 10390, lo, 10000, 10400).fromFft, "stale FFT cannot mask new waveform energy");
        quiet(MusicRhythmPolicy.choose(wave, 10000, lo, 10000, 10400).spectrum);
        quiet(MusicRhythmPolicy.choose(wave, 10101, null, 0, 10000).spectrum);
        MusicRhythmPolicy.Spectrum silentWave = MusicRhythmPolicy.waveform(unsigned);
        quiet(MusicRhythmPolicy.choose(silentWave, 10000, null, 0, 10000).spectrum);
        require(MusicRhythmPolicy.choose(wave, 25000, null, 0, 25000).spectrum.hasSignal,
                "new real sound resumes after a long silent period without fake beats");
        byte[] oneBit = new byte[1024];
        for (int i = 0; i < oneBit.length; i++) oneBit[i] = (byte) (i % 2 == 0 ? 127 : 129);
        require(MusicRhythmPolicy.waveform(oneBit).hasSignal, "real small quantized waveform is not dependent on nonzero FFT");
        require(MusicRhythmPolicy.mayRender(true, false, false), "verified real frame may render when media-session playing is unknown");
        require(!MusicRhythmPolicy.mayRender(true, true, false), "known pause remains static");
        require(MusicRhythmPolicy.mayRender(true, true, true), "confirmed playback may render");
        require(!MusicRhythmPolicy.mayRender(false, false, true), "no selected music app cannot render unrelated mixed audio");
        require(!MusicRhythmPolicy.shouldPoll(10000, 0, 11499), "allow native callbacks to start before polling");
        require(MusicRhythmPolicy.shouldPoll(10000, 0, 11500), "missing callback has bounded real-read fallback");
        require(!MusicRhythmPolicy.shouldPoll(10000, 11400, 11500), "fresh callback suppresses duplicate reads");
        require(MusicRhythmPolicy.shouldPoll(10000, 11000, 13000), "callback stall can recover through real reads");
        require(!MusicRhythmPolicy.shouldPoll(10000, 0, 9000), "clock regression cannot start polling");
        System.out.println("MusicRhythmPolicyTest: " + checks + " checks passed");
    }
    private static void quiet(MusicRhythmPolicy.Spectrum spectrum) {
        require(!spectrum.hasSignal && spectrum.rms == 0, "empty/DC/invalid data is not a signal");
        for (float band : spectrum.bands) require(band == 0, "quiet spectrum is exactly zero");
    }
    private static int peak(float[] values) {
        int at = 0;
        for (int i = 1; i < values.length; i++) if (values[i] > values[at]) at = i;
        return at;
    }
    private static void near(float actual, float expected, float tolerance, String name) {
        require(Math.abs(actual - expected) <= tolerance, name + ": " + actual);
    }
    private static void require(boolean condition, String name) {
        checks++;
        if (!condition) throw new AssertionError(name);
    }
}
