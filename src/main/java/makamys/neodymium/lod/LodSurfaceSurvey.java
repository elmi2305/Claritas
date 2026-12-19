package makamys.neodymium.lod;

import java.util.ArrayList;
import java.util.List;
import static makamys.neodymium.lod.LodMath.*;

/**
 * Address-only counterfactual, restricted to the disposable film route.
 * The input contains only level,x,z. All source validation, terrain, meshing,
 * uploads and final coverage checks run normally in this fresh game.
 */
public final class LodSurfaceSurvey {
    private LodSurfaceSurvey(){}
    private static long[] addresses;
    private static int cursor;
    private static final List<LodTile> selected=new ArrayList<>();

    private static boolean graft;
    public static void start(List<String> rows,boolean patches){
        if(!Boolean.getBoolean("btw.benchmark.auto")||rows.isEmpty()||rows.size()>896)
            throw new IllegalArgumentException("Invalid benchmark address survey");
        long[] keys=new long[rows.size()];
        LodLongSet unique=new LodLongSet();
        int slots=0;
        for(int i=0;i<keys.length;i++){
            String[] row=rows.get(i).split(",",-1);
            if(row.length!=3)throw new IllegalArgumentException("Expected level and two coordinates only");
            int l=Integer.parseInt(row[0]),x=Integer.parseInt(row[1]),z=Integer.parseInt(row[2]);
            if(l<0||l>8||Math.abs((long)x)>32768||Math.abs((long)z)>32768||
                    !LodWorldBounds.insideChunk(x<<l,z<<l)||!unique.add(keys[i]=tileKey(l,x,z)))
                throw new IllegalArgumentException("Duplicate or invalid benchmark address");
            slots+=1<<(Math.min(l,4)*2);
        }
        if(slots>26000)throw new IllegalArgumentException("Address budget");
        addresses=keys;graft=patches;
        reset();
    }
    public static void stop(){addresses=null;reset();}
    static boolean active(){return addresses!=null;}
    // Only a disposable benchmark may force the pre-wave RC8 comparison.
    // Normal callers still pass prepareAim's Zoom priority + lens guard.
    private static boolean baseline;
    public static void benchmarkBaseline(boolean enabled){
        if(!Boolean.getBoolean("btw.benchmark.auto"))
            throw new IllegalStateException("Disposable route required");
        baseline=enabled;
    }
    static boolean waves(){return !baseline&&!active();}
    static boolean patches(){return waves()||active()&&graft;}
    static void reset(){selected.clear();cursor=0;}
    static LodHorizonFocus.Plan step(LodStore store,long time,long deadline){
        if(cursor==addresses.length)return null;
        int count=0;
        do{
            long k=addresses[cursor++];
            selected.add(store.getOrCreate(keyLevel(k),keyX(k),keyZ(k),time));
        }while(cursor<addresses.length&&++count<64&&System.nanoTime()<deadline);
        return cursor==addresses.length?new LodHorizonFocus.Plan(selected):null;
    }
}
