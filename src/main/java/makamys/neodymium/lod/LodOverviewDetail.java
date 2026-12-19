package makamys.neodymium.lod;

/** Spend overview detail in screen space; a narrow zoom lens restores the original fine target. */
final class LodOverviewDetail {
    static final String POLICY="apparent-altitude-full-world-relief-and-flight-v6";
    static final int AUTO_DETAIL = 128;
    private static final int WORLD_OVERVIEW_DETAIL = 64;
    private static final double RELIEF_BLEND_FROM_PIXELS = .25;
    private static final double RELIEF_BLEND_TO_PIXELS = .0625;
    private static final double LOW_ALTITUDE_FULL_WORLD_DETAIL = 128;
    private static final double FLIGHT_DETAIL_CAP_ZOOM = 4;
    private static final double FULL_DETAIL_RESTORE_ZOOM = 16;

    static double blend(double altitudeGap,double projectionScale){
        if(!Double.isFinite(altitudeGap)||!Double.isFinite(projectionScale)||altitudeGap<=0||projectionScale<=0)return 0;
        double apparentAltitude=altitudeGap/Math.max(.25,projectionScale);
        return smooth(Math.log(apparentAltitude/8192)/Math.log(4));
    }
    static double fullWorldAutoCeiling(double reliefPixels, double zoom) {
        // Leave the typical overview and all manual targets intact. Treat the ultra-wide
        // view as an overview only until the player starts to magnify its terrain.
        if (!(reliefPixels >= 0) || !(zoom >= 1)) return AUTO_DETAIL;
        double negligibleRelief = smooth((RELIEF_BLEND_FROM_PIXELS - reliefPixels)
                / (RELIEF_BLEND_FROM_PIXELS - RELIEF_BLEND_TO_PIXELS));
        double wideLens = smooth(2 - zoom);
        return AUTO_DETAIL + (WORLD_OVERVIEW_DETAIL - AUTO_DETAIL) * negligibleRelief * wideLens;
    }

    static double quality(double fineQuality, double altitudeGap, double projectionScale, double ceiling) {
        if (fineQuality <= ceiling) return fineQuality;
        return fineQuality + (ceiling - fineQuality) * blend(altitudeGap, projectionScale);
    }

    /** Reduce low-altitude Full World far demand at wide zoom, then smoothly restore it. */
    static double fullWorldFlightFarQuality(double quality,double altitudeGap,double zoom) {
        if(!(quality>0)||!Double.isFinite(altitudeGap)||!Double.isFinite(zoom)||altitudeGap<0||zoom<1)return quality;
        double lowAltitude=1-smooth((altitudeGap-2048)/6144);
        double wideLens=1-smooth(zoom-1);
        double unzoomedQuality=quality*(1-.90*lowAltitude*wideLens);
        double capBlend=1-smooth((zoom-FLIGHT_DETAIL_CAP_ZOOM)/(FULL_DETAIL_RESTORE_ZOOM-FLIGHT_DETAIL_CAP_ZOOM));
        double target=Math.min(unzoomedQuality,LOW_ALTITUDE_FULL_WORLD_DETAIL);
        double lowZoomQuality=unzoomedQuality+(target-unzoomedQuality)*lowAltitude*capBlend;
        return lowZoomQuality;
    }

    private static double smooth(double fraction) {
        double t = Math.max(0, Math.min(1, fraction));
        return t*t*(3-2*t);
    }
    private LodOverviewDetail(){}
}
