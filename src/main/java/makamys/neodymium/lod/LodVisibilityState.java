package makamys.neodymium.lod;

/** Whole-list visibility reuse. Deferred horizon queries must finish before a result can be reused. */
final class LodVisibilityState {
    private boolean valid,cullHorizon;
    private Object horizon;
    private long drawRevision,geometryRevision,frustumRevision,horizonRevision;
    long builds,reuses;
    boolean reuse(long draw,long geometry,long frustum,Object skyline,long skylineRevision,boolean cull){
        boolean same=valid&&drawRevision==draw&&geometryRevision==geometry&&frustumRevision==frustum
                &&horizon==skyline&&horizonRevision==skylineRevision&&cullHorizon==cull;
        if(same)++reuses;else ++builds;return same;
    }
    void record(long draw,long geometry,long frustum,Object skyline,long skylineRevision,boolean cull,boolean complete){
        drawRevision=draw;geometryRevision=geometry;frustumRevision=frustum;horizon=skyline;
        horizonRevision=skylineRevision;cullHorizon=cull;valid=complete;
    }
}
