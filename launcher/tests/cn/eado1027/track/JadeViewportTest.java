package cn.eado1027.track;

public final class JadeViewportTest {
    public static void main(String[] args) {
        JadeViewport v = new JadeViewport();
        for (int[] panel : new int[][]{{1122,1080},{1020,720},{720,1020},{720,480}}) {
            int w = panel[0], h = panel[1];
            for (int[] image : new int[][]{{800,480},{480,800},{400,400},{1080,1040},{540,1040}}) {
                for (boolean route : new boolean[]{true,false}) {
                    v.fit(w,h,image[0],image[1],route,800,-800);
                    check(Math.abs(v.width/v.height-(float)image[0]/image[1])<.001f);
                    check(v.width <= w*(route?1.0001f:1.056f) && v.height <= h*(route?1.0001f:1.056f));
                    if (route) check(v.left>=-.01f && v.top>=-.01f && v.left+v.width<=w+.01f
                            && v.top+v.height<=h+.01f && v.panX==0 && v.panY==0);
                    if (v.width<w) check(v.panX==0);
                    if (v.height<h) check(v.panY==0);
                }
            }
        }
        check(JadePlate.valid("京B12345") && JadePlate.valid("沪CD12345"));
        check(!JadePlate.valid("") && !JadePlate.valid("粤1AB123") && !JadePlate.valid("京A1234567"));
        check("京B·12345".equals(JadePlate.format("京B12345")));
    }
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}
