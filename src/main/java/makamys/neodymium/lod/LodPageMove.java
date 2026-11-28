package makamys.neodymium.lod;

/** Copy before publishing a cross-page address; failed transfers retain the complete old mesh. */
final class LodPageMove {
    interface Transfer { boolean copy(int sourcePage,int sourceFirst,int targetPage,int targetFirst,int count); }

    static boolean move(LodTile tile,int sourcePage,LodPageRanges source,
                        int targetPage,LodPageRanges target,Transfer transfer) {
        if(source==target||sourcePage==targetPage||tile.gpuPage!=sourcePage||tile.gpuFirstVertex<0||tile.gpuVertexCount<=0)
            throw new IllegalArgumentException("Invalid page move");
        int count=tile.gpuVertexCount,first=target.allocate(count);
        if(first<0)return false;
        boolean committed=false;
        try {
            if(!transfer.copy(sourcePage,tile.gpuFirstVertex,targetPage,first,count))return false;
            source.release(tile.gpuFirstVertex,count);
            tile.gpuPage=targetPage;tile.gpuFirstVertex=first;
            committed=true;return true;
        } finally {
            if(!committed)target.release(first,count);
        }
    }
}
