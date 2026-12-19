package makamys.neodymium.lod;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import net.minecraft.src.CompressedStreamTools;
import net.minecraft.src.NBTTagCompound;
import net.minecraft.src.NBTTagDouble;
import net.minecraft.src.NBTTagList;

/** Read-only, incremental Anvil entity discovery. Call from an I/O worker, never the render thread. */
final class SavedEntityRegionReader {
    private static final int SECTOR = 4096, MAX_PAYLOAD = 2 * 1024 * 1024;
    private static final int MAX_ENTITIES_PER_CHUNK = 256;

    static final class Record {
        final int chunkX, chunkZ;
        final NBTTagCompound nbt;
        Record(int chunkX, int chunkZ, NBTTagCompound nbt) {
            this.chunkX = chunkX; this.chunkZ = chunkZ; this.nbt = nbt;
        }
    }

    /** Scan at most chunkBudget location entries; returns the next cursor (1024 means done). */
    static int scan(File path, int regionX, int regionZ, int cursor, int chunkBudget,
                    List<Record> records) throws IOException {
        return scan(path,regionX,regionZ,cursor,chunkBudget,records,Integer.MAX_VALUE);
    }

    static int scan(File path,int regionX,int regionZ,int cursor,int chunkBudget,
                    List<Record> records,int recordLimit) throws IOException {
        if (cursor < 0 || cursor > 1024 || chunkBudget < 1 || recordLimit < 0) throw new IllegalArgumentException();
        int end = Math.min(1024, cursor + Math.min(chunkBudget, 1024));
        // Opening an existing file in read-only mode cannot create or repair world files.
        try (RandomAccessFile file = new RandomAccessFile(path, "r")) {
            long fileSize=file.length();
            if (fileSize < 2L * SECTOR || records.size() >= recordLimit) return end;
            // Location entries occupy one contiguous 4 KiB header. Read this
            // cursor window in bulk instead of seeking back once per chunk.
            byte[] header=new byte[(end-cursor)*4];
            file.seek(cursor*4L);
            file.readFully(header);
            ByteBuffer locations=ByteBuffer.wrap(header);
            for (int i = cursor; i < end; i++) {
                if (Thread.currentThread().isInterrupted() || records.size() >= recordLimit) return 1024;
                int location = locations.getInt(), sector = location >>> 8, count = location & 255;
                long offset = (long) sector * SECTOR;
                if (sector < 2 || count == 0 || offset + 5 > fileSize) continue;
                file.seek(offset);
                int length = file.readInt();
                if (length < 2 || length > MAX_PAYLOAD || length + 4L > (long) count * SECTOR
                        || offset + length + 4L > fileSize) continue;
                int compression = file.readUnsignedByte();
                byte[] bytes = new byte[length - 1];
                file.readFully(bytes);
                try {
                    ByteArrayInputStream source = new ByteArrayInputStream(bytes);
                    java.io.InputStream inflated = compression == 1 ? new GZIPInputStream(source)
                            : compression == 2 ? new InflaterInputStream(source) : null;
                    if (inflated == null) continue;
                    try (java.io.InputStream bounded = new LimitedInput(inflated, MAX_PAYLOAD);
                         ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                        byte[] block = new byte[8192];
                        int read;
                        while ((read = bounded.read(block)) != -1) output.write(block, 0, read);
                        byte[] decoded = output.toByteArray();
                        if (!validNbt(decoded)) continue;
                        DataInputStream input = new DataInputStream(new ByteArrayInputStream(decoded));
                        NBTTagCompound root = CompressedStreamTools.read(input);
                        NBTTagList entities = root.getCompoundTag("Level").getTagList("Entities");
                        int cx = regionX * 32 + (i & 31), cz = regionZ * 32 + (i >>> 5);
                        for (int j = 0; j < Math.min(entities.tagCount(), MAX_ENTITIES_PER_CHUNK) && records.size()<recordLimit; j++) {
                            if (!(entities.tagAt(j) instanceof NBTTagCompound nbt)) continue;
                            String id = nbt.getString("id");
                            if (!id.equals("WindMill") && !id.equals("fcWindMillVertical")) continue;
                            NBTTagList pos = nbt.getTagList("Pos");
                            if (pos.tagCount() != 3 || !(pos.tagAt(0) instanceof NBTTagDouble x)
                                    || !(pos.tagAt(1) instanceof NBTTagDouble y)
                                    || !(pos.tagAt(2) instanceof NBTTagDouble z)) continue;
                            if (!Double.isFinite(x.data) || !Double.isFinite(y.data) || !Double.isFinite(z.data)
                                    || Math.floor(x.data / 16) != cx || Math.floor(z.data / 16) != cz) continue;
                            records.add(new Record(cx, cz, nbt));
                        }
                    }
                } catch (IOException | RuntimeException badChunk) {
                    // A partial concurrent save or corrupt chunk is retried on the next scan.
                }
            }
        }
        return end;
    }

    // Minecraft's NBT reader allocates arrays from lengths in the stream. Validate
    // the complete shape first so a torn/corrupt save cannot request huge arrays.
    private static boolean validNbt(byte[] bytes) {
        try {
            ByteBuffer in = ByteBuffer.wrap(bytes);
            int type = in.get() & 255;
            if (type != 10) return false;
            skipString(in);
            payload(in, type, 0);
            return !in.hasRemaining();
        } catch (RuntimeException invalid) { return false; }
    }
    private static void skipString(ByteBuffer in) {
        int length = in.getShort() & 65535;
        skip(in, length);
    }
    private static void skip(ByteBuffer in, long count) {
        if (count < 0 || count > in.remaining()) throw new IllegalArgumentException();
        in.position(in.position() + (int) count);
    }
    private static void payload(ByteBuffer in, int type, int depth) {
        if (depth > 64) throw new IllegalArgumentException();
        switch (type) {
            case 1: skip(in, 1); break;
            case 2: skip(in, 2); break;
            case 3: case 5: skip(in, 4); break;
            case 4: case 6: skip(in, 8); break;
            case 7: skip(in, in.getInt()); break;
            case 8: skipString(in); break;
            case 9:
                int element = in.get() & 255, count = in.getInt();
                if (count < 0 || count > 65536 || element > 11 || (element == 0 && count != 0))
                    throw new IllegalArgumentException();
                for (int i = 0; i < count; i++) payload(in, element, depth + 1);
                break;
            case 10:
                while (true) {
                    int child = in.get() & 255;
                    if (child == 0) break;
                    skipString(in); payload(in, child, depth + 1);
                }
                break;
            case 11: skip(in, 4L * in.getInt()); break;
            default: throw new IllegalArgumentException();
        }
    }

    private static final class LimitedInput extends java.io.FilterInputStream {
        private int left;
        LimitedInput(java.io.InputStream in, int limit) { super(in); left = limit; }
        @Override public int read() throws IOException {
            if (left == 0) throw new EOFException("NBT decompression limit");
            int value = in.read(); if (value >= 0) left--; return value;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (left == 0) throw new EOFException("NBT decompression limit");
            int count = in.read(b, off, Math.min(len, left)); if (count > 0) left -= count; return count;
        }
    }
}
