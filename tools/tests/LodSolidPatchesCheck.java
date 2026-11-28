package makamys.neodymium.lod;
import java.util.*;

/** Independent voxel validation, with tunnels, overhangs and isolated low corners. */
public class LodSolidPatchesCheck {
    public static void main(String[] args){
        Random random=new Random(0x6f706171756570L);long checked=0;int accepted=0;
        for(int scene=0;scene<1000;++scene){
            short[] ground=new short[256],height=new short[256];int low=random.nextInt(65);
            boolean[] air=new boolean[16*16*256];
            for(int z=0;z<16;++z)for(int x=0;x<16;++x){
                int c=z*16+x;ground[c]=(short)(80+random.nextInt(81));height[c]=(short)(ground[c]+random.nextInt(32));
                for(int y=ground[c];y<256;++y)air[(y*16+z)*16+x]=true;
            }
            // Some full-width tunnels; others affect only a small part of a patch.
            for(int hole=0;hole<5;++hole){int x0=random.nextInt(16),z0=random.nextInt(16),y0=low+random.nextInt(90);
                for(int y=y0;y<Math.min(256,y0+random.nextInt(5)+1);++y)
                    for(int z=z0;z<Math.min(16,z0+3);++z)for(int x=x0;x<Math.min(16,x0+3);++x)air[(y*16+z)*16+x]=true;
            }
            int[] tops=LodSolidPatches.prove(ground,height,low,(x,y,z)->!air[(y*16+z)*16+x]);
            for(int p=0;p<tops.length;++p){
                int x0=p%4*4,z0=p/4*4,min=256;boolean solid=true;
                for(int z=z0;z<z0+4;++z)for(int x=x0;x<x0+4;++x)min=Math.min(min,Math.min(ground[z*16+x],height[z*16+x]));
                for(int y=low;y<min-2;++y)for(int z=z0;z<z0+4;++z)for(int x=x0;x<x0+4;++x){solid&=!air[(y*16+z)*16+x];++checked;}
                int expected=solid&&min-2>low?min-2:0;
                if(tops[p]!=expected)throw new AssertionError("False solid proof or lost patch");
                if(tops[p]>0)++accepted;
            }
        }
        short[] flat=new short[256];Arrays.fill(flat,(short)256);int[] calls={0};
        LodSolidPatches.prove(flat,flat,0,(x,y,z)->{++calls[0];return true;});
        if(calls[0]!=16*16*254)throw new AssertionError("Volume scan is not bounded by one chunk");
        System.out.println("PASS: "+accepted+" solid patches, "+checked+" independently checked voxels; maximum scan "+calls[0]+" blocks");
    }
}
