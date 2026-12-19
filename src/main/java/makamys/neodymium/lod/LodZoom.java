package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import net.minecraft.src.KeyBinding;
import net.minecraft.src.Minecraft;
import org.lwjgl.input.Keyboard;

/** Hold the configurable zoom key; wheel changes magnification without changing the hotbar. */
public final class LodZoom {
    private static final double MAX_MAGNIFICATION=256;
    public static KeyBinding key;
    private static double magnification=4,current=1,benchmark=1,target=1;
    private static long previous;

    // Zoom priority keeps its own lens selection while the key is up. Normal modes
    // retain the original wheel steps and the original response curve.
    private static double horizonLens=16, from=1, animatedTarget=1, benchmarkAim=1;
    private static long transitionStart;
    static final long LENS_NANOS=800_000_000L;

    static double selected(){
        if(benchmark>1)return benchmark;
        if(benchmarkAim>1)return benchmarkAim;
        return Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY?horizonLens:magnification;
    }

    /** An idle future lens for the isolated benchmark only; does not press the key. */
    public static void benchmarkAim(double value){
        benchmarkAim=Math.max(1,Math.min(MAX_MAGNIFICATION,value));
    }

    static double animate(double next,long now){
        if(next<=1)return animatedTarget=from=1;
        if(next!=animatedTarget){
            from=current;
            animatedTarget=next;
            transitionStart=now;
        }
        double t=Math.max(0,(now-transitionStart)/(double)LENS_NANOS);
        if(t>=1)return next;
        // Interpolate in stops. A wheel retarget begins at the displayed lens.
        return from*Math.pow(next/from,t*(1+t-t*t));
    }
    public static boolean held(Minecraft mc) {
        return mc.theWorld!=null && mc.currentScreen==null && key!=null && key.keyCode>0
                &&Keyboard.isCreated()&&Keyboard.isKeyDown(key.keyCode);
    }

    public static void update(Minecraft mc) {
        long now=System.nanoTime();double dt=previous==0?0:Math.min(.1,(now-previous)/1e9);previous=now;
        if(mc.theWorld==null){current=benchmark=target=animatedTarget=benchmarkAim=1;return;}
        target=benchmark>1?benchmark:held(mc)?selected():1;
        if(Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY){
            current=animate(target,now);
            return;
        }
        animatedTarget=1;
        current+=(target-current)*(1-Math.exp(-dt*16));
        if(Math.abs(current-target)<.001)current=target;
    }

    public static void scroll(int delta) {
        if(Config.lodLoadingSpeed==LodLoading.ZOOM_PRIORITY){
            horizonLens=Math.max(2,Math.min(MAX_MAGNIFICATION,horizonLens*Math.pow(2,Integer.signum(delta))));
        }else magnification=Math.max(2,Math.min(MAX_MAGNIFICATION,magnification*Math.pow(1.25,Integer.signum(delta))));
    }
    public static float fov(float degrees) {return (float)Math.toDegrees(2*Math.atan(Math.tan(Math.toRadians(degrees)*.5)/current));}
    public static double magnification(){return current;}
    static double requested(){return target;}
    public static void benchmark(double value){benchmark=Math.max(1,Math.min(MAX_MAGNIFICATION,value));}
    private LodZoom() {}
}
