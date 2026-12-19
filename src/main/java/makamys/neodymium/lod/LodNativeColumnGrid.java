package makamys.neodymium.lod;

import java.util.BitSet;
import gnu.trove.iterator.TLongIterator;

/** Bounded direct lookup for the published native draw columns near the player. */
final class LodNativeColumnGrid {
    private static final int SIDE=128;
    private final BitSet local=new BitSet(SIDE*SIDE);
    private long originX,originZ;
    private LodLongSet overflow;
    long replacements;
    boolean hasOverflow(){return overflow!=null;}

    /** The publisher retains ownership of the input until the next replacement. */
    void replace(LodLongSet columns,int centerX,int centerZ){
        ++replacements;
        originX=(long)centerX-SIDE/2;
        originZ=(long)centerZ-SIDE/2;
        local.clear();
        overflow=null;
        for(TLongIterator it=columns.iterator();it.hasNext();){
            long key=it.next();
            int slot=index(LodMath.chunkKeyX(key),LodMath.chunkKeyZ(key));
            if(slot>=0)local.set(slot);
            else overflow=columns;
        }
    }

    boolean contains(int cx,int cz){
        int slot=index(cx,cz);
        if(slot>=0)return local.get(slot);
        return overflow!=null&&overflow.contains(LodMath.chunkKey(cx,cz));
    }

    private int index(int cx,int cz){
        long x=cx-originX,z=cz-originZ;
        if(x<0||z<0||x>=SIDE||z>=SIDE)return -1;
        return (int)(x+z*SIDE);
    }
}
