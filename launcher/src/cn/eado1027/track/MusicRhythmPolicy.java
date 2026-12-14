package cn.eado1027.track;

/** Pure interpretation of Android Visualizer buffers; no synthetic rhythm source. */
public final class MusicRhythmPolicy {
    public static final int BAND_COUNT = 24;
    public static final long CAPTURE_FRESH_MS = 350L;
    public static final long POLL_AFTER_MS = 1500L;
    public static final float MIN_WAVEFORM_RMS = 0.004f;
    private static final double LOW_HZ = 30.0;

    private MusicRhythmPolicy() { }

    public static final class Spectrum {
        public final float[] bands;
        public final float rms;
        public final boolean hasSignal;
        private Spectrum(float[] bands, float rms, boolean signal) {
            this.bands = bands;
            this.rms = rms;
            this.hasSignal = signal;
        }
    }

    /** The Visualizer sampling rate is milliHertz; FFT components are signed bytes. */
    public static Spectrum fft(byte[] capture, int samplingRateMilliHz) {
        float[] bands = new float[BAND_COUNT];
        if (capture == null || capture.length < 4
                || (capture.length & (capture.length - 1)) != 0
                || samplingRateMilliHz <= 0) return new Spectrum(bands, 0f, false);
        double samplingHz = samplingRateMilliHz / 1000.0;
        double highHz = Math.min(16000.0, samplingHz * 0.5);
        if (highHz <= LOW_HZ) return new Spectrum(bands, 0f, false);
        // Keep physical band boundaries stable when a device changes sample rate.
        double logarithmicRange = Math.log(16000.0 / LOW_HZ);
        double[] energy = new double[BAND_COUNT];
        int[] counts = new int[BAND_COUNT];
        double total = 0.0, peak = 0.0;
        int included = 0;
        // Byte 0 is DC and byte 1 is Nyquist, not the first complex sample.
        for (int bin = 1; bin < capture.length / 2; bin++) {
            double hz = bin * samplingHz / capture.length;
            if (hz < LOW_HZ || hz > highHz) continue;
            int group = Math.min(BAND_COUNT - 1,
                    Math.max(0, (int) (Math.log(hz / LOW_HZ) / logarithmicRange * BAND_COUNT)));
            double magnitude = Math.min(1.0,
                    Math.hypot(capture[bin * 2], capture[bin * 2 + 1]) / 128.0);
            double power = magnitude * magnitude;
            energy[group] += power;
            counts[group]++;
            total += power;
            included++;
            peak = Math.max(peak, magnitude);
        }
        for (int i = 0; i < BAND_COUNT; i++) {
            double magnitude = counts[i] == 0 ? 0.0 : Math.sqrt(energy[i] / counts[i]);
            bands[i] = displayLevel((float) magnitude);
        }
        // Logarithmic display bands can be narrower than the FFT resolution:
        // for 1024 samples at 44.1kHz, bins 43Hz/86Hz land in groups 1/4,
        // leaving groups 2/3 without any sample. Resample ONLY these missing
        // buckets from real neighboring buckets. A measured zero remains zero.
        int highestDisplayBand = Math.min(BAND_COUNT - 1,
                Math.max(0, (int)(Math.log(highHz / LOW_HZ) / logarithmicRange * BAND_COUNT)));
        for (int i = 0; i <= highestDisplayBand; i++) {
            if (counts[i] != 0) continue;
            int left = i - 1, right = i + 1;
            while (left >= 0 && counts[left] == 0) left--;
            while (right <= highestDisplayBand && counts[right] == 0) right++;
            if (left >= 0 && right <= highestDisplayBand) {
                float amount = (i - left) / (float)(right - left);
                bands[i] = bands[left] + (bands[right] - bands[left]) * amount;
            } else if (left >= 0) bands[i] = bands[left];
            else if (right <= highestDisplayBand) bands[i] = bands[right];
            // Buckets above the device Nyquist remain unavailable/zero.
        }
        float rms = included == 0 ? 0f : (float) Math.sqrt(total / included);
        return new Spectrum(bands, clamp(rms), peak >= 2.0 / 128.0);
    }

    /** Unsigned 8-bit waveform; remove DC so all-0 and all-128 buffers are silence. */
    public static float waveformRms(byte[] capture) {
        if (capture == null || capture.length < 4) return 0f;
        double mean = 0.0;
        for (byte value : capture) mean += value & 255;
        mean /= capture.length;
        double energy = 0.0;
        for (byte value : capture) {
            double centered = ((value & 255) - mean) / 128.0;
            energy += centered * centered;
        }
        return clamp((float) Math.sqrt(energy / capture.length));
    }

    /** Twenty-four measured time windows, used when a ROM omits or quantizes FFT callbacks.
     * These are waveform energy bands, not invented frequency bins or a synthetic equalizer.
     */
    public static Spectrum waveform(byte[] capture) {
        float[] bands = new float[BAND_COUNT];
        float rms = waveformRms(capture);
        if (capture == null || capture.length < 4 || rms < MIN_WAVEFORM_RMS)
            return new Spectrum(bands, rms, false);
        double mean = 0;
        for (byte value : capture) mean += value & 255;
        mean /= capture.length;
        for (int band = 0; band < BAND_COUNT; band++) {
            int start = band * capture.length / BAND_COUNT, end = (band + 1) * capture.length / BAND_COUNT;
            double energy = 0;
            for (int index = start; index < end; index++) {
                double centered = ((capture[index] & 255) - mean) / 128.0;
                energy += centered * centered;
            }
            bands[band] = end > start ? displayLevel((float) Math.sqrt(energy / (end - start))) : 0f;
        }
        return new Spectrum(bands, rms, true);
    }

    public static final class Capture {
        public final Spectrum spectrum;
        public final boolean fromFft;
        private Capture(Spectrum spectrum, boolean fft) { this.spectrum = spectrum; this.fromFft = fft; }
    }

    /** Fresh real FFT wins; a real nonzero waveform remains useful without FFT. */
    public static Capture choose(Spectrum waveform, long waveformAt, Spectrum fft, long fftAt, long now) {
        if (fft != null && fft.hasSignal && fresh(fftAt, now)) return new Capture(fft, true);
        if (waveform != null && waveform.hasSignal && fresh(waveformAt, now)) return new Capture(waveform, false);
        return new Capture(new Spectrum(new float[BAND_COUNT], 0f, false), false);
    }

    public static boolean shouldPoll(long opened, long lastCallback, long now) {
        return opened >= 0 && now >= opened && now - opened >= POLL_AFTER_MS
                && (lastCallback <= 0 || (now >= lastCallback && now - lastCallback >= POLL_AFTER_MS));
    }

    /** Unknown playback must still be backed by a real Frame produced by the controller. */
    public static boolean mayRender(boolean selectedPackage, boolean playingKnown, boolean playing) {
        return selectedPackage && (!playingKnown || playing);
    }

    private static boolean fresh(long observed, long now) {
        return observed > 0 && observed <= now + 100 && now - observed <= CAPTURE_FRESH_MS;
    }

    /** Nonlinear display response only; zero measured amplitude stays exactly zero. */
    public static float displayLevel(float measured) {
        return (float) Math.sqrt(clamp(measured));
    }

    /** Lift quiet measured beats on the display, with zero and full scale fixed. */
    public static float visibleMagnitude(float energy) {
        float level = displayLevel(energy);
        return level + .90f * level * (1f - level);
    }

    public static float clamp(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return 0f;
        return Math.max(0f, Math.min(1f, value));
    }

    public static int captureSize(int minimum, int maximum) {
        if (minimum <= 0 || maximum < minimum) return 0;
        int size = Integer.highestOneBit(Math.min(1024, maximum));
        if (size < minimum || size <= 0) return 0;
        return size;
    }
}
