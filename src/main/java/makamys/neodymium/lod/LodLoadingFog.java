package makamys.neodymium.lod;

/** Smooths the drawable terrain boundary over time while keeping native terrain clear. */
final class LodLoadingFog {
    private long lastUpdate;
    private float end;
    private float nativeExtent;
    private float target;

    void advance(long now,float radius,float coverage,float readyNativeExtent) {
        nativeExtent=readyNativeExtent;
        target=Math.min(radius,Math.max(coverage,Math.max(64f,nativeExtent+32f)));
        if(lastUpdate==0) {
            end=target;
        } else if(end!=target) {
            float dt=Math.min(.1f,(now-lastUpdate)/1e9f);
            if(target<end) {
                end=Math.max(target,end-Math.max(192f,end*4f)*dt);
            } else {
                end=Math.min(target,end+Math.max(96f,end)*dt);
            }
        }
        lastUpdate=now;
    }

    float end(){return end;}
    float target(){return target;}

    float start() {
        return Math.max(end*.25f,Math.min(nativeExtent,end-8f));
    }
}
