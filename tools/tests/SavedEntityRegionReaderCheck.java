package makamys.neodymium.lod;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import btw.entity.mechanical.source.WindMillEntity;
import btw.entity.mechanical.source.VerticalWindMillEntity;

/** Run with the disposable FW-SAVED-ENTITY-FAR-FLAT region file. */
public final class SavedEntityRegionReaderCheck {
    public static void main(String[] args) throws Exception {
        List<SavedEntityRegionReader.Record> records = new ArrayList<>();
        int cursor = 0;
        while (cursor < 1024) cursor = SavedEntityRegionReader.scan(new File(args[0]), 0, 5, cursor, 37, records);
        if (records.size() != 2) throw new AssertionError("expected two windmills, got " + records.size());
        if (!records.get(0).nbt.getString("id").equals("WindMill")
                || !records.get(1).nbt.getString("id").equals("fcWindMillVertical"))
            throw new AssertionError("unexpected entity IDs");
        File file=new File(args[0]);
        List<SavedEntityRegionReader.Record> full=new ArrayList<>();
        SavedEntityRegionReader.scan(file,0,5,0,1024,full,128);
        if(full.size()!=records.size())throw new AssertionError("whole-header / 37-entry cursor mismatch");
        for(int i=0;i<full.size();i++){
            SavedEntityRegionReader.Record a=full.get(i),b=records.get(i);
            if(a.chunkX!=b.chunkX||a.chunkZ!=b.chunkZ||!a.nbt.equals(b.nbt))
                throw new AssertionError("whole-header changed entity data "+i);
        }
        List<SavedEntityRegionReader.Record> limited=new ArrayList<>();
        SavedEntityRegionReader.scan(file,0,5,0,1024,limited,1);
        if(limited.size()!=1 || !limited.get(0).nbt.equals(records.get(0).nbt))
            throw new AssertionError("bounded read didn't retain the first complete record");
        WindMillEntity horizontal = new WindMillEntity(null);
        horizontal.readFromNBT(records.get(0).nbt);
        VerticalWindMillEntity vertical = new VerticalWindMillEntity(null);
        vertical.readFromNBT(records.get(1).nbt);
        if (horizontal.posZ != 2968.5 || vertical.posZ != 3032.5 || !horizontal.alignedToX
                || horizontal.rotation != records.get(0).nbt.getFloat("fRotation")
                || vertical.rotation != records.get(1).nbt.getFloat("fRotation"))
            throw new AssertionError("saved model state did not survive reconstruction");
        for (int i=0;i<8;i++) {
            if (i<4 && horizontal.getBladeColor(i) != records.get(0).nbt.getInteger("iBladeColors"+i))
                throw new AssertionError("horizontal blade color " + i);
            if (vertical.getBladeColor(i) != records.get(1).nbt.getInteger("iBladeColors"+i))
                throw new AssertionError("vertical blade color " + i);
        }
        System.out.println("saved entity region: two windmills, pig excluded, model state restored");
    }
}
