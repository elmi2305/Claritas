package makamys.neodymium.lod;

import net.minecraft.src.KeyBinding;
import net.minecraft.src.Minecraft;
import org.lwjgl.input.Keyboard;

/** Hold the configurable zoom key; wheel changes magnification without changing the hotbar. */
public final class LodZoom {
    private static final double MAX_MAGNIFICATION=256;
    public static KeyBinding key;
    private static double magnification=4,current=1;
    private static long previous;

    public static boolean held(Minecraft mc) {
        return mc.theWorld!=null && mc.currentScreen==null && key!=null && key.keyCode>0
                &&Keyboard.isCreated()&&Keyboard.isKeyDown(key.keyCode);
    }

    public static void update(Minecraft mc) {
        long now=System.nanoTime();double dt=previous==0?0:Math.min(.1,(now-previous)/1e9);previous=now;
        if(mc.theWorld==null){current=1;return;}
        double target=held(mc)?magnification:1;
        current+=(target-current)*(1-Math.exp(-dt*16));
        if(Math.abs(current-target)<.001)current=target;
    }

    public static void scroll(int delta) {magnification=Math.max(2,Math.min(MAX_MAGNIFICATION,magnification*Math.pow(1.25,Integer.signum(delta))));}
    public static float fov(float degrees) {return (float)Math.toDegrees(2*Math.atan(Math.tan(Math.toRadians(degrees)*.5)/current));}
    public static double magnification(){return current;}
    private LodZoom() {}
}
