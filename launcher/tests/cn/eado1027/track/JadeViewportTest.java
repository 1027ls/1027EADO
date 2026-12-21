package cn.eado1027.track;

public final class JadeViewportTest {
    public static void main(String[] args) {
        JadeViewport v = new JadeViewport();
        int cases = 0;
        for (int[] panel : new int[][]{{1122,1080},{1046,720},{720,1020},{720,480},{1920,720},{601,421}}) {
            int w = panel[0], h = panel[1];
            for (int[] image : new int[][]{{800,480},{480,800},{400,400},{1080,1040},{540,1040},{1541,331}}) {
                for (boolean route : new boolean[]{true,false}) {
                    for (boolean quiet : new boolean[]{true,false}) {
                        for (int drag : new int[]{-10000,0,10000}) {
                            v.fit(w,h,image[0],image[1],route,quiet,drag,-drag);
                            float x=v.left+v.panX, y=v.top+v.panY;
                            check(Math.abs(v.width/v.height-(float)image[0]/image[1])<.001f);
                            check(Math.abs(v.width-w)<.01f || Math.abs(v.height-h)<.01f);
                            if (route) {
                                check(x>=0 && y>=0 && x+v.width<=w+.01f && y+v.height<=h+.01f);
                                check(v.panX==0 && v.panY==0);
                            } else {
                                check(x<=.01f && y<=.01f && x+v.width>=w-.01f && y+v.height>=h-.01f);
                                if (drag==0) {
                                    float anchor = quiet ? .5f : .64f;
                                    check(Math.abs(x+v.width*.5f-w*.5f)<.01f);
                                    check(Math.abs(y+v.height*anchor-h*anchor)<.01f);
                                }
                            }
                            cases++;
                        }
                    }
                }
            }
        }
        System.out.println("JadeViewport: " + cases + " browse, cruise, guidance and drag cases passed");
        check(JadePlate.valid("京B12345") && JadePlate.valid("沪CD12345"));
        check(!JadePlate.valid("") && !JadePlate.valid("粤1AB123") && !JadePlate.valid("京A1234567"));
        check("京B·12345".equals(JadePlate.format("京B12345")));
    }
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}
