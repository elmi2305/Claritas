package makamys.neodymium.lod;

import java.util.*;
import static makamys.neodymium.lod.LodMath.*;

/** Independent spatial coverage oracle: partial parents and ready children must partition the world. */
public class LodPartialCoverageCheck {
    record Tile(int level,int x,int z,boolean ready){}
    static Map<Long,Tile> tiles=new HashMap<>();
    static Set<Long> splits=new HashSet<>();
    static LodDrawSelection<Tile> build(int top,int x,int z){
        int span=tileSizeBlocks(top);
        LodDrawSelection<Tile> result=new LodDrawSelection<>(x*(double)span,z*(double)span,span*4d,top,x,x,z,z,new LodDrawSelection.Access<>(){
            public Tile get(int l,int a,int b){return tiles.get(tileKey(l,a,b));}
            public boolean split(int l,int a,int b){return splits.contains(tileKey(l,a,b));}
            public boolean ready(Tile t){return t.ready;}
            public boolean drawable(Tile t){return true;}
            public boolean provisional(Tile t){return true;}
            public boolean mostlyKnown(Tile t){return true;}
            public void touch(Tile t){}
            public boolean partialCoverage(){return true;}
        });
        result.step(Long.MAX_VALUE,2);
        long rootKey=tileKey(top,x,z);Tile root=tiles.get(rootKey);
        if(root!=null&&root.ready&&splits.contains(rootKey)&&!result.hasPendingFallback(root))
            throw new AssertionError("Suspended traversal lost its possible parent fallback");
        int steps=0;while(!result.step(Long.MAX_VALUE,1))if(++steps>1000000)throw new AssertionError("Yielded selector failed to finish");
        if(root!=null&&result.hasPendingFallback(root))throw new AssertionError("Finished traversal still pins stack entries");
        return result;
    }
    static boolean covers(Tile tile,int mask,double x,double z){
        int span=tileSizeBlocks(tile.level);double x0=tile.x*(double)span,z0=tile.z*(double)span;
        if(x<x0||x>=x0+span||z<z0||z>=z0+span)return false;
        int cellX=(int)((x-x0)*4/span),cellZ=(int)((z-z0)*4/span);
        return (mask&(1<<(cellX+4*cellZ)))!=0;
    }
    public static void main(String[] args){
        Tile root=new Tile(2,-1,-1,true);tiles.put(tileKey(2,-1,-1),root);splits.add(tileKey(2,-1,-1));
        for(int x=0;x<2;++x)for(int z=0;z<2;++z){Tile child=new Tile(1,-2+x,-2+z,x+z<2);tiles.put(tileKey(1,child.x,child.z),child);}
        // A complete grandchild replaces only its cell in the fallback.
        splits.add(tileKey(1,-1,-1));Tile grandchild=new Tile(0,-2,-2,true);tiles.put(tileKey(0,-2,-2),grandchild);
        LodDrawSelection<Tile> forced=build(2,-1,-1);
        if(forced.draws.size()!=5||forced.fallbackMasks.get(root)!=0xc800||!forced.draws.contains(grandchild))
            throw new AssertionError("A complete grandchild did not replace its fallback cell");
        checkIncompleteGrandchild();
        checkNativeHandoff();
        Random random=new Random(0x7061727469616cL);long points=0;
        for(int scene=0;scene<250;++scene){
            tiles.clear();splits.clear();int top=2+random.nextInt(3),rootX=random.nextBoolean()?-1:0,rootZ=random.nextBoolean()?-1:0,span=tileSizeBlocks(top);
            for(int level=0;level<=top;++level){int n=1<<(top-level);
                for(int x=0;x<n;++x)for(int z=0;z<n;++z){int tx=rootX*n+x,tz=rootZ*n+z;long k=tileKey(level,tx,tz);
                    tiles.put(k,new Tile(level,tx,tz,level==top||random.nextInt(3)!=0));
                    if(level>0&&random.nextInt(5)!=0)splits.add(k);
                }
            }
            LodDrawSelection<Tile> result=build(top,rootX,rootZ);
            for(int x=0;x<39;++x)for(int z=0;z<39;++z){double wx=rootX*(double)span+(x+.317)*span/39,wz=rootZ*(double)span+(z+.619)*span/39;
                int count=0;for(Tile t:result.draws)if(covers(t,result.fallbackMasks.getOrDefault(t,LodDrawSelection.FULL_DRAW_MASK),wx,wz))++count;
                if(count!=1)throw new AssertionError("Hole or overlap: scene="+scene+" count="+count);++points;
            }
            for(int mask:result.fallbackMasks.values())
                if(mask<=0||mask>=LodDrawSelection.FULL_DRAW_MASK)throw new AssertionError("Invalid partial mask");
        }
        System.out.println("PASS: finished grandchildren replace individual fallback cells; incomplete cells roll back with yielded cleanup; "+points+" points are covered exactly once");
    }

    private static void checkIncompleteGrandchild(){
        tiles.clear();splits.clear();
        Tile root=new Tile(3,0,0,true),ready=new Tile(1,0,0,true),tooSmall=new Tile(0,2,0,true);
        for(Tile tile:List.of(root,ready,tooSmall))tiles.put(tileKey(tile.level,tile.x,tile.z),tile);
        splits.addAll(List.of(tileKey(3,0,0),tileKey(2,0,0),tileKey(1,1,0)));
        LodDrawSelection<Tile> result=build(3,0,0);
        if(!result.draws.equals(List.of(ready,root))||result.fallbackMasks.get(root)!=0xfffe)
            throw new AssertionError("An incomplete cell left fine geometry overlapping its fallback");
    }

    private static void checkNativeHandoff(){
        LodTile near=new LodTile(1,-1,-1);
        near.drawCoverageMask=0x33;
        if(!near.drawCoversChunk(-2,-2)||near.drawCoversChunk(-1,-2)||near.drawCoversChunk(-2,-1))
            throw new AssertionError("Partial fallback claimed an adjacent native chunk");
        near.drawCoverageMask=0x32;
        if(near.drawCoversChunk(-2,-2))throw new AssertionError("Partial fallback claimed a chunk with an uncovered cell");
        LodTile distant=new LodTile(3,-1,-1);
        distant.drawCoverageMask=1<<6;
        if(!distant.drawCoversChunk(-4,-6)||!distant.drawCoversChunk(-3,-5)||distant.drawCoversChunk(-5,-6))
            throw new AssertionError("Fallback coverage did not align with distant native chunk boundaries");
    }
}
