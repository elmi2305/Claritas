package makamys.neodymium.lod;

/** Low flight and surface play spend refinement on nearby visible terrain first. */
final class LodLoadingPriority {
    static final String POLICY="surface-visible-bounds-v2";
    static boolean nearFirst(double altitudeGap,double zoom){return altitudeGap<=2048&&zoom<=1.05;}
    static boolean lowAltitudeZoom(double altitudeGap,double zoom){return altitudeGap<=2048&&zoom>1.05;}
    static double priority(double distance,double focus,boolean nearFirst){
        if(!Double.isFinite(focus))return Double.POSITIVE_INFINITY;
        return nearFirst?distance+Math.min(4,focus)*.0001:focus*1_000_000+distance*.01;
    }
    /** An explicit horizontal-detail policy for a whole world-height band only a few pixels tall. */
    static double horizonQuality(double fine,double pixels,double distance,double altitudeGap){
        if(fine<=64||distance<=2048||altitudeGap>2048||!Double.isFinite(pixels))return fine;
        double t=Math.max(0,Math.min(1,(8-pixels)/6));t=t*t*(3-2*t);
        return fine+(64-fine)*t;
    }
    private LodLoadingPriority(){}
}
