package makamys.neodymium.lod;

import java.util.Random;

/** Native ownership is the published set, including columns outside the local lookup window. */
public class LodNativeColumnGridCheck {
    public static void main(String[] args) {
        LodLongSet columns=new LodLongSet(),scratch=new LodLongSet();
        LodNativeColumnGrid grid=new LodNativeColumnGrid();
        if(grid.contains(0,0))throw new AssertionError("Empty grid supplies native terrain");
        Random random=new Random(0x6e6174697665636fL);
        int[] places={0,1_875_000,-1_875_000,Integer.MIN_VALUE,Integer.MAX_VALUE};
        long checks=0;
        for(int pass=0;pass<1000;++pass){
            int cx=places[pass%places.length],cz=places[(pass/2)%places.length];
            columns.clear();
            for(int i=0;i<1024;++i){
                int x=cx+random.nextInt(120)-60,z=cz+random.nextInt(120)-60;
                columns.add(LodMath.chunkKey(x,z));
            }
            if(pass%3==0)columns.add(LodMath.chunkKey(cx+128,cz));
            grid.replace(columns,cx,cz);
            scratch.clear();
            scratch.add(LodMath.chunkKey(cx+64,cz));
            for(int i=0;i<2400;++i){
                int dx=i<5?i*64-128:random.nextInt(270)-135;
                int x=cx+dx,z=cz+(i<5?0:random.nextInt(270)-135);
                if(grid.contains(x,z)!=columns.contains(LodMath.chunkKey(x,z)))
                    throw new AssertionError("Different draw membership at "+x+","+z+" from "+cx+","+cz);
                ++checks;
            }
            LodLongSet previous=columns;columns=scratch;scratch=previous;
        }
        grid.replace(new LodLongSet(),0,0);
        if(grid.hasOverflow()||grid.contains(0,0)||grid.contains(1_875_000,1_875_000))
            throw new AssertionError("Clearing membership retained a native column");
        System.out.println("PASS: "+checks+" native draws match the published set across recentering and signed limits");
    }
}
