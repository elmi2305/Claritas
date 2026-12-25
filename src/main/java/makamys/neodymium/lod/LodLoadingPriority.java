package makamys.neodymium.lod;

/** Camera focus orders generation within the radial target. */
final class LodLoadingPriority {
    static final String POLICY="radial-target-visible-jobs-first-v1";
    static boolean nearFirst(double altitudeGap,double zoom){return zoom<=1.05;}
    static boolean lowAltitudeZoom(double altitudeGap,double zoom){return altitudeGap<=2048&&zoom>1.05;}
    static double priority(double distance,double focus,boolean nearFirst){
        if(!Double.isFinite(focus))return Double.POSITIVE_INFINITY;
        return nearFirst?distance+Math.min(4,focus)*.0001:focus*1_000_000+distance*.01;
    }
    private LodLoadingPriority(){}
}
