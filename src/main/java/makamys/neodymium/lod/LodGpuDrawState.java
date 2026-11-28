package makamys.neodymium.lod;

import java.util.IdentityHashMap;

/** GPU-thread draw dependencies. Unseen uploads cannot invalidate unchanged visible commands. */
final class LodGpuDrawState {
    private final IdentityHashMap<LodTile,LodGpu.OriginGroup> visible=new IdentityHashMap<>();
    long geometryRevision,membershipRevision,ignoredGeometryChanges;

    void forgetVisibleTiles(){visible.clear();}
    void assign(LodTile tile,LodGpu.OriginGroup group){visible.put(tile,group);}
    void changed(LodTile tile){changed(tile,false);}

    /** Called after the tile's GPU layout has been published. */
    void changed(LodTile tile,boolean waterMembershipChanged){
        LodGpu.OriginGroup group=visible.get(tile);
        if(group!=null){
            group.commandsDirty=true;
            if(waterMembershipChanged||!group.matches(tile))++membershipRevision;
            ++geometryRevision;
        }else if(tile.gpuVertexCount>0&&visible.containsKey(tile)){
            ++membershipRevision;
            ++geometryRevision;
        }else ++ignoredGeometryChanges;
    }
    void clear(){forgetVisibleTiles();++membershipRevision;++geometryRevision;}
}
