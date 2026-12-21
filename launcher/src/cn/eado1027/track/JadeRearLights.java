package cn.eado1027.track;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/** Shared lens contours in studio pixels. Keep the badge, panel gaps and body paint unlit. */
final class JadeRearLights {
    private final Path guides = new Path(), bridge = new Path(), lenses = new Path();
    private final Path left = new Path(), right = new Path(), reverse = new Path();

    JadeRearLights() {
        // Outer and inner sections are separated by the boot lid on each side.
        guides.moveTo(138,439); guides.quadTo(135,424,137,418);
        guides.quadTo(142,416,150,419);
        guides.moveTo(157,419); guides.lineTo(195,423);
        guides.moveTo(390,420); guides.quadTo(425,418,460,414);
        guides.moveTo(472,414); guides.quadTo(505,410,541,408);
        guides.quadTo(536,412,533,425);
        guides.quadTo(531,434,522,434); guides.lineTo(511,434);
        guides.moveTo(541,408); guides.lineTo(582,405);
        bridge.moveTo(199,422); bridge.lineTo(264,421);
        bridge.moveTo(302,420.5f); bridge.lineTo(388,420);

        left.moveTo(141,427); left.lineTo(149,427);
        left.moveTo(159,427); left.lineTo(183,428);
        right.moveTo(399,426); right.lineTo(455,424);
        right.moveTo(474,421); right.lineTo(517,420);

        reverse.moveTo(160,437); reverse.lineTo(179,436);
        reverse.moveTo(405,434); reverse.lineTo(453,435);

        lenses.moveTo(135,418); lenses.lineTo(151,416); lenses.lineTo(153,441);
        lenses.lineTo(138,442); lenses.close();
        lenses.moveTo(155,416); lenses.lineTo(199,422);
        lenses.quadTo(190,436,157,438); lenses.close();
        lenses.moveTo(386,420); lenses.lineTo(462,411); lenses.lineTo(459,436);
        lenses.quadTo(405,434,398,429); lenses.close();
        lenses.moveTo(469,412); lenses.lineTo(589,404);
        lenses.quadTo(550,411,542,425); lenses.quadTo(534,443,507,436);
        lenses.lineTo(467,435); lenses.close();
    }

    private static void line(Canvas c, Paint p, Path path, float width, int color) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        p.setStrokeWidth(width);
        c.drawPath(path,p);
        p.setStyle(Paint.Style.FILL);
    }

    void position(Canvas c, Paint p, boolean night) {
        if (!night) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xa3510412);
            c.drawPath(lenses,p);
            line(c,p,guides,3,0x7d470812);
            line(c,p,bridge,2,0x7d470812);
            return;
        }
        line(c,p,bridge,1.6f,0xe9e6323c);
        line(c,p,guides,5,0xc2ff1126);
        line(c,p,guides,2.2f,0xffff7863);
    }

    void signals(Canvas c, Paint p, boolean braking, boolean reversing, int lit) {
        if (braking) {
            brake(c,p,left);
            brake(c,p,right);
        }
        if (reversing) {
            line(c,p,reverse,4.5f,0xffe9ffff);
            line(c,p,reverse,2,0xffffffff);
        }
        if ((lit & JadeSignal.LEFT)!=0) flash(c,p,left);
        if ((lit & JadeSignal.RIGHT)!=0) flash(c,p,right);
    }

    private static void brake(Canvas c, Paint p, Path path) {
        line(c,p,path,6,0xfffa182a);
        line(c,p,path,2.6f,0xffff9b84);
    }

    private static void flash(Canvas c, Paint p, Path path) {
        line(c,p,path,7,0xffff9307);
        line(c,p,path,3,0xffffed94);
    }
}
