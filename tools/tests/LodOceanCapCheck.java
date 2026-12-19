package makamys.neodymium.lod;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.src.Block;
import net.minecraft.src.NBTTagCompound;
import net.minecraft.src.NBTTagList;

/** An enclosed cave below water must not turn the visible ocean into a detached solid cap. */
public class LodOceanCapCheck {
    static Method scan;
    static LodSample sample(int[] ids)throws Exception{
        LodSample sample=new LodSample(0,0,LodSample.SOURCE_CLIENT);
        LodSampler.Column column=new LodSampler.Column(){public int id(int y){return y>=0&&y<ids.length?ids[y]:0;}public int meta(int y){return 0;}};
        LodVegetation.Builder detail=new LodVegetation.Builder(-1);
        for(int i=0;i<256;++i)scan.invoke(null,sample,i,column,ids.length-1,detail);
        detail.finish(sample);return sample;
    }

    private static LodSample sampleDeck(Block roof, int skyLight, int roofColumns) {
        NBTTagCompound level = new NBTTagCompound();
        NBTTagList sections = new NBTTagList();
        level.setTag("Sections", sections);

        byte[] bedrockToGround = new byte[4096];
        Arrays.fill(bedrockToGround, (byte) Block.stone.blockID);
        for (int y = 0; y < 3; ++y)
            sections.appendTag(section(y, bedrockToGround, new byte[2048]));

        byte[] ground = new byte[4096];
        Arrays.fill(ground, 0, 13 * 256, (byte) Block.stone.blockID);
        byte[] sky = new byte[2048];
        Arrays.fill(sky, 15 * 128, 16 * 128, (byte) (skyLight | skyLight << 4));
        sections.appendTag(section(3, ground, sky));

        byte[] deck = new byte[4096];
        Arrays.fill(deck, 0, roofColumns, (byte) roof.blockID);
        sections.appendTag(section(4, deck, new byte[2048]));
        return LodSampler.sampleNBT(level, 0, 0, LodSample.SOURCE_DISK, -1);
    }

    private static NBTTagCompound section(int y, byte[] blocks, byte[] sky) {
        NBTTagCompound section = new NBTTagCompound();
        section.setByte("Y", (byte) y);
        section.setByteArray("Blocks", blocks);
        section.setByteArray("Data", new byte[2048]);
        section.setByteArray("SkyLight", sky);
        return section;
    }

    private static void checkAirGap(LodSample sample) {
        long detached = sample.detached[0];
        if (sample.height[0] != 61 || DetachedSurface.bottom(detached) != 64
                || DetachedSurface.top(detached) != 65) {
            throw new AssertionError("Short air gap under the deck was filled");
        }
    }

    private static LodStore buildStore(LodSample sample) {
        LodStore store = new LodStore(region -> region.state = LodStore.REGION_LOADED, false);
        store.maxLevel = 4;
        int[] colors = new int[256];
        Arrays.fill(colors, 0xff554433);
        short[] state = new short[256];
        Arrays.fill(state, (short) (Block.stone.blockID << 4));
        store.applySample(sample, colors, colors, state, state, sample.height, new int[256], 0, 1);
        return store;
    }

    private static void checkMeshAirGap(LodStore store, int detail) {
        LodTile tile = store.tiles.get(LodMath.tileKey(detail, 0, 0));
        LodMesher.Input input = new LodMesher.Input(store, tile, LodMesher.gatherEdges(store, tile), 0, 0, true, false);
        LodMesher.Result mesh = new LodMesher().build(input);
        ByteBuffer vertices = ByteBuffer.wrap(mesh.data).order(ByteOrder.LITTLE_ENDIAN);
        boolean underside = false;
        for (int offset = 0; offset < mesh.data.length; offset += 4 * LodMesher.VERTEX_BYTES) {
            float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
            for (int vertex = 0; vertex < 4; ++vertex) {
                float y = vertices.getFloat(offset + vertex * LodMesher.VERTEX_BYTES + 4);
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
            if (low < 63.5f && high > 61.5f)
                throw new AssertionError("Mesh connects ground to a floating roof");
            underside |= low == 64 && high == 64;
        }
        if (!underside)
            throw new AssertionError("Mesh lost the floating underside");
    }

    public static void main(String[] args)throws Exception{
        LodMeshHeightSnapshotCheck.initializeBlocks();
        scan=LodSampler.class.getDeclaredMethod("scanFull",LodSample.class,int.class,LodSampler.Column.class,int.class,LodVegetation.Builder.class);scan.setAccessible(true);
        int cases=0;
        for(int roof=32;roof<=54;roof+=2)for(int fluid:new int[]{8,9,10,11,Block.ice.blockID}){
            int[] ids=new int[128];Arrays.fill(ids,0,7,Block.stone.blockID);Arrays.fill(ids,roof-2,roof,Block.stone.blockID);
            Arrays.fill(ids,roof,63,fluid==Block.ice.blockID?9:fluid);if(fluid==Block.ice.blockID)ids[62]=fluid;
            LodSample sampled=sample(ids);
            if(sampled.height[0]!=63||sampled.block[0]!=fluid||sampled.detached[0]!=0)
                throw new AssertionError("Sealed underwater cave erased its surface: fluid="+fluid+" roof="+roof+" top="+sampled.height[0]+" block="+sampled.block[0]);
            ++cases;
        }
        // A real solid bridge above an air gap and a lake still has two visible surfaces.
        int[] bridge=new int[128];Arrays.fill(bridge,0,30,Block.stone.blockID);Arrays.fill(bridge,30,63,9);Arrays.fill(bridge,90,94,Block.stone.blockID);
        LodSample sampled=sample(bridge);
        if(sampled.height[0]!=63||sampled.block[0]!=9||sampled.detached[0]==0)throw new AssertionError("Exposed bridge or lake was discarded");
        LodSample deck = sampleDeck(Block.stone, 8, 256);
        checkAirGap(deck);
        checkAirGap(sampleDeck(Block.planks, 0, 256));
        LodSample cave = sampleDeck(Block.stone, 0, 256);
        if (cave.height[0] != 65 || cave.detached[0] != 0)
            throw new AssertionError("A sealed shallow natural cavity detached the terrain above it");
        LodStore deckStore = buildStore(deck);
        checkMeshAirGap(deckStore, 0);
        checkMeshAirGap(deckStore, 2);
        LodStore singleBlock = buildStore(sampleDeck(Block.stone, 8, 1));
        if (singleBlock.tiles.get(LodMath.tileKey(1, 0, 0)).detachedAt(0) == 0
                || singleBlock.tiles.get(LodMath.tileKey(2, 0, 0)).detachedAt(0) != 0)
            throw new AssertionError("A lone block should survive the first reduction without filling a distant cell");
        System.out.println("PASS: "+cases+" sealed fluid cavities, two bridge and lake surfaces, short saved air gaps through exact/coarse meshes, and bounded coarse roofs");
    }
}
