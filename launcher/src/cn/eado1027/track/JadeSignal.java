package cn.eado1027.track;

/** A read-only dashboard display. Speed expires independently of the last reported gear. */
final class JadeSignal {
    static final int LEFT=1, RIGHT=2, BOTH=3, REVERSE=4, STOPPED=8, MOVING=16, BRAKING=32;
    static boolean brakeLights(int flags) { return (flags & (BRAKING|STOPPED))!=0; }
    static final long GPS_LIVE=4500;
    static int gpsMotion(float kmh,int previous) {
        if (kmh>=.8f*3.6f) return MOVING;
        if (kmh<=.32f*3.6f) return STOPPED;
        return previous;
    }
    private long sampledAt=-1;
    private int motion;
    private float gps;
    long gpsAt() { return sampledAt; }
    float gpsKmh(long now) { return sampledAt>=0 && now>=sampledAt && now-sampledAt<=GPS_LIVE ? gps : -1; }

    void sample(float mps, float accuracy, long time, long now) {
        if (time<=sampledAt || now<time || now-time>GPS_LIVE || !(accuracy>0 && accuracy<=35)
                || !(mps>=0 && mps<=85)) return;
        gps=mps*3.6f;
        motion=gpsMotion(gps,sampledAt<0 || time-sampledAt>GPS_LIVE ? 0 : motion);
        sampledAt=time;
    }
    void reset() { sampledAt=-1; motion=0; }
    int flags(long now,String gear,Boolean left,Boolean right,Boolean hazard) {
        int status = sampledAt>=0 && now>=sampledAt && now-sampledAt<=GPS_LIVE ? motion : 0;
        return compose(status,gear,left,right,hazard);
    }
    static int compose(int status,String gear,Boolean left,Boolean right,Boolean hazard) {
        if ("P".equals(gear)) status=STOPPED;
        if ("R".equals(gear)) status|=REVERSE;
        if (Boolean.TRUE.equals(hazard)) return status|BOTH;
        if (Boolean.TRUE.equals(left)) status|=LEFT;
        if (Boolean.TRUE.equals(right)) status|=RIGHT;
        return status;
    }
    static int wallpaperSample(int width,int height) {
        int sample=1;
        while (width/sample>1536 || height/sample>1536 || (long)(width/sample)*(height/sample)>1100000)
            sample*=2;
        return sample;
    }
}
