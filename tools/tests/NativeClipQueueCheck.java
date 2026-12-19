package makamys.neodymium.mixin;

import java.lang.reflect.*;
import java.util.*;
import makamys.neodymium.Neodymium;
import makamys.neodymium.config.Config;
import makamys.neodymium.lod.*;
import makamys.neodymium.renderer.NeoRenderer;
import net.minecraft.src.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Exercise the actual global clip dispatch against a full-scan oracle after lifecycle changes. */
public class NativeClipQueueCheck {
    static class View extends MixinRenderGlobal {public void renderAllRenderLists(int p,double t){}}
    static class Camera implements ICamera,LodHooks.Frustum {
        long revision=1;double boundary=0;
        public void setPosition(double x,double y,double z){}
        public boolean isBoundingBoxInFrustum(AxisAlignedBB box){return box.maxX>=boundary&&box.minX<=boundary+100;}
        public boolean claritas$snapshot(double[] previous){boolean changed=previous[0]!=revision;previous[0]=revision;return changed;}
    }
    static final class SatelliteCamera extends Camera {
        double x;
        @Override public boolean isBoundingBoxInFrustum(AxisAlignedBB box) {
            return box.maxX > x - 256 && box.minX < x + 256;
        }
        @Override public boolean claritas$snapshot(double[] previous) {
            boolean changed = previous[0] != x || previous[1] != 131072;
            previous[0] = x;
            previous[1] = 131072;
            previous[3] = 1;
            previous[6] = 256;
            previous[7] = -1;
            previous[10] = 256;
            for (int i = 14; i < previous.length; i += 4) previous[i] = 16;
            return changed;
        }
    }
    static class Section extends WorldRenderer implements LodHooks.Section {
        boolean empty;int calls;
        Section(){super(null,null,0,0,0,0);}
        @Override public boolean skipAllRenderPasses(){return empty;}
        @Override public void updateInFrustum(ICamera camera){++calls;isInFrustum=camera.isBoundingBoxInFrustum(rendererBoundingBox);}
        public boolean claritas$drawable(Chunk chunk){return true;}
    }
    static Object unsafe;static Method allocate,clip;
    static <T>T blank(Class<T> type)throws Exception{return type.cast(allocate.invoke(unsafe,type));}
    static void set(Object target,String name,Object value)throws Exception {Field f=MixinRenderGlobal.class.getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
    static long stat(View view,String name)throws Exception {Field f=MixinRenderGlobal.class.getDeclaredField(name);f.setAccessible(true);return f.getLong(view);}
    static void check(View view,Section[] sections,Camera camera)throws Exception {
        CallbackInfo result=new CallbackInfo("clip",true);clip.invoke(view,camera,0f,result);
        if(!result.isCancelled())throw new AssertionError("Original clip path not cancelled");
        for(Section s:sections)if(!s.empty&&s.isInFrustum!=camera.isBoundingBoxInFrustum(s.rendererBoundingBox))throw new AssertionError("Dirty clip differs from full-scan oracle");
        view.claritas$updateStats();int skipped=0,clipped=0,rendered=0;
        for(Section s:sections){if(s.skipRenderPass[0])++skipped;else if(!s.isInFrustum)++clipped;else ++rendered;}
        if(view.renderersLoaded!=sections.length||view.renderersSkippingRenderPass!=skipped||view.renderersBeingClipped!=clipped||view.renderersBeingRendered!=rendered)
            throw new AssertionError("Incremental native statistics differ from full scan");
    }
    private static void checkVolumeReuse() throws Exception {
        Field instance = LodManager.class.getDeclaredField("instance");
        instance.setAccessible(true);
        Object previous = instance.get(null);
        boolean lodEnabled = Config.lodEnabled;
        LodManager manager = blank(LodManager.class);
        Field lodView = LodManager.class.getDeclaredField("view");
        Constructor<?> viewConstructor = lodView.getType().getDeclaredConstructor();
        viewConstructor.setAccessible(true);
        for (var property : Map.of("gpuReady", true, "camY", 131072d, "realFar", 1024f,
                "view", viewConstructor.newInstance()).entrySet()) {
            Field field = LodManager.class.getDeclaredField(property.getKey());
            field.setAccessible(true);
            field.set(manager, property.getValue());
        }
        Config.lodEnabled = true;
        instance.set(null, manager);
        try {
            View view = blank(View.class);
            set(view, "claritas$dirtyClips", new NativeClipQueue<WorldRenderer>());
            set(view, "claritas$clipVolume", new NativeClipVolume());
            set(view, "claritas$lastView", new double[27]);
            set(view, "claritas$fullClip", true);
            SatelliteCamera camera = new SatelliteCamera();
            Section[] sections = new Section[64];
            for (int i = 0; i < sections.length; ++i) {
                Section section = blank(Section.class);
                section.skipRenderPass = new boolean[4];
                section.rendererBoundingBox = blank(AxisAlignedBB.class);
                section.rendererBoundingBox.minX = i - 32;
                section.rendererBoundingBox.maxX = i - 16;
                sections[i] = section;
            }
            set(view, "worldRenderers", sections);
            set(view, "sortedWorldRenderers", sections);
            check(view, sections, camera);
            long first = stat(view, "claritas$clipFullPasses");
            for (int x = 1; x < 32; ++x) {
                camera.x = x;
                check(view, sections, camera);
            }
            if (stat(view, "claritas$clipFullPasses") != first)
                throw new AssertionError("Uniform interior camera motion reclipped every section");

            Section moved = sections[0];
            moved.rendererBoundingBox.minX = 1000;
            moved.rendererBoundingBox.maxX = 1016;
            view.claritas$queueClip(moved);
            ++camera.x;
            check(view, sections, camera);
            if (moved.isInFrustum || stat(view, "claritas$clipFullPasses") != first)
                throw new AssertionError("Relocated section was not tested independently of the enclosure");
            camera.x = 985;
            check(view, sections, camera);
            if (!moved.isInFrustum || stat(view, "claritas$clipFullPasses") == first)
                throw new AssertionError("Mixed membership reused a uniform result");

            camera.x = 5000;
            check(view, sections, camera);
            long exterior = stat(view, "claritas$clipFullPasses");
            ++camera.x;
            check(view, sections, camera);
            if (stat(view, "claritas$clipFullPasses") != exterior)
                throw new AssertionError("Uniform exterior camera motion reclipped every section");

            Config.lodEnabled = false;
            camera.x = 600;
            check(view, sections, camera);
            if (stat(view, "claritas$clipFullPasses") != exterior + 1)
                throw new AssertionError("Native mode retained the satellite enclosure proof");
            Config.lodEnabled = true;
            moved.rendererBoundingBox.minX = 400;
            moved.rendererBoundingBox.maxX = 416;
            view.claritas$queueClip(moved);
            check(view, sections, camera);
            camera.x = 250;
            check(view, sections, camera);
        } finally {
            Config.lodEnabled = lodEnabled;
            instance.set(null, previous);
        }
    }
    public static void main(String[] args)throws Exception {
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        NeoRenderer previous=Neodymium.renderer,renderer=blank(NeoRenderer.class);renderer.hasInited=true;Neodymium.renderer=renderer;
        try {
            clip=MixinRenderGlobal.class.getDeclaredMethod("claritas$clip",ICamera.class,float.class,CallbackInfo.class);clip.setAccessible(true);
            View view=blank(View.class);Camera camera=new Camera();Section[] sections=new Section[4096];
            for(int i=0;i<sections.length;i++){Section s=blank(Section.class);s.skipRenderPass=new boolean[4];s.rendererBoundingBox=blank(AxisAlignedBB.class);s.rendererBoundingBox.minX=i-2048;s.rendererBoundingBox.maxX=i-2032;s.chunkIndex=(i*97)%sections.length;sections[i]=s;}
            NativeClipQueue<WorldRenderer> queue=new NativeClipQueue<>();set(view,"claritas$dirtyClips",queue);set(view,"worldRenderers",sections);set(view,"claritas$lastView",new double[27]);set(view,"claritas$fullClip",true);
            set(view,"sortedWorldRenderers",sections);
            check(view,sections,camera);long initial=stat(view,"claritas$clipFullPasses");
            for(int i=0;i<10000;i++){++LodHooks.terrainRevision;check(view,sections,camera);}
            if(stat(view,"claritas$clipFullPasses")!=initial||Arrays.stream(sections).mapToInt(s->s.calls).sum()!=sections.length)throw new AssertionError("Unchanged view/sections were rescanned");
            Field statsField=MixinRenderGlobal.class.getDeclaredField("claritas$sectionStats");statsField.setAccessible(true);
            NativeSectionStats<?> stats=(NativeSectionStats<?>)statsField.get(view);
            if(!stats.indexed()||stats.fullPasses!=1||stats.sectionVisits!=sections.length)throw new AssertionError("Stable indices did not reuse native statistics");
            Random random=new Random(87102891);int notifications=0;
            for(int step=0;step<1000;step++){
                Section s=sections[random.nextInt(sections.length)];s.empty=random.nextBoolean();s.skipRenderPass[0]=s.empty;s.rendererBoundingBox.minX=random.nextInt(300)-150;s.rendererBoundingBox.maxX=s.rendererBoundingBox.minX+16;s.isInFrustum=false;
                for(int repeat=0;repeat<8;repeat++)view.claritas$queueClip(s);++notifications;
                if(queue.size()!=1)throw new AssertionError("Repeated lifecycle notifications were not deduplicated");
                check(view,sections,camera);if(queue.size()!=0)throw new AssertionError("Dirty references retained after drain");
                if(step%50==0){camera.boundary=random.nextInt(200)-100;++camera.revision;check(view,sections,camera);}
            }
            if(stat(view,"claritas$clipDirtyVisits")!=notifications)throw new AssertionError("Unchanged-view clipping touched unrelated sections");
            Section oldSection=sections[0], replaced=blank(Section.class);replaced.skipRenderPass=new boolean[4];replaced.rendererBoundingBox=blank(AxisAlignedBB.class);replaced.chunkIndex=oldSection.chunkIndex;sections[0]=replaced;view.claritas$queueClip(replaced);
            Method reset=MixinRenderGlobal.class.getDeclaredMethod("claritas$resetClips",CallbackInfo.class);reset.setAccessible(true);reset.invoke(view,new CallbackInfo("reset",false));
            if(queue.size()!=0)throw new AssertionError("Teardown retained old section/world references before any later frame");check(view,sections,camera);
            if(queue.size()!=0||replaced.calls!=1)throw new AssertionError("Reset/full scan failed to cover new sections and clear old queue");
            long visitsBeforeStale=stats.sectionVisits;
            view.claritas$queueClip(oldSection);
            view.claritas$updateStats();
            if(stats.sectionVisits!=visitsBeforeStale)throw new AssertionError("An old renderer with a reused index changed the counts");
            // Translucent-only sections still participate in clipping and command
            // invalidation, but their visibility cannot change the opaque counts.
            Section translucent=sections[2048];
            translucent.chunkIndex=0;
            translucent.empty=false;translucent.skipRenderPass[0]=true;
            translucent.rendererBoundingBox.minX=0;translucent.rendererBoundingBox.maxX=16;
            Section[] onlyTranslucent={translucent};
            set(view,"worldRenderers",onlyTranslucent);set(view,"sortedWorldRenderers",onlyTranslucent);
            reset.invoke(view,new CallbackInfo("reset",false));
            camera.boundary=0;++camera.revision;check(view,onlyTranslucent,camera);
            long visits=stats.sectionVisits,viewRevision=view.claritas$viewRevision();
            camera.boundary=200;++camera.revision;check(view,onlyTranslucent,camera);
            if(translucent.isInFrustum||view.claritas$viewRevision()==viewRevision||stats.sectionVisits!=visits)
                throw new AssertionError("Translucent clipping lost draw invalidation or queued opaque statistics");
            translucent.skipRenderPass[0]=false;view.claritas$queueClip(translucent);
            check(view,onlyTranslucent,camera);
            NativeSectionStats<Section> irregular=new NativeSectionStats<>(s->s.chunkIndex);
            Section[] duplicateIndices={replaced,translucent};
            irregular.refresh(duplicateIndices,s->1);
            irregular.opaqueVisibilityChanged(translucent,true);
            if(irregular.indexed()||irregular.loaded()!=2||irregular.count(1)!=1||irregular.count(2)!=1)
                throw new AssertionError("Duplicate indices lost identity-based statistics");
            if(view.renderersBeingClipped!=1)throw new AssertionError("Opaque rebuild did not update statistics");
            camera.boundary=0;++camera.revision;
            clip.invoke(view,camera,0f,new CallbackInfo("clip",true));
            if(stats.count(1)!=0||stats.count(2)!=1)
                throw new AssertionError("Clip pass did not record the opaque visibility change directly");
            check(view,onlyTranslucent,camera);
            // Identity must be retained even for objects with value equality, and clear permits reuse.
            NativeClipQueue<String> identity=new NativeClipQueue<>();String a=new String("same"),b=new String("same");identity.add(a);identity.add(b);identity.add(a);
            if(identity.size()!=2||identity.poll()!=a||identity.poll()!=b)throw new AssertionError("Queue lost section identity or order");identity.add(a);identity.clear();identity.add(a);if(identity.poll()!=a||identity.poll()!=null)throw new AssertionError("Queue clear retained membership");
            checkVolumeReuse();
            System.out.println("PASS: actual dispatch skips 10000 unchanged 4096-section scans; 1000 lifecycle changes, reentry, and uniform satellite clipping match the full-scan oracle");
        }finally{Neodymium.renderer=previous;}
    }
}
