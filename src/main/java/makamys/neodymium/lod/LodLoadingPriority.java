package makamys.neodymium.lod;

/** Outward-from-player unzoomed refinement, gaze-focused zoom refinement, and grazing-horizon detail scaling. */
final class LodLoadingPriority {
    static final String POLICY="outward-unzoomed-and-grazing-horizon-v3";
    static boolean nearFirst(double altitudeGap,double zoom){return zoom<=1.05;}
    static boolean lowAltitudeZoom(double altitudeGap,double zoom){return altitudeGap<=2048&&zoom>1.05;}
    static double priority(double distance,double focus,boolean nearFirst){
        if(!Double.isFinite(focus))return Double.POSITIVE_INFINITY;
        return nearFirst?distance+Math.min(4,focus)*.0001:focus*1_000_000+distance*.01;
    }
    /** An explicit horizontal-detail policy for grazing horizon bands. */
    static double horizonQuality(double fine,double pixels,double distance,double altitudeGap){
        return horizonQuality(fine,pixels,distance,altitudeGap,1.0);
    }
    static double horizonQuality(double fine,double pixels,double distance,double altitudeGap,double zoom){
        if(fine<=12||distance<=2048||!Double.isFinite(distance))return fine;
        if(altitudeGap<=2048){
            if(!Double.isFinite(pixels))return fine;
            double result=fine;
            if(fine>64){
                double t=smooth((8-pixels)/6);
                result=fine+(64-fine)*t;
            }
            if(pixels<2.0&&distance>8192){
                double zoomBlend=1-smooth((zoom-1)/15);
                double deep=smooth((2.0-pixels)/1.75)*smooth((distance-8192)/24576);
                double floor=Math.min(result,16);
                result=result+(floor-result)*deep*zoomBlend;
            }
            return result;
        }
        if(distance<=altitudeGap*2.0)return fine;
        double zoomBlend=1-smooth((zoom-1)/15);
        if(zoomBlend<=0)return fine;
        double sinTheta=altitudeGap/Math.hypot(distance,altitudeGap);
        double grazingBlend=smooth((distance/altitudeGap-2.0)/2.0);
        double target=Math.min(fine,Math.max(12.0,fine*Math.sqrt(sinTheta)));
        return fine+(target-fine)*grazingBlend*zoomBlend;
    }
    private static double smooth(double fraction){
        double t=Math.max(0,Math.min(1,fraction));
        return t*t*(3-2*t);
    }
    private LodLoadingPriority(){}
}
