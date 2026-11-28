package makamys.neodymium.mixin;
import java.lang.reflect.*;
import java.util.*;
import makamys.neodymium.Neodymium;
import makamys.neodymium.config.Config;
import makamys.neodymium.lod.LodManager;
import makamys.neodymium.renderer.NeoRenderer;
import net.minecraft.src.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Repeated native callbacks in one actual frame must share debt without losing pending sections. */
public class NativeFrameQuotaCheck {
    static class View extends MixinRenderGlobal {public void renderAllRenderLists(int p,double t){}}
    static class Section extends WorldRenderer {
        int builds;float distance;
        Section(){super(null,null,0,0,0,0);}
        public float distanceToEntitySquared(Entity camera){return distance;}
        public void updateRenderer(){long end=System.nanoTime()+2_000_000L;while(System.nanoTime()<end)Thread.onSpinWait();++builds;needsUpdate=false;}
    }
    static Field field(Class<?> type,String name)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);Object unsafe=f.get(null);Method allocate=u.getMethod("allocateInstance",Class.class);
        NeoRenderer previousRenderer=Neodymium.renderer,renderer=(NeoRenderer)allocate.invoke(unsafe,NeoRenderer.class);renderer.hasInited=true;
        Object previousManager=field(LodManager.class,"instance").get(null);boolean oldEnabled=Config.lodEnabled,oldFog=Config.lodLoadingFog;
        try{
            Neodymium.renderer=renderer;Config.lodEnabled=true;Config.lodLoadingFog=false;LodManager manager=(LodManager)allocate.invoke(unsafe,LodManager.class);field(LodManager.class,"instance").set(null,manager);
            View view=(View)allocate.invoke(unsafe,View.class);List<WorldRenderer> queue=new ArrayList<>();List<Section> all=new ArrayList<>();
            for(int i=0;i<5;i++){Section s=(Section)allocate.invoke(unsafe,Section.class);s.distance=i+1;s.isInFrustum=true;s.needsUpdate=true;queue.add(s);all.add(s);}
            field(MixinRenderGlobal.class,"worldRenderersToUpdate").set(view,queue);
            Method rebuild=MixinRenderGlobal.class.getDeclaredMethod("claritas$rebuild",EntityLivingBase.class,boolean.class,CallbackInfoReturnable.class);rebuild.setAccessible(true);
            for(int frame=0;frame<5;frame++){
                LodManager.beginClientFrame();field(LodManager.class,"frameWorkNanos").setLong(manager,1_000_000L);
                for(int call=0;call<80;call++)rebuild.invoke(view,null,false,new CallbackInfoReturnable<Boolean>("rebuild",true));
                int total=all.stream().mapToInt(s->s.builds).sum();
                if(total!=frame+1||queue.size()!=4-frame)throw new AssertionError("Native callbacks restarted their quota or lost pending work");
                long nativeDebt=field(LodManager.class,"nativeFrameWorkNanos").getLong(manager),totalDebt=field(LodManager.class,"frameWorkNanos").getLong(manager);
                if(nativeDebt<2_000_000L||totalDebt!=nativeDebt+1_000_000L||LodManager.nativeRebuildAllowance()!=0)throw new AssertionError("Native work did not consume the shared LOD allowance");
            }
            for(Section section:all)if(section.builds!=1||section.needsUpdate)throw new AssertionError("Native section never completed exactly once");
            LodManager.beginClientFrame();if(LodManager.nativeRebuildAllowance()!=LodManager.NATIVE_FRAME_BUDGET_NANOS)throw new AssertionError("New frame did not recover native allowance");
            System.out.println("PASS: 80 callbacks per frame perform one over-budget job; pending sections survive and finish once over five frames; native cost joins existing LOD debt and resets next frame");
        }finally{Neodymium.renderer=previousRenderer;Config.lodEnabled=oldEnabled;Config.lodLoadingFog=oldFog;field(LodManager.class,"instance").set(null,previousManager);}
    }
}
