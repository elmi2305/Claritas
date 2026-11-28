package makamys.neodymium.lod;

/** Spend overview detail in screen space; a narrow zoom lens restores the original fine target. */
final class LodOverviewDetail {
    static final String POLICY="apparent-altitude-pixels-v1";
    static final int AUTO_DETAIL = 128;
    static double blend(double altitudeGap,double projectionScale){
        if(!Double.isFinite(altitudeGap)||!Double.isFinite(projectionScale)||altitudeGap<=0||projectionScale<=0)return 0;
        double apparentAltitude=altitudeGap/Math.max(.25,projectionScale);
        double t=Math.max(0,Math.min(1,Math.log(apparentAltitude/8192)/Math.log(4)));
        return t*t*(3-2*t);
    }
    static double quality(double fineQuality, double altitudeGap, double projectionScale, int satelliteDetail) {
        int ceiling = satelliteDetail == 0 ? AUTO_DETAIL : satelliteDetail;
        if (fineQuality <= ceiling) return fineQuality;
        return fineQuality + (ceiling - fineQuality) * blend(altitudeGap, projectionScale);
    }
    private LodOverviewDetail(){}
}
