package makamys.neodymium.lod;

import btw.entity.mechanical.source.VerticalWindMillEntity;
import btw.entity.mechanical.source.WindMillEntity;
import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import makamys.neodymium.renderer.WorldCurvature;
import net.minecraft.src.*;
import org.lwjgl.opengl.GL11;

/** Client-only rendering of a small, explicitly supported set of saved entities. */
public final class SavedEntityProxies {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Claritas saved entities"); thread.setDaemon(true); return thread;
    });
    private static final int MAX_REGIONS = 64, MAX_RECORDS = 128, MAX_DRAWN = 32;
    private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("neodymium.lod.zoomedEntities", "true"));
    private static final double MIN_PROJECTED_PIXELS = Math.max(1.0,
            Double.parseDouble(System.getProperty("neodymium.lod.zoomedEntityMinPixels", "3.0")));
    private static final WorldCurvature.Position CURVED = new WorldCurvature.Position();
    private static final Set<UUID> LOADED_IDS = new HashSet<>();
    private static final double BASE_DISTANCE=131072.0, MAX_DISTANCE=4*BASE_DISTANCE;
    private static final long REFRESH_NANOS = 20_000_000_000L;
    private static World world;
    private static Future<ScanResult> pending;
    private static List<Proxy> proxies = new ArrayList<>();
    private static long nextScan;
    private static double scanX, scanZ, scanRadius, scanMillis;
    private static int scannedRegionCount;
    private static Entity rendering;
    private static int visitedSkipped, lastDrawn;

    private static final class Proxy {
        final SavedEntityRegionReader.Record record;
        Entity entity;
        boolean failed;
        Proxy(SavedEntityRegionReader.Record record) { this.record = record; }
    }
    private static final class ScanResult {
        final List<SavedEntityRegionReader.Record> records=new ArrayList<>();
        int regions;
        double millis;
    }
    private static final class Region {
        final Path file; final int x, z; final double distance;
        Region(Path file, int x, int z, double distance) { this.file=file; this.x=x; this.z=z; this.distance=distance; }
    }

    /** This is true only inside the synchronous call to a known proxy renderer. */
    public static boolean renderingProxy() { return rendering != null; }
    public static int snapshotSize() { return proxies.size(); }
    public static int visitedSkipped() { return visitedSkipped; }
    public static int lastDrawn() { return lastDrawn; }
    public static boolean scanPending() { return pending != null; }
    public static int scannedRegions() { return scannedRegionCount; }
    public static double scanMillis() { return scanMillis; }
    public static double scanRadius() { return scanRadius; }

    public static void reset() {
        if (pending != null) pending.cancel(true);
        world = null;
        pending = null;
        proxies = List.of();
        LOADED_IDS.clear();
        nextScan = 0;
        visitedSkipped = lastDrawn = 0;
        scanRadius=scanMillis=0; scannedRegionCount=0;
    }

    public static int render(Minecraft mc, ICamera camera, float partial) {
        World current = mc.theWorld;
        visitedSkipped=lastDrawn=0;
        if (world != current) {
            reset();
            world = current;
        }
        if (!ENABLED
                || current == null || !mc.isSingleplayer() || mc.getIntegratedServer() == null || current.provider.dimensionId != 0
                || mc.renderViewEntity == null || !LodManager.isActive() || !LodSettings.fullWorld()
                || LodZoom.magnification() < 8.0) return 0;
        WorldServer server = mc.getIntegratedServer().worldServerForDimension(0);
        if (server == null || !(server.theChunkProviderServer instanceof LodHooks.ServerResidency)) return 0;
        LodVisitedRegions visited=((LodHooks.ServerResidency)server.theChunkProviderServer).claritas$visitedRegions();
        double viewX = mc.renderViewEntity.posX, viewZ = mc.renderViewEntity.posZ;
        double zoom=LodZoom.magnification();
        double baseFov=70.0+mc.gameSettings.fovSetting*40.0;
        double pixelScale=zoom*mc.displayHeight/(2.0*Math.tan(Math.toRadians(baseFov)*0.5));
        // Only allowlisted windmills are read. Search wider only if a sixteen-block
        // bounding span could reach the minimum apparent size; actual models are checked below.
        double visibleReach=Math.min(LodSettings.radius(),16.0*pixelScale/MIN_PROJECTED_PIXELS);
        double desiredRadius=visibleReach<=BASE_DISTANCE?BASE_DISTANCE:
                visibleReach<=2*BASE_DISTANCE?2*BASE_DISTANCE:MAX_DISTANCE;
        if (Math.max(Math.abs(viewX - scanX), Math.abs(viewZ - scanZ)) >= 1024 && nextScan != 0) {
            if (pending != null) pending.cancel(true);
            pending = null;
            proxies = List.of();
            nextScan = 0;
        }
        if (pending != null && pending.isDone()) {
            try {
                List<Proxy> fresh = new ArrayList<>();
                ScanResult scan=pending.get();
                for (SavedEntityRegionReader.Record record : scan.records) fresh.add(new Proxy(record));
                scannedRegionCount=scan.regions;scanMillis=scan.millis;
                proxies = fresh;
            } catch (Exception ignored) { proxies = new ArrayList<>(); }
            pending = null;
        }
        long now=System.nanoTime();
        if (pending == null && (now >= nextScan || desiredRadius>scanRadius)) {
            if (server.getSaveHandler() instanceof SaveHandler) {
                File dir = ((SaveHandler)server.getSaveHandler()).getWorldDirectory();
                scanX = viewX;
                scanZ = viewZ;
                scanRadius=desiredRadius;
                pending=IO.submit(() -> scan(dir, viewX, viewZ,desiredRadius));
                nextScan=now+REFRESH_NANOS;
            }
        }
        if (proxies.isEmpty() || makamys.neodymium.benchmark.RendererBenchmark.hideSavedProxyDraws) return 0;
        boolean loadedBuilt = false;
        int drawn=0, built=0;
        try {
            for (Proxy proxy : proxies) {
                if (drawn >= MAX_DRAWN) break;
                int cx=proxy.record.chunkX,cz=proxy.record.chunkZ;
                // A visited region may contain unsaved changes or an entity that moved
                // since the snapshot. Fail closed until the next world session.
                if (visited.mightHaveLoaded(cx,cz)) { visitedSkipped++; continue; }
                // ChunkProviderClient.chunkExists unconditionally returns true.
                if (!current.getChunkFromChunkCoords(cx,cz).isEmpty() || proxy.failed) continue;
                NBTTagList pos=proxy.record.nbt.getTagList("Pos");
                double x=((NBTTagDouble)pos.tagAt(0)).data,y=((NBTTagDouble)pos.tagAt(1)).data,z=((NBTTagDouble)pos.tagAt(2)).data;
                double dx=x-RenderManager.renderPosX,dy=y-RenderManager.renderPosY,dz=z-RenderManager.renderPosZ;
                double distance=Math.sqrt(dx*dx+dy*dy+dz*dz);
                if (distance > MAX_DISTANCE || !(distance > 0) || distance>visibleReach) continue;
                if (proxy.entity == null) {
                    if (built++ >= 2) continue;
                    try {
                        Entity entity=proxy.record.nbt.getString("id").equals("WindMill")
                                ? new WindMillEntity(current) : new VerticalWindMillEntity(current);
                        entity.readFromNBT(proxy.record.nbt);
                        proxy.entity=entity;
                    } catch (RuntimeException ex) { proxy.failed=true; continue; }
                }
                Entity entity=proxy.entity;
                if (!loadedBuilt) {
                    LOADED_IDS.clear();
                    for (Object item : current.loadedEntityList)
                        if (item instanceof Entity) LOADED_IDS.add(((Entity)item).getUniqueID());
                    loadedBuilt = true;
                }
                if (LOADED_IDS.contains(entity.getUniqueID())) continue;
                AxisAlignedBB visual = entity.getVisualBoundingBox();
                if (visual == null) visual = entity.boundingBox;
                double edge=visual.getAverageEdgeLength()*entity.renderDistanceWeight;
                if (edge*pixelScale/distance < MIN_PROJECTED_PIXELS) continue;
                AxisAlignedBB box=WorldCurvature.curveBounds(visual,RenderManager.renderPosX,
                        RenderManager.renderPosY,RenderManager.renderPosZ,CURVED);
                if (!camera.isBoundingBoxInFrustum(box)) continue;
                Render renderer=RenderManager.instance.getEntityRenderObject(entity);
                if (renderer == null) continue;
                float radius=WorldCurvature.radiusAtEye(RenderManager.renderPosY);
                if (radius>0) {
                    WorldCurvature.curveRelative(CURVED,dx,dy,dz,radius,WorldCurvature.surfaceRadius(radius,RenderManager.renderPosY));
                    dx=CURVED.x;dy=CURVED.y;dz=CURVED.z;
                }
                GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
                try {
                    // The allowlisted machinery is outdoors. Its unloaded client
                    // chunk cannot supply the normal RenderManager light sample.
                    OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 0, 240);
                    GL11.glColor4f(1, 1, 1, 1);
                    rendering=entity;
                    renderer.doRender(entity,dx,dy,dz,entity.rotationYaw,partial);
                    drawn++;
                } finally { rendering=null; GL11.glPopAttrib(); }
            }
        } finally {
            if (loadedBuilt) LOADED_IDS.clear();
        }
        lastDrawn=drawn;
        return drawn;
    }

    private static ScanResult scan(File save, double x, double z,double radius) throws IOException {
        long start=System.nanoTime();
        ScanResult result=new ScanResult();
        List<Region> regions=new ArrayList<>();
        Path directory=save.toPath().resolve("region");
        if (!Files.isDirectory(directory)) return result;
        try (DirectoryStream<Path> stream=Files.newDirectoryStream(directory,"r.*.*.mca")) {
            int seen=0;
            for (Path path : stream) {
                if (Thread.currentThread().isInterrupted() || ++seen > 4096) break;
                String[] name=path.getFileName().toString().split("\\.");
                if (name.length != 4) continue;
                try {
                    int rx=Integer.parseInt(name[1]),rz=Integer.parseInt(name[2]);
                    double dx=rx*512.0+256-x,dz=rz*512.0+256-z, distance=dx*dx+dz*dz;
                    if (distance <= (radius+512)*(radius+512)) regions.add(new Region(path,rx,rz,distance));
                } catch (NumberFormatException ignored) { }
            }
        }
        regions.sort(Comparator.comparingDouble(r -> r.distance));
        List<SavedEntityRegionReader.Record> records=result.records;
        for (int i=0;i<Math.min(MAX_REGIONS,regions.size()) && records.size()<MAX_RECORDS;i++) {
            if (Thread.currentThread().isInterrupted()) break;
            Region region=regions.get(i);
            ++result.regions;
            List<SavedEntityRegionReader.Record> found=new ArrayList<>();
            try {
                long modified=Files.getLastModifiedTime(region.file).toMillis(), length=Files.size(region.file);
                SavedEntityRegionReader.scan(region.file.toFile(),region.x,region.z,0,1024,found,MAX_RECORDS-records.size());
                if (modified==Files.getLastModifiedTime(region.file).toMillis() && length==Files.size(region.file))
                    for (SavedEntityRegionReader.Record record : found) {
                        if (records.size() == MAX_RECORDS) break;
                        records.add(record);
                    }
            } catch (IOException ignored) { }
        }
        result.millis=(System.nanoTime()-start)/1e6;
        return result;
    }
    private SavedEntityProxies() {}
}
