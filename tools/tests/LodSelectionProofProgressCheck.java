package makamys.neodymium.lod;
import java.lang.reflect.*;
import java.util.*;

/** Real selector retains work across native epochs but rejects lost proof policy/ownership. */
public class LodSelectionProofProgressCheck {
    static Object unsafe;static Method allocate;
    static <T> T blank(Class<T> c)throws Exception{return c.cast(allocate.invoke(unsafe,c));}
    static Field field(Class<?> c,String name)throws Exception{Field f=c.getDeclaredField(name);f.setAccessible(true);return f;}
    static void set(Object o,String name,Object value)throws Exception{field(o.getClass(),name).set(o,value);}
    public static void main(String[] args)throws Exception{
        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=f.get(null);allocate=u.getMethod("allocateInstance",Class.class);
        LodManager manager=blank(LodManager.class);Class<?> type=Class.forName("makamys.neodymium.lod.LodManager$SelectionBuild");Object build=blank(type);
        TerrainHorizon skyline=new TerrainHorizon();skyline.reset(0,68,0);skyline.add(-20,30,40,60,100);
        if(!skyline.matches(0,68,0))throw new AssertionError("No proof in test fixture");
        set(build,"this$0",manager);set(build,"x",0d);set(build,"y",68d);set(build,"z",0d);set(build,"skyline",skyline);
        set(build,"phase",11);set(build,"nativeRevision",1L);set(build,"observedNativeRevision",1L);set(build,"policyRevision",5L);
        set(build,"coverageNativeRevision",Long.MIN_VALUE);set(manager,"selectionBuild",build);set(manager,"horizonPolicyRevision",5L);set(manager,"selectionDirty",false);
        long terrain=LodHooks.terrainRevision,data=LodHooks.clientDataRevision;
        try{
            LodHooks.terrainRevision=20;LodHooks.clientDataRevision=0;
            Method step=LodManager.class.getDeclaredMethod("stepSelectionBuild",long.class,boolean.class);step.setAccessible(true);
            step.invoke(manager,System.nanoTime()+1_000_000L,false);
            if(field(LodManager.class,"selectionBuild").get(manager)!=build||field(LodManager.class,"selectionDirty").getBoolean(manager))
                throw new AssertionError("Unrelated native epoch discarded private work");
            if(field(LodManager.class,"selectionNativeChangesRetained").getLong(manager)!=1)throw new AssertionError("Native retention was not observed");
            set(manager,"horizonPolicyRevision",6L);step.invoke(manager,System.nanoTime()+1_000_000L,false);
            if(field(LodManager.class,"selectionBuild").get(manager)!=null||!field(LodManager.class,"selectionDirty").getBoolean(manager))
                throw new AssertionError("Opened occluder policy retained an invalid plan");
            LodGpu gpu=blank(LodGpu.class);byte[] mask=new byte[LodGpu.MASK_SIZE*LodGpu.MASK_SIZE];mask[0]=mask[3]=(byte)255;
            set(gpu,"mask",mask);set(manager,"gpu",gpu);set(manager,"camX",0d);set(manager,"camY",68d);set(manager,"camZ",0d);
            LodLongSet columns=new LodLongSet();columns.add(LodMath.chunkKey(0,0));columns.add(LodMath.chunkKey(3,0));Set<Long> blocked=new HashSet<>();
            Class<?> proofType=Class.forName("makamys.neodymium.lod.LodManager$HorizonProof");Constructor<?> proofConstructor=proofType.getDeclaredConstructor(net.minecraft.src.Chunk.class,long.class,int.class,int.class,int[].class);proofConstructor.setAccessible(true);
            int[] tops=new int[16];Arrays.fill(tops,100);Object proof=proofConstructor.newInstance(null,1L,1,60,tops);
            LodLongMap<Object> proofs=new LodLongMap<>();proofs.put(LodMath.chunkKey(0,0),proof);proofs.put(LodMath.chunkKey(3,0),proof);set(manager,"horizonProofs",proofs);
            set(manager,"horizon",skyline);
            int[] expectedBand={60,100};LodHooks.RenderView view=(LodHooks.RenderView)Proxy.newProxyInstance(LodHooks.class.getClassLoader(),new Class<?>[]{LodHooks.RenderView.class},(proxy,method,values)->{
                if(method.getName().equals("claritas$beginOcclusionBatch")||method.getName().equals("claritas$endOcclusionBatch"))return null;
                if(method.getName().equals("claritas$occlusionVolumeReady")){
                    if(values.length!=6||(int)values[4]!=expectedBand[0]||(int)values[5]!=expectedBand[1]
                            ||(int)values[0]!=-2||(int)values[2]!=-2||(int)values[3]!=1)
                        throw new AssertionError("Occluder query lost the eye-to-volume prism or camera tolerance");
                    return !blocked.contains(LodMath.chunkKey((int)values[1]-1,(int)values[3]-1));
                }
                throw new AssertionError("Unexpected view query "+method);
            });
            Method ready=LodManager.class.getDeclaredMethod("nativeProofsReady",LodLongSet.class,LodHooks.RenderView.class);ready.setAccessible(true);
            blocked.add(LodMath.chunkKey(99,99));if(!(boolean)ready.invoke(manager,columns,view))throw new AssertionError("Unrelated dirty native column blocked publication");
            blocked.add(LodMath.chunkKey(3,0));if((boolean)ready.invoke(manager,columns,view))throw new AssertionError("Unready occluder permitted publication");
            blocked.clear();mask[3]=0;if((boolean)ready.invoke(manager,columns,view))throw new AssertionError("Missing native ownership permitted publication");
            mask[3]=(byte)255;if(!(boolean)ready.invoke(manager,columns,view))throw new AssertionError("Recovered proof ownership remained blocked");
            proofs.remove(LodMath.chunkKey(3,0));if((boolean)ready.invoke(manager,columns,view))throw new AssertionError("Missing source proof permitted publication");proofs.put(LodMath.chunkKey(3,0),proof);
            int[] lowerTops=new int[16];Arrays.fill(lowerTops,63);Object belowEye=proofConstructor.newInstance(null,1L,1,60,lowerTops);
            proofs.put(LodMath.chunkKey(0,0),belowEye);proofs.put(LodMath.chunkKey(3,0),belowEye);expectedBand[1]=69;
            if(!(boolean)ready.invoke(manager,columns,view))throw new AssertionError("Below-eye proof lost eye-to-volume dependency band");
            proofs.put(LodMath.chunkKey(0,0),proof);proofs.put(LodMath.chunkKey(3,0),proof);expectedBand[1]=100;
            set(manager,"horizon",skyline);set(manager,"horizonColumns",columns);set(manager,"realFar",1000f);set(manager,"horizonRealFar",900f);
            set(manager,"horizonNativeRevision",1L);
            Method cull=LodManager.class.getDeclaredMethod("canCullHorizon",double.class,double.class,double.class,LodHooks.RenderView.class);cull.setAccessible(true);
            if(!(boolean)cull.invoke(manager,0d,68d,0d,view))throw new AssertionError("Unrelated native revision disabled valid horizon draw proofs");
            blocked.add(LodMath.chunkKey(3,0));set(manager,"horizonNativeRevision",LodHooks.terrainRevision+LodHooks.clientDataRevision);
            if((boolean)cull.invoke(manager,0d,68d,0d,view))throw new AssertionError("Matching global revision bypassed an unready actual occluder");
            blocked.clear();mask[3]=0;if((boolean)cull.invoke(manager,0d,68d,0d,view))throw new AssertionError("Draw culling ignored lost native ownership");
            mask[3]=(byte)255;set(manager,"realFar",800f);if((boolean)cull.invoke(manager,0d,68d,0d,view))throw new AssertionError("Contracted native far plane retained horizon culling");
            set(manager,"realFar",1000f);if((boolean)cull.invoke(manager,1d,68d,0d,view))throw new AssertionError("Moved camera retained horizon culling");
            // Historical client samples outlive native visibility. Their proof
            // records must not keep retired chunks alive or authorize drawing.
            for(int i=128;i<2176;++i)proofs.put(LodMath.chunkKey(i,-i),proof);
            LodLongSet nativePresent=new LodLongSet();nativePresent.add(LodMath.chunkKey(0,0));nativePresent.add(LodMath.chunkKey(3,0));
            Method retire=LodManager.class.getDeclaredMethod("retireHorizonSources",LodLongSet.class);retire.setAccessible(true);retire.invoke(manager,nativePresent);
            if(proofs.size()!=2||field(LodManager.class,"horizonProofsRetired").getLong(manager)!=2048
                    ||!(boolean)cull.invoke(manager,0d,68d,0d,view))throw new AssertionError("Retiring historical sources changed current culling");
            nativePresent.remove(LodMath.chunkKey(3,0));retire.invoke(manager,nativePresent);
            if(proofs.size()!=1||(boolean)cull.invoke(manager,0d,68d,0d,view))throw new AssertionError("Retired source still authorized horizon culling");
            proofs.put(LodMath.chunkKey(3,0),proof);
            checkPartialDraw(manager,view,proofs,proof,proofType,proofConstructor,tops,blocked);
            checkMovingPrism(manager,proofs,proof,ready,cull);
            System.out.println("PASS: native epochs retain private progress; opened policy cancels; publication waits for every actual occluder and native ownership");
        }finally{LodHooks.terrainRevision=terrain;LodHooks.clientDataRevision=data;}
    }

    private static void checkMovingPrism(LodManager manager,LodLongMap<Object> proofs,Object proof,
                                         Method ready,Method cull)throws Exception {
        TerrainHorizon skyline=new TerrainHorizon();skyline.reset(15.5,68,-15.5,1,-1);
        skyline.add(-20,30,40,60,100);
        set(manager,"horizon",skyline);
        LodLongSet columns=new LodLongSet();long key=LodMath.chunkKey(0,0);columns.add(key);proofs.put(key,proof);
        set(manager,"horizonColumns",columns);
        boolean[] valid={true};int[] queries={0};
        LodHooks.RenderView view=(LodHooks.RenderView)Proxy.newProxyInstance(LodHooks.class.getClassLoader(),
                new Class<?>[]{LodHooks.RenderView.class},(proxy,method,values)->{
                    if (!method.getName().equals("claritas$occlusionVolumeReady")) return null;
                    Object[] expected={-1,2,-3,1,60,100};
                    if (!Arrays.equals(values,expected)) throw new AssertionError("Motion prism lost a chunk: "+Arrays.toString(values));
                    ++queries[0];
                    return valid[0];
                });
        if (!(boolean)ready.invoke(manager,columns,view) || queries[0]!=1)
            throw new AssertionError("The expanded native prism was not checked");
        valid[0]=false;
        if ((boolean)ready.invoke(manager,columns,view)) throw new AssertionError("Dirty motion neighbor passed validation");
        int before=queries[0];
        if ((boolean)cull.invoke(manager,16.51,68d,-16d,view) || queries[0]!=before)
            throw new AssertionError("An eye outside the verified range checked native data");
    }

    private static void checkPartialDraw(LodManager manager,LodHooks.RenderView view,LodLongMap<Object> proofs,
                                         Object proof,Class<?> proofType,Constructor<?> constructor,int[] tops,
                                         Set<Long> blocked)throws Exception {
        long left=LodMath.chunkKey(0,0), right=LodMath.chunkKey(3,0);
        Object identity=field(proofType,"identity").get(proof);
        Class<?> sourceType=Class.forName("makamys.neodymium.lod.LodManager$HorizonDrawSource");
        Constructor<?> source=sourceType.getDeclaredConstructor(long.class,Object.class);
        source.setAccessible(true);
        ArrayList<Object> sources=new ArrayList<>();
        sources.add(source.newInstance(left,identity));
        sources.add(source.newInstance(right,identity));
        TerrainHorizon skyline=new TerrainHorizon();skyline.reset(0,68,0);
        skyline.add(-32,48,16,0,150,1);skyline.add(16,48,16,0,150,2);
        int leftTile=skyline.proof(-130,292,8,40,60),rightTile=skyline.proof(125,292,8,40,60);
        BitSet used=new BitSet();skyline.drawSources(used);
        set(manager,"horizon",skyline);
        set(manager,"horizonDrawSources",sources);
        set(manager,"horizonUsedSources",used);
        set(manager,"horizonReadySources",new BitSet());
        // The native prism belongs to the captured skyline even if the tick pose advances.
        set(manager,"camX",520d);set(manager,"camY",82d);
        Method prepare=LodManager.class.getDeclaredMethod("readyDrawHorizonSources",LodHooks.RenderView.class);
        prepare.setAccessible(true);
        if (!(boolean)prepare.invoke(manager,view) || !skyline.canDrawCull(leftTile) || !skyline.canDrawCull(rightTile))
            throw new AssertionError("Ready columns did not authorize both draw proofs");
        blocked.add(right);
        if (!(boolean)prepare.invoke(manager,view) || !skyline.canDrawCull(leftTile) || skyline.canDrawCull(rightTile))
            throw new AssertionError("One pending native prism disabled or falsely retained unrelated coverage");
        blocked.clear();
        proofs.put(right,constructor.newInstance(null,1L,1,60,tops));
        if (!(boolean)prepare.invoke(manager,view) || !skyline.canDrawCull(leftTile) || skyline.canDrawCull(rightTile))
            throw new AssertionError("An old skyline accepted a different proof from the same native coordinates");
        proofs.put(right,proof);
        if (!(boolean)prepare.invoke(manager,view) || !skyline.canDrawCull(rightTile))
            throw new AssertionError("Restoring the original ready source did not restore culling");
    }
}
