package makamys.neodymium.lod;

/** Clip-plane calculations for distant terrain. */
public final class LodClipRange {
    /** Choose a near plane below the closest geometry, even at a corner of the frustum. */
    public static float nearForDistantWorld(float original, float far, float fov, float aspect, double nearestDistance) {
        if (!(fov > 0 && fov < 180 && aspect > 0 && Float.isFinite(aspect) && far > original && Float.isFinite(far)
                && Double.isFinite(nearestDistance))) return original;
        double tangent = Math.tan(Math.toRadians(fov) * .5);
        double cornerLength = Math.hypot(1, tangent * Math.hypot(1, aspect));
        // Allow for eye offsets, camera bob, and visual geometry outside collision boxes.
        double safeDepth = (nearestDistance - 32) * .5 / cornerLength;
        return (float) Math.max(original, Math.min(far * .25, safeDepth));
    }

    static float farLowerBound(float a,float b){
        if(!Float.isFinite(a)||!Float.isFinite(b)||a>-1f||b>=0f)return Float.MAX_VALUE;
        // f = b/(a+1). Near -1, a fixed epsilon incorrectly classifies finite
        // huge projections as unusable. Expand outward in representable floats
        // instead, also allowing for GLU's float sum/difference/division steps.
        for(int i=0;i<4;++i)a=Math.nextDown(a);
        for(int i=0;i<8;++i)b=Math.nextUp(b);
        double numerator=-(double)b,denominator=-(double)a-1d;
        if(numerator<=0||denominator<=0)return 0;
        float result=(float)(numerator/denominator);
        return result>0?Math.nextDown(result):0;
    }
    private LodClipRange(){}
}
