package dev.rikumi.flymemod;

import android.graphics.Path;
import android.graphics.RectF;

/** Native Flyme-style curvature with the same circular core and unchanged card bounds. */
final class NotificationCornerPath {
    private static final float SMOOTHNESS = .2f;
    private static final float A = (float) (1 - Math.tan(Math.toRadians(15)));
    private static final float B = (float) (1 - Math.sqrt(.5) * (1 + Math.tan(Math.toRadians(14))));
    private static final float C = (float) (1 - Math.sqrt(.5) * (1 - Math.tan(Math.toRadians(14))));
    static final float DIAGONAL = (float) (1 - Math.sqrt(.5));
    final Path path = new Path();
    private final RectF arc = new RectF();
    private float left = Float.NaN, top, right, bottom, topRadius, bottomRadius;

    Path update(float l, float t, float r, float b, float rt, float rb) {
        rt = Math.max(0, Math.min(rt, Math.min(r-l, b-t)/2f));
        rb = Math.max(0, Math.min(rb, Math.min(r-l, b-t)/2f));
        if (left == l && top == t && right == r && bottom == b && topRadius == rt && bottomRadius == rb)
            return path;
        left=l; top=t; right=r; bottom=b; topRadius=rt; bottomRadius=rb;
        path.reset();
        if (r <= l || b <= t) return path;
        float st = smoothing(rt, r-l, b-t), sb = smoothing(rb, r-l, b-t);
        path.moveTo(l, t + rt*(1+st));
        corner(l,t,rt,st,0);
        path.lineTo(r-rt*(1+st),t);
        corner(r,t,rt,st,1);
        path.lineTo(r,b-rb*(1+sb));
        corner(r,b,rb,sb,2);
        path.lineTo(l+rb*(1+sb),b);
        corner(l,b,rb,sb,3);
        path.close();
        return path;
    }

    static float smoothing(float radius, float width, float height) {
        return radius <= 0 ? 0 : Math.max(0, Math.min(SMOOTHNESS,
                Math.min(width,height)/(2*radius)-1));
    }

    private void corner(float x, float y, float radius, float smoothness, int corner) {
        if (radius <= 0) { path.lineTo(x,y); return; }
        if (smoothness <= 0) {
            float l = corner == 0 || corner == 3 ? x : x-2*radius;
            float t = corner < 2 ? y : y-2*radius;
            arc.set(l,t,l+2*radius,t+2*radius);
            path.arcTo(arc, (180+90*corner)%360,90);
            return;
        }
        float a=A*radius, b=B*radius, c=C*radius, d=DIAGONAL*radius, extent=(1+smoothness)*radius;
        cubic(x,y,corner,0,a,b,c,d,d);
        cubic(x,y,corner,c,b,a,0,extent,0);
    }

    private void cubic(float x, float y, int corner, float x1, float y1, float x2, float y2, float x3, float y3) {
        switch (corner) {
            case 0 -> path.cubicTo(x+x1,y+y1,x+x2,y+y2,x+x3,y+y3);
            case 1 -> path.cubicTo(x-y1,y+x1,x-y2,y+x2,x-y3,y+x3);
            case 2 -> path.cubicTo(x-x1,y-y1,x-x2,y-y2,x-x3,y-y3);
            case 3 -> path.cubicTo(x+y1,y-x1,x+y2,y-x2,x+y3,y-x3);
        }
    }
}
