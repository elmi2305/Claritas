package makamys.neodymium.lod;
import java.util.*;
import static makamys.neodymium.lod.LodMath.*;

/** Independent recursive coverage oracle, including fallback rollback and yielded resumes. */
public class LodDrawSelectionCheck {
    record Tile(long key,boolean ready,boolean covered,boolean provisional,boolean known){}
    static Map<Long,Tile> tiles;
    static Set<Long> splits;
    static List<Tile> expected;
    static double x,z,radius,coverage;
    static boolean ready(Tile t){return t!=null&&(t.ready||t.covered);}
    static void add(Tile t){if(!t.covered&&t.provisional)expected.add(t);}
    static boolean oracle(int level,int tx,int tz,boolean ancestor){
        int size=tileSizeBlocks(level);double distance=distToSquare(x,z,tx*(double)size,tz*(double)size,size);
        if(distance>radius)return true;
        Tile t=tiles.get(tileKey(level,tx,tz));boolean self=ready(t);
        if(level==0||!splits.contains(tileKey(level,tx,tz))){
            if(self){add(t);return true;}
            if(level>0){
                Tile[] kids=new Tile[4];boolean all=true;
                for(int k=0;k<4;++k){kids[k]=tiles.get(tileKey(level-1,tx*2+(k&1),tz*2+(k>>1)));all&=ready(kids[k]);}
                if(all){for(Tile c:kids)add(c);return true;}
            }
            if(!ancestor){if(t!=null&&t.provisional){add(t);if(!t.known)coverage=Math.min(coverage,distance);}else coverage=Math.min(coverage,distance);}
            return false;
        }
        int mark=expected.size();boolean all=true;
        for(int a=0;a<2;++a)for(int b=0;b<2;++b)all&=oracle(level-1,tx*2+a,tz*2+b,ancestor||self);
        if(all)return true;
        if(self){expected.subList(mark,expected.size()).clear();add(t);return true;}
        return false;
    }
    public static void main(String[] args){
        Random random=new Random(0x66616c6c6261636bL);long yields=0,nodes=0;
        for(int test=0;test<1500;++test){
            tiles=new HashMap<>();splits=new HashSet<>();expected=new ArrayList<>();
            int top=1+random.nextInt(5),span=tileSizeBlocks(top);
            x=random.nextDouble()*span-span/2.;z=random.nextDouble()*span-span/2.;radius=span*(.1+random.nextDouble()*1.7);coverage=radius;
            int minX=-1,maxX=1,minZ=-1,maxZ=1;
            for(int level=0;level<=top;++level){int cells=1<<(top-level);
                for(int tx=-cells;tx<2*cells;++tx)for(int tz=-cells;tz<2*cells;++tz){
                    long key=tileKey(level,tx,tz);if(random.nextInt(7)!=0){boolean good=random.nextBoolean();tiles.put(key,new Tile(key,good,random.nextInt(9)==0,good||random.nextBoolean(),random.nextBoolean()));}
                    if(level>0&&random.nextInt(4)!=0)splits.add(key);++nodes;
                }
            }
            for(int tx=minX;tx<=maxX;++tx)for(int tz=minZ;tz<=maxZ;++tz)oracle(top,tx,tz,false);
            LodDrawSelection<Tile> build=new LodDrawSelection<>(x,z,radius,top,minX,maxX,minZ,maxZ,new LodDrawSelection.Access<>(){
                public Tile get(int l,int a,int b){return tiles.get(tileKey(l,a,b));}
                public boolean split(int l,int a,int b){return splits.contains(tileKey(l,a,b));}
                public boolean ready(Tile t){return LodDrawSelectionCheck.ready(t);}
                public boolean drawable(Tile t){return !t.covered&&t.provisional;}
                public boolean provisional(Tile t){return t.provisional;}
                public boolean mostlyKnown(Tile t){return t.known;}
                public void touch(Tile t){}
            });
            if(build.step(0))throw new AssertionError("Ignored expired deadline");
            while(!build.step(Long.MAX_VALUE,1+random.nextInt(23)))++yields;
            if(!build.draws.equals(expected)||Double.compare(build.coverage,coverage)!=0)throw new AssertionError("Coverage mismatch in scene "+test);
        }
        checkLoadingFog();
        System.out.println("PASS: "+nodes+" randomized nodes match recursive coverage/order across "+yields+" yields; loading fog follows visible holes");
    }

    private static void checkLoadingFog(){
        int span=tileSizeBlocks(0);
        LodDrawSelection<Tile> selection=new LodDrawSelection<>(span/2d,span/2d,span*8d,0,-1,4,0,0,new LodDrawSelection.Access<>(){
            public Tile get(int level,int x,int z){return null;}
            public boolean split(int level,int x,int z){return false;}
            public boolean ready(Tile tile){return false;}
            public boolean drawable(Tile tile){return false;}
            public boolean provisional(Tile tile){return false;}
            public boolean mostlyKnown(Tile tile){return false;}
            public void touch(Tile tile){}
            public boolean trackLoadingFog(){return true;}
            public boolean visibleHole(int level,int x,int z){return x>=3;}
        });
        if(!selection.step(Long.MAX_VALUE)||selection.coverage!=0||selection.visibleCoverage!=span*2.5)
            throw new AssertionError("Offscreen holes must not hold the loading fog in the live view");

        LodLoadingFog fog=new LodLoadingFog();
        long time=1;
        fog.advance(time,4096,64,192,false);
        if(fog.start()!=192||fog.end()!=224)throw new AssertionError("Initial loading fog should preserve the ready native range");
        fog.advance(time+=50_000_000,4096,1024,192,false);
        if(fog.end()<=224||fog.end()>=1024)throw new AssertionError("Fog should ease outward toward newly drawn terrain");
        for(int i=0;i<160;++i)fog.advance(time+=50_000_000,4096,8192,192,false);
        if(fog.end()!=4096||fog.start()!=1024)throw new AssertionError("Full coverage should restore ordinary distance fog");
        fog.advance(time+50_000_000,4096,64,192,false);
        if(fog.end()>=4096||fog.end()<=224)throw new AssertionError("Fog should close in smoothly when visible coverage is lost");
    }
}
