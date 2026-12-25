package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import net.minecraft.src.Minecraft;
import org.lwjgl.input.Keyboard;
import java.util.concurrent.locks.LockSupport;

/** Explicit loading controls, including the upstream 0.5.1 renderer-speedup shortcut. */
public final class LodLoading {
    private static final long SPEEDUP_FRAME_NANOS=1_000_000_000L/15;
    private static volatile boolean turbo;
    static final int ZOOM_BURST=3, ZOOM_PRIORITY=4;

    static boolean boostZoom(int tier,double requested,double altitudeGap){
        return requested>=16 && altitudeGap<=2048 && !turbo
                && (Config.lodLoadingSpeed==ZOOM_PRIORITY
                    || Config.lodLoadingSpeed==ZOOM_BURST && tier==LodZoomViewTiers.FIRST_TIER);
    }
    static boolean detailColors=Boolean.parseBoolean(System.getProperty("neodymium.lod.detailColors","false"));
    private static boolean rightDown,leftDown,upDown;
    private static boolean f3Held,prefixHeld,rightHeld,leftHeld,upHeld;
    public static boolean turbo(){return turbo;}
    public static long frameBudget(long balanced){return turbo?SPEEDUP_FRAME_NANOS:Config.lodLoadingSpeed==0?balanced/2:Config.lodLoadingSpeed==2?balanced*2:balanced;}
    public static long nativeBudget(){return turbo?20_000_000L:LodManager.NATIVE_FRAME_BUDGET_NANOS;}
    public static void setTurbo(boolean value){
        if(turbo==value)return;turbo=value;applyWorkers();
    }
    public static void applyWorkers(){LodGenerator.applyWorkerCount();LodManager.applyMeshWorkerCount();}
    public static boolean pacesGame(Minecraft mc){
        return turbo&&mc.theWorld!=null&&mc.currentScreen==null&&!mc.skipRenderWorld;
    }

    /** The frames still tick and present normally. Use the idle portion to feed the terrain pipeline. */
    public static void paceFrame(long started){
        long deadline=started+SPEEDUP_FRAME_NANOS;
        while(!Thread.currentThread().isInterrupted()){
            long remaining=deadline-System.nanoTime();
            if(remaining<=0)return;
            if(remaining>=4_000_000L&&LodManager.serviceSpeedup(remaining-1_000_000L)){
                remaining=deadline-System.nanoTime();
                if(remaining<=0)return;
                remaining=Math.min(remaining,2_000_000L);
            }
            LockSupport.parkNanos(remaining);
        }
    }
    /** Clear chord state across menus; actions use queued events so quick taps cannot be missed. */
    public static void keyboard(Minecraft mc){
        if(mc.theWorld==null||mc.currentScreen!=null)f3Held=prefixHeld=rightHeld=leftHeld=upHeld=rightDown=leftDown=upDown=false;
    }
    public static void keyEvent(Minecraft mc,int key,boolean pressed){
        if(mc.theWorld==null||mc.currentScreen!=null){keyboard(mc);return;}
        if(key==Keyboard.KEY_F3)f3Held=pressed;
        if(key==Config.debugPrefix)prefixHeld=pressed;
        if(key==Keyboard.KEY_RIGHT)rightHeld=pressed;
        if(key==Keyboard.KEY_LEFT)leftHeld=pressed;
        if(key==Keyboard.KEY_UP)upHeld=pressed;
        boolean prefix=Config.debugPrefix!=-1&&(f3Held||Config.debugPrefix==0||prefixHeld);
        boolean right=prefix&&rightHeld,left=prefix&&leftHeld,up=prefix&&upHeld;
        if(right&&!rightDown){
            setTurbo(!turbo);
            if(mc.thePlayer!=null)mc.thePlayer.sendChatToPlayer(net.minecraft.src.ChatMessageComponent.createFromText(
                    turbo?"Renderer speedup ON (15 FPS): preparing terrain.":"Renderer speedup OFF: normal frame limit restored."));
        }
        if(left&&!leftDown&&mc.renderGlobal!=null)mc.renderGlobal.loadRenderers();
        if(up&&!upDown){
            detailColors=!detailColors;
            if(mc.thePlayer!=null)mc.thePlayer.sendChatToPlayer(net.minecraft.src.ChatMessageComponent.createFromText(
                    detailColors?"LOD colors ON. L0 red, L1 green, L2 blue, L3 pink, L4 yellow, L5 cyan.":"LOD colors OFF."));
        }
        rightDown=right;leftDown=left;upDown=up;
    }
    private LodLoading(){}
}
