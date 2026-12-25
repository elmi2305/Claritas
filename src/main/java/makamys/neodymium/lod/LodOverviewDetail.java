package makamys.neodymium.lod;

/** Ring thresholds are measured in cell widths. No camera orientation enters this policy. */
final class LodOverviewDetail {
    static final String POLICY="radial-distance-v1";
    // Keep the persisted values of the old satellite control. 224 folds into Ultra.
    static final int[] PRESETS={0,128,160,192,256,512};

    static int satelliteTarget(int setting,int quality){
        if(setting==0)setting=quality<=32?128:quality<=64?160:quality<=128?192:quality<=256?256:512;
        return switch(setting){
            case 128 -> 112;
            case 160 -> 184;
            case 192 -> 304;
            case 256 -> 504;
            default -> 832;
        };
    }

    static double blend(double altitudeGap){
        return smooth((altitudeGap-8192)/24576);
    }

    static double quality(double ground,double altitudeGap,int satellite){
        return ground+(satellite-ground)*blend(altitudeGap);
    }

    /** Unzoomed rings (zoom <= 1) are strictly 360-degree radial circles with a grazing taper.
     * Inside an active optical zoom lens (zoom > 1), magnification scales the radial ring target
     * and reach linearly without introducing view-angle or perspective-edge distortion. */
    static double ringQuality(double quality,double vertical,double distance,double zoom){
        double baseReach=Math.max(2048,vertical*1.25);
        double base=quality*Math.max(.25,Math.sqrt(baseReach/Math.max(baseReach,distance)));
        if(!(zoom>1))return base;
        double zoomedReach=baseReach*zoom;
        double zoomed=quality*zoom*Math.max(.25,Math.sqrt(zoomedReach/Math.max(zoomedReach,distance)));
        return Math.max(base,zoomed);
    }

    private static double smooth(double fraction) {
        double t = Math.max(0, Math.min(1, fraction));
        return t*t*(3-2*t);
    }
    private LodOverviewDetail(){}
}
