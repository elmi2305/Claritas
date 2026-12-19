package makamys.neodymium.benchmark;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import makamys.neodymium.item.TeleportWand;
import makamys.neodymium.lod.LodManager;
import makamys.neodymium.renderer.TeleportTransition;
import net.minecraft.server.MinecraftServer;
import net.minecraft.src.*;

/** Opt-in, disposable integrated-world regression. Enqueue the game's actual attack/use
 * bindings; neither the wand click handler nor its movement/packet helpers are invoked here. */
final class WandInputRoute {
    private static final String FIXTURE="LOD-RENDER-BENCH";
    static volatile WandInputRoute active;
    final Map<String,Object> result=new LinkedHashMap<>();
    private final IntegratedServer server;
    private final String username;
    private final double x,y,z;
    private final float yaw,pitch;
    private final long began=System.nanoTime();
    private int stage;
    private long click,returned,landed;
    private ChunkCoordinates target;
    private volatile boolean equipped;
    private volatile String serverFailure;
    private boolean sawCover;
    private boolean unsafe;
    private final boolean memorySurvey;
    private long groundHold;
    private volatile ChunkCoordinates serverProbe;
    private volatile Boolean previouslyLoaded;

    WandInputRoute(Minecraft mc,boolean memorySurvey){
        this.memorySurvey=memorySurvey;
        server=mc.getIntegratedServer();
        if(server==null||!FIXTURE.equals(server.getFolderName())||mc.thePlayer.dimension!=0)
            throw new IllegalStateException("Wand route is restricted to the disposable Overworld fixture");
        username=mc.thePlayer.username;
        x=mc.thePlayer.posX;y=mc.thePlayer.posY;z=mc.thePlayer.posZ;
        yaw=mc.thePlayer.rotationYaw;pitch=mc.thePlayer.rotationPitch;
        result.put("origin",Arrays.asList(x,y,z));
        result.put("input","KeyBinding.onTick: configured attack / use keys, processed by normal game ticks");
    }

    // Server-thread fixture setup only. Both tested relocations must be made by the wand.
    static void serverTick(MinecraftServer server){
        WandInputRoute route=active;
        if(route==null||route.server!=server||route.serverFailure!=null)return;
        if(route.equipped){
            ChunkCoordinates col=route.serverProbe;
            if(col!=null&&route.previouslyLoaded==null)
                route.previouslyLoaded=server.worldServerForDimension(0).theChunkProviderServer.chunkExists(col.posX>>4,col.posZ>>4);
            return;
        }
        EntityPlayerMP p=server.getConfigurationManager().getPlayerEntity(route.username);
        if(p==null)return;
        Item wand=null;
        for(Item it:Item.itemsList)if(it instanceof TeleportWand){wand=it;break;}
        if(wand==null){route.serverFailure="Wand is not registered";return;}
        server.getCommandManager().executeCommand(server,"gamemode creative "+p.username);
        if(!p.capabilities.isCreativeMode){route.serverFailure="Could not enable creative in fixture";return;}
        p.inventory.mainInventory[p.inventory.currentItem]=new ItemStack(wand);
        p.inventoryContainer.detectAndSendChanges();
        p.capabilities.isFlying=true;
        p.sendPlayerAbilities();
        p.playerNetServerHandler.setPlayerLocation(route.x,route.y,route.z,route.yaw,route.pitch);
        route.equipped=true;
    }

    // Read just the region's four-byte location entry. Opening an absent chunk via a
    // world accessor here would generate the very terrain this test must distinguish.
    private static boolean savedChunk(Path root,int x,int z) throws IOException {
        Path region=root.resolve("r."+(x>>5)+"."+(z>>5)+".mca");
        if(Files.notExists(region))return false;
        try(RandomAccessFile file=new RandomAccessFile(region.toFile(),"r")){
            file.seek(4L*((x&31)+32*(z&31)));return file.readInt()!=0;
        }
    }

    /** Null while running; otherwise a descriptive failure or an empty success string. */
    String frame(Minecraft mc){
        long now=System.nanoTime();
        if(serverFailure!=null)return serverFailure;
        if(now-began>120_000_000_000L){
            result.put("timedOutLandingCover",TeleportTransition.active());
            result.put("timedOutFrameReady",mc.thePlayer!=null&&LodManager.landingFrameReady());
            result.put("timedOutOrbitalDrawn",LodManager.orbitalLandingDrawn(mc));
            if(mc.thePlayer!=null && mc.theWorld!=null)result.put("timedOutNativeChunk",!mc.theWorld.getChunkFromChunkCoords(
                    (int)Math.floor(mc.thePlayer.posX/16),(int)Math.floor(mc.thePlayer.posZ/16)).isEmpty());
            result.put("timedOutClientDead",mc.thePlayer==null||mc.thePlayer.isDead);
            if(mc.thePlayer!=null)result.put("timedOutPosition",Arrays.asList(mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ));
            return "Timed out at wand stage "+stage;
        }
        if(mc.thePlayer==null||mc.theWorld==null||mc.currentScreen!=null)return null;
        if(stage==0){
            if(!equipped||!mc.thePlayer.capabilities.isCreativeMode||!TeleportWand.isHeld(mc))return null;
            // Let the normal slot/ability/position packets and interpolation settle.
            if(now-began<2_000_000_000L)return null;
            result.put("aliveBeforeClick",!mc.thePlayer.isDead);
            if(mc.thePlayer.isDead)return "The client player was already dead before the wand click";
            target=LodManager.pickTerrain(mc.theWorld,mc.thePlayer.getPosition(1),mc.thePlayer.getLookVec());
            if(target==null)return "No rendered LOD terrain under crosshair";
            int cx=target.posX>>4,cz=target.posZ>>4;
            result.put("targetColumn",Arrays.asList(target.posX,target.posZ));
            if(Math.hypot(target.posX-x,target.posZ-z)<4096)return "A long jump was not targeted";
            boolean saved;
            try{saved=savedChunk(mc.mcDataDir.toPath().resolve("saves/"+FIXTURE+"/region"),cx,cz);}
            catch(IOException e){return "Could not inspect fixture region: "+e;}
            result.put("chunkAlreadySaved",saved);
            if(saved)return "Fixture target has been visited already; choose another camera yaw";
            if(!mc.theWorld.getChunkFromChunkCoords(cx,cz).isEmpty())return "Destination already loaded on client";
            serverProbe=target;stage=-1;
        }else if(stage==-1){
            if(previouslyLoaded==null)return null;
            result.put("chunkAlreadyLoadedOnServer",previouslyLoaded);
            if(previouslyLoaded)return "Destination already loaded on server";
            if(memorySurvey)poolCheckpoint("beforeClick");
            KeyBinding.onTick(mc.gameSettings.keyBindAttack.keyCode);click=now;stage=1;
        }else if(stage==1){
            if(Math.abs(mc.thePlayer.posX-(target.posX+.5))>.01||Math.abs(mc.thePlayer.posZ-(target.posZ+.5))>.01)return null;
            sawCover|=TeleportTransition.active();
            if(landed==0){
                landed=now;result.put("ackMs",(now-click)/1e6);
                result.put("destination",Arrays.asList(mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ));
            }
            Chunk chunk=mc.theWorld.getChunkFromChunkCoords(target.posX>>4,target.posZ>>4);
            if(chunk.isEmpty())return null;
            if(!result.containsKey("nativeChunkMs"))result.put("nativeChunkMs",(now-click)/1e6);
            if(TeleportTransition.active()||!LodManager.landingFrameReady()||now-landed<1_000_000_000L)return null;
            result.put("landingCoverSeen",sawCover);
            result.put("usableDestinationMs",(now-click)/1e6);
            result.put("surfaceHeight",chunk.getHeightValue(target.posX&15,target.posZ&15));
            result.put("groundMask",LodManager.statistics().get("nativeHandoffs"));
            if(!sawCover)return "Destination did not exercise the landing transition";
            AxisAlignedBB body=mc.thePlayer.boundingBox;
            java.util.List contacts=mc.theWorld.getCollidingBoundingBoxes(mc.thePlayer,body);
            unsafe=mc.thePlayer.isDead||!contacts.isEmpty();
            result.put("landingBody",body.toString());
            result.put("landingContacts",contacts.toString());
            result.put("landingDead",mc.thePlayer.isDead);
            int foot=(int)Math.floor(body.minY+.0001);
            int top=-1;
            // Independent oracle: use absolute coordinates for the world's block
            // lookup. The production picker instead reads chunk-local block IDs.
            for(int h=mc.theWorld.getHeight()-1;h>=0;--h){
                Material m=mc.theWorld.getBlockMaterial(target.posX,h,target.posZ);
                if(m.blocksMovement()||m==Material.water){top=h;break;}
            }
            result.put("actualSurfaceBlockY",top);
            result.put("feetY",body.minY);
            boolean standingAtSurface=top>=0&&Math.abs(body.minY-(top+1))<.01;
            boolean clearance=mc.theWorld.getCollidingBlockBounds(AxisAlignedBB.getBoundingBox(body.minX,body.minY+.0001,body.minZ,
                    body.maxX,body.minY+2,body.maxZ)).isEmpty();
            result.put("atSurface",standingAtSurface);
            result.put("twoBlockClearance",clearance);
            unsafe|=!standingAtSurface||!clearance;
            result.put("landingBlockIdsBelowFeetAbove",Arrays.asList(mc.theWorld.getBlockId(target.posX,foot-1,target.posZ),
                    mc.theWorld.getBlockId(target.posX,foot,target.posZ),mc.theWorld.getBlockId(target.posX,foot+1,target.posZ)));
            if(memorySurvey){poolCheckpoint("usableGround");groundHold=System.nanoTime();stage=3;return null;}
            KeyBinding.onTick(mc.gameSettings.keyBindUseItem.keyCode);
            returned=now;stage=2;
        }else if(stage==3){
            long elapsed=now-groundHold;
            if(elapsed>=1_000_000_000L&&!result.containsKey("ground1s"))poolCheckpoint("ground1s");
            if(elapsed>=4_000_000_000L&&!result.containsKey("ground4s"))poolCheckpoint("ground4s");
            if(elapsed<15_000_000_000L)return null;
            poolCheckpoint("ground15s");
            KeyBinding.onTick(mc.gameSettings.keyBindUseItem.keyCode);returned=System.nanoTime();stage=2;
        }else if(stage==2){
            if(Math.hypot(mc.thePlayer.posX-x,mc.thePlayer.posZ-z)>.05||Math.abs(mc.thePlayer.posY-y)>3)return null;
            if(!result.containsKey("returnAckMs"))result.put("returnAckMs",(now-returned)/1e6);
            if(TeleportTransition.active()||!LodManager.landingFrameReady())return null;
            result.put("usableReturnMs",(now-returned)/1e6);
            result.put("orbitalDrawnAfterReturn",LodManager.orbitalLandingDrawn(mc));
            result.put("nativeChunkAfterReturn",!mc.theWorld.getChunkFromChunkCoords((int)Math.floor(x/16),(int)Math.floor(z/16)).isEmpty());
            result.put("returnPosition",Arrays.asList(mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ));
            result.put("aliveAfterReturn",!mc.thePlayer.isDead);
            if(mc.thePlayer.isDead)return "Client player is dead after the return";
            return unsafe?"Destination survival, surface or clearance check failed":"";
        }
        return null;
    }
    private void poolCheckpoint(String phase){
        Map<String,Object> point=new LinkedHashMap<>();
        point.put("utc",java.time.Instant.now().toString());
        point.put("backend",BenchmarkHooks.backend());
        result.put(phase,point);
    }
}
