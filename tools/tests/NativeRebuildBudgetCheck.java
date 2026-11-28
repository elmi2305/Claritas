package makamys.neodymium.mixin;

import java.lang.reflect.*;
import java.util.*;
import makamys.neodymium.Neodymium;
import makamys.neodymium.renderer.NeoRenderer;
import net.minecraft.src.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Slow jobs force deadline expiry; unbuilt near sections must remain queued. */
public class NativeRebuildBudgetCheck {
    static final class View extends MixinRenderGlobal {
        @Override public void renderAllRenderLists(int pass,double partialTick){}
    }
    static final class Section extends WorldRenderer {
        float distance;int builds;
        Section(){super(null,null,0,0,0,0);}
        @Override public float distanceToEntitySquared(Entity camera){return distance;}
        @Override public void updateRenderer(){
            long end=System.nanoTime()+2_000_000L;
            while(System.nanoTime()<end)Thread.onSpinWait();
            ++builds;needsUpdate=false;
        }
    }
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);
        Object unsafe=f.get(null);Method allocate=u.getMethod("allocateInstance",Class.class);
        NeoRenderer previous=Neodymium.renderer,renderer=(NeoRenderer)allocate.invoke(unsafe,NeoRenderer.class);
        renderer.hasInited=true;Neodymium.renderer=renderer;
        try{
            if(!Neodymium.isActive())throw new AssertionError("Native fixture is inactive");
            Method rebuild=MixinRenderGlobal.class.getDeclaredMethod("claritas$rebuild",EntityLivingBase.class,boolean.class,CallbackInfoReturnable.class);rebuild.setAccessible(true);
            Field pending=MixinRenderGlobal.class.getDeclaredField("worldRenderersToUpdate");pending.setAccessible(true);
            for(boolean visibleOnly:new boolean[]{false,true}){
                View view=(View)allocate.invoke(unsafe,View.class);List<WorldRenderer> queue=new ArrayList<>();List<Section> all=new ArrayList<>();
                for(int i=0;i<5;++i){Section s=(Section)allocate.invoke(unsafe,Section.class);s.distance=i==4?1024:i+1;
                    s.chunkIndex=i;s.isInFrustum=true;s.needsUpdate=true;queue.add(s);all.add(s);}
                pending.set(view,queue);
                for(int pass=0;pass<5;++pass){
                    CallbackInfoReturnable<Boolean> result=new CallbackInfoReturnable<>("rebuild",true);
                    rebuild.invoke(view,null,visibleOnly,result);
                    int count=all.stream().mapToInt(s->s.builds).sum();
                    if(count!=pass+1||queue.size()!=4-pass)
                        throw new AssertionError("Near rebuilds ignored the shared native budget or dropped unbuilt work: builds="+count+" queued="+queue.size());
                    if(Boolean.TRUE.equals(result.getReturnValue())!=(pass==4))throw new AssertionError("Premature native completion");
                }
                for(Section s:all)if(s.builds!=1||s.needsUpdate)throw new AssertionError("Native work was lost or rebuilt twice");
            }
            View view=(View)allocate.invoke(unsafe,View.class);
            List<WorldRenderer> queue=new ArrayList<>();
            for(int index=17;index>=0;--index){
                Section section=(Section)allocate.invoke(unsafe,Section.class);
                section.isInFrustum=(index&1)==0;
                section.distance=index<=1?512:1024+(index%6);
                section.chunkIndex=index;
                section.needsUpdate=true;
                queue.add(section);
            }
            pending.set(view,queue);
            List<WorldRenderer> expected=new ArrayList<>(queue);
            RenderSorter sorter=new RenderSorter(null);
            expected.sort((left,right)->sorter.doCompare(right,left));
            for(WorldRenderer next:expected){
                rebuild.invoke(view,null,false,new CallbackInfoReturnable<Boolean>("rebuild",true));
                if(next.needsUpdate)throw new AssertionError("Native rebuild order diverged from RenderSorter at "+next.chunkIndex);
            }
            System.out.println("PASS: shared native deadline retains work; distant order matches RenderSorter across visibility, distance and ties");
        }finally{Neodymium.renderer=previous;}
    }
}
