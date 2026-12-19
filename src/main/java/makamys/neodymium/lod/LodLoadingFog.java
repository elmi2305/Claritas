package makamys.neodymium.lod;

/** Smooths the drawable terrain boundary over time while keeping native terrain clear. */
final class LodLoadingFog {
    private long lastUpdate;
    private float end;
    private float nativeExtent;
    private float target;

    void advance(long now,float radius,float coverage,float readyNativeExtent,boolean fullWorld) {
        nativeExtent=readyNativeExtent;
        target=Math.min(radius,Math.max(coverage,Math.max(64f,nativeExtent+32f)));
        if(lastUpdate==0) {
            end=target;
        } else if(end!=target) {
            float dt=Math.min(.1f,(now-lastUpdate)/1e9f);
            if(target<end) {
                end=Math.max(target,end-Math.max(192f,end*4f)*dt);
            } else {
                // A complete cached square can appear while the old frontier
                // is still local. Reveal it in about a second at any radius.
                float minimumSpeed=fullWorld&&coverage>=radius?radius:96f;
                end=Math.min(target,end+Math.max(minimumSpeed,end)*dt);
            }
        }
        lastUpdate=now;
    }

    float end(){return end;}
    float target(){return target;}

    static float movedFrontier(float frontier,float radius,boolean fullWorld,double dx,double dz) {
        // A complete legal square is independent of camera position. An
        // incomplete frontier still moves closer by at most the displacement.
        if(fullWorld&&frontier>=radius)return radius;
        return Math.max(0,frontier-(float)Math.hypot(dx,dz));
    }

    /** A finite square has no circular fog edge after all its terrain is covered. */
    float fullWorldLinearStrength(boolean enabled,float radius) {
        if(!enabled)return 0;
        if(target<radius)return 1;
        return Math.max(0,Math.min(1,(radius-end)/(radius*.125f)));
    }

    float start() {
        return Math.max(end*.25f,Math.min(nativeExtent,end-8f));
    }
}
