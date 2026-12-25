package makamys.neodymium.benchmark;

import net.minecraft.src.*;
import makamys.neodymium.config.Config;
import makamys.neodymium.lod.LodLoading;
import makamys.neodymium.lod.GuiLodSettings;
import makamys.neodymium.lod.LodManager;
import makamys.neodymium.lod.LodSettings;
import makamys.neodymium.lod.LodZoom;
import makamys.neodymium.mixin.benchmark.GuiScreenBenchmarkAccess;

import com.google.gson.GsonBuilder;
import java.io.*;
import java.lang.management.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

/** Lightweight CPU frame-cadence recorder. No synchronous GPU queries or per-frame file writes. */
public final class RendererBenchmark {
    // Global across client and integrated server. Players remain live so networking/camera work.
    public static volatile boolean freezeEntities;
    private static final boolean AUTO = Boolean.getBoolean("btw.benchmark.auto");
    private static final boolean VISUAL_ONLY = Boolean.getBoolean("btw.benchmark.visualOnly");
    private static final Properties config = new Properties();
    private static final long[] frames = new long[AUTO && !VISUAL_ONLY ? 2_000_000 : 0];
    private static int count;
    private static int progressMark, windowStart;
    private static int loadingTurnCapture=-1;
    private static long windowSince;
    private static long refinementPoll,refinementStable;
    private static final List<Map<String,Object>> loadingProgress=new ArrayList<>();
    private static final int[] HORIZON_QUALITY_SECONDS={86,152};
    private static int horizonQualityCapture;
    private static long joined, previous, started, lastPoll, stableSince, gcCount, gcMillis, heapPeak,heapSampledAt;
    private static long lastProgress;
    private static int pendingPeak, warmupPendingPeak;
    private static long longestReady;
    private static boolean settledSpeedupStarted, settledSpeedupFinished;
    private static double nextWarmupCapture = 60;
    private static final List<Map<String,Object>> warmupProgress = new ArrayList<>();
    private static double settleSeconds=5;
    private static boolean initialized, launched, finished;
    private static int requestedWidth,requestedHeight;
    private static boolean exclusiveFocus;
    private static long focusChecks,focusFailures;
    private static int entityPixelStage;
    private static int coverageStage=-1, coverageHold;
    private static float coverageOffsetX,coverageOffsetY;

    public static void offsetCoverageProjection(int width,int height){
        if(AUTO&&VISUAL_ONLY&&coverageStage>=0&&(coverageOffsetX!=0||coverageOffsetY!=0))
            org.lwjgl.opengl.GL11.glTranslatef(2*coverageOffsetX/width,2*coverageOffsetY/height,0);
    }
    private static void setCoverageOffset(int i) {
        // Shift the complete clip projection, not a crop or a texture in the image.
        coverageOffsetX=i>=16?0:((i&3)+.5f)/4-.5f;
        coverageOffsetY=i>=16?0:((i>>2)+.5f)/4-.5f;
    }
    /** Suppress only submitted saved proxy draws, not scanning; inert outside the opt-in visual test. */
    public static boolean hideSavedProxyDraws;
    private static boolean savedProxyWitness;
    private static boolean stopAccepted;
    private static long[] stressFrames;
    private static int stressCount;
    private static long stressPrevious;
    private static int zoomStage=-1;
    private static int validationCycles=1,zoomCyclesCompleted,stressCyclesCompleted;
    private static boolean zoomDone;
    private static long zoomSince,zoomStable;
    private static final double[] ZOOM_STEPS={4,16,64,64,64,1};
    private static final float[] ZOOM_YAW_OFFSETS={0,0,0,.5f,90,0};
    private static final double[] CONTINUITY_ZOOM={16,16,16,1};
    private static final float[] CONTINUITY_YAW={0,8,0,0};
    private static final String[] CONTINUITY_POSES={"zoom-in","turn","turn-back","zoom-out"};
    private static final double[] CONTINUITY_TIMES={.1,2,10};
    private static final String[] CONTINUITY_TIMES_NAMES={"100ms","2s","10s"};
    private static final double[] WHEEL_ZOOM={16,8,16,32,16,1};
    private static final String[] WHEEL_POSES={"hold16","down8","back16","up32","down16","release"};
    private static final double[] WHEEL_TIMES={.15,1,3};
    private static final String[] WHEEL_TIMES_NAMES={"150ms","1s","3s"};
    private static boolean zoomContinuity;
    private static boolean zoomRefine;
    private static HorizonAimRoute aimRoute;
    private static boolean aimDiagnostic;
    private static final int[] REFINE_TIMES={1,5,10,20,40,60,80,120,160,240};
    private static int zoomCapture;
    private static final float[] TURN_OFFSETS={.25f,1,5,30,90,180,0};
    private static final float[] TURN_REVERSAL_OFFSETS={180,0};
    private static final float[] RESIDENCY_YAWS={0,180,180,0,0,90,180,270,360,360};
    private static final String[] RESIDENCY_NAMES={"origin","snap-first","snap-hold","return-first","return-hold",
            "spin-90","spin-180","spin-270","spin-first","spin-hold"};
    private static int residencyStep=-1,residencyApplied=-1;
    private static long residencyFrameStart,residencySince;
    private static final double[] TURN_CAPTURE_SECONDS={.1,.5,1,10};
    private static final String[] TURN_CAPTURE_NAMES={"early","500ms","1s","10s"};
    private static int turnStage=-1;
    private static boolean turnsDone;
    private static int turnCapture;
    private static long turnSince;
    private static int altitudeStage=-1;
    private static boolean altitudeDone,altitudeEarly;
    private static long altitudeSince,altitudeStable;
    private static final double[] ALTITUDE_Y={68.62,128,320,1792,2304,16384,65536,131072,1000,2000,4000,8000,Double.NaN};
    private static final String[] ALTITUDE_NAMES={"surface","128","320","1792","2304","16384","65536","131072","1000","2000","4000","8000","restore"};
    private static int[] altitudeViews={0,1,2,3,4,5,6,7,12};
    private static final int[] ALTITUDE_PROGRESS_SECONDS={10,60,120};
    private static int altitudeProgressMark;
    private static boolean expectedNeodymium;
    private static int diagnosticStage = -1, diagnosticFrames;
    private static long diagnosticSince, diagnosticStart;
    private static boolean savedFixed, savedIndirect, savedCull;
    private static final String[] DIAGNOSTICS = {"shader-direct", "shader-indirect", "fixed-direct", "fixed-indirect", "shader-indirect-no-face-buckets", "fixed-indirect-no-face-buckets"};
    private static int validationStage;
    private static boolean validationClouds;
    private static boolean flightValidation, flightSettling, flightDone;
    private static int flightCapture;
    private static long flightSince, flightStable;
    private static long validationSince, validationStable;
    private static int settingsStage;
    private static long settingsSince;
    private static boolean settingsChecked;
    private static int settingsOriginalRadius,settingsOriginalQuality,visualStartupCapture;
    private static int overviewStage;
    private static final double[] STARTUP_CAPTURE_SECONDS={0.1,0.5,1,3,10,60,120};
    private static Map<String,Object> settingsValidation;
    private static int handoffCapture=-1;
    private static long handoffSince;
    private static int handoffDirection=1;
    private static final double[] HANDOFF_OFFSETS={0,1,2,4,8,12,16,24,32};
    private static int temporalStage=-1,temporalFrame;
    private static boolean temporalDone,temporalSavedLod;
    private static boolean editHooksChecked;
    private static long temporalSince;
    private static int temporalHandoffs;
    private static final String[] TEMPORAL_NAMES={"lod","native-only"};
    public static boolean unattendedVisual(){return AUTO && VISUAL_ONLY && !exclusiveFocus;}
    public static boolean audioDisabled(){return AUTO&&!Boolean.parseBoolean(System.getProperty("btw.benchmark.audio","true"));}
    private static int stressStage=-1,stressFlightShot;
    private static boolean stressDone;
    private static long stressSince,stressStable;
    private static boolean stressReloaded;
    private static Object stressCycleEpoch;
    private static int coarseStage=-1,savedRadius,savedQuality;
    private static long coarseSince,coarseStable;
    private static int visualDiagnostic=-1;
    private static long visualDiagnosticSince;
    private static boolean visualDiagnosticDone,visualSavedLod,visualSavedCull,visualSavedFixed;
    private static final String[] STRESS_NAMES={"flight-stop","stop-horizon","stop-down","stop-turn",
            "teleport-100-early","teleport-100-ready","teleport-500-early","teleport-500-ready",
            "teleport-2048-early","teleport-2048-ready","teleport-20000-early","teleport-20000-ready",
            "teleport-131072-early","teleport-131072-ready","teleport-negative-262144-early","teleport-negative-262144-ready",
            "return-early","return-ready","world-rejoin"};
    private static final double[] STRESS_X={480,480,480,480,100,100,500,500,2048,2048,20000,20000,131072,131072,-262144,-262144,0,0,0};
    private static final int[] STRESS_SECONDS={10,4,6,4,1,15,1,20,1,20,1,30,1,40,1,60,1,30,15};
    private record EdgeStage(String name, boolean opposite, double zoom, double seconds, boolean ready) {}
    private static final EdgeStage[] EDGE_STAGES = {
            new EdgeStage("opposite-early", true, 4, 1, false),
            new EdgeStage("opposite-ready", true, 4, 3, true),
            new EdgeStage("opposite-zoom-early", true, 16, .1, false),
            new EdgeStage("opposite-zoom-ready", true, 16, 3, true),
            new EdgeStage("return-early", false, 4, 1, false),
            new EdgeStage("return-ready", false, 4, 3, true),
            new EdgeStage("world-rejoin", false, 4, 3, true)
    };
    private static final EdgeStage[] EDGE_EDIT_STAGES = {
            new EdgeStage("live-edit", false, 1, 1, false),
            new EdgeStage("edited-return", false, 4, 3, true),
            new EdgeStage("world-rejoin", false, 4, 3, true)
    };
    private static GuiVideoSettings settingsMenu;
    private static final String[] VALIDATION_NAMES = {"overview-clear", "horizon-west", "horizon-south", "horizon-north", "horizon-east", "transition-moved"};
    private static final float[] VALIDATION_YAWS = {Float.NaN, 90, 0, 180, 270, 90};
    private static double x, y, z;
    private static float yaw, pitch;
    private static java.nio.file.Path output;
    private static final Map<String, Object> report = new LinkedHashMap<String, Object>();

    private static double number(String key, double fallback) {
        return Double.parseDouble(config.getProperty(key, Double.toString(fallback)));
    }
    private static boolean flag(String key, boolean fallback) {
        return Boolean.parseBoolean(config.getProperty(key, Boolean.toString(fallback)));
    }
    private static boolean lodReady(Minecraft mc) {
        if(!LodManager.isActive())return !Config.lodEnabled;
        return LodManager.visualReady();
    }
    private static void poll(Minecraft mc) {
        java.nio.file.Path file = mc.mcDataDir.toPath().resolve("benchmark.properties");
        try {
            if (Files.exists(file)) {
                Properties next = new Properties();
                try (InputStream in = Files.newInputStream(file)) { next.load(in); }
                config.clear(); config.putAll(next);
            }
        } catch (IOException e) { throw new RuntimeException("Cannot read benchmark.properties", e); }
        boolean nextFreeze = flag("freezeEntities", AUTO);
        if (started != 0 && nextFreeze != freezeEntities) report.put("controlsChangedDuringSample", true);
        freezeEntities = nextFreeze;
    }
    public static void beforeFrame(Minecraft mc) {
        if (!AUTO) return;
        long now = System.nanoTime();
        if (!initialized) {
            poll(mc);
            settleSeconds=VISUAL_ONLY?2:number("settleSeconds",5);
            if(!Double.isFinite(settleSeconds)||settleSeconds<1||settleSeconds>600)
                throw new IllegalArgumentException("Invalid benchmark settling interval");
            validationCycles=(int)number("validationCycles",1);
            if(validationCycles<1||validationCycles>5)throw new IllegalArgumentException("Invalid benchmark validation cycle count");
            String requested=config.getProperty("altitudeViews","").trim();
            if(!requested.isEmpty()){
                String[] names=requested.split(",");altitudeViews=new int[names.length];
                for(int i=0;i<names.length;++i){
                    int index=Arrays.asList(ALTITUDE_NAMES).indexOf(names[i].trim());
                    if(index<0)throw new IllegalArgumentException("Unknown benchmark altitude view: "+names[i]);
                    altitudeViews[i]=index;
                }
            }
            expectedNeodymium = "neodymium".equals(config.getProperty("renderer", "neodymium"));
            aimDiagnostic=VISUAL_ONLY&&flag("horizonAimRoute",false);
            if(aimDiagnostic)LodZoom.benchmarkAim(2); // disable speculative work during warmup
            initialized = true;
        }
        if (now - lastPoll >= 1_000_000_000L && (started == 0 || finished)) { poll(mc); lastPoll = now; }
        if(flag("stopRequested",false)&&!stopAccepted) {
            stopAccepted=true;
            if(output!=null)finish(mc,"stopped_by_control",now);else mc.shutdown();
            return;
        }
        if(stopAccepted)return;
        if (finished) {
            if(residencyStep>=0&&mc.thePlayer!=null){
                float angle=yaw+RESIDENCY_YAWS[residencyStep];
                mc.thePlayer.setPositionAndRotation(x,y,z,angle,pitch);
                mc.thePlayer.prevRotationYaw=angle;mc.thePlayer.prevRotationPitch=pitch;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;
                residencyFrameStart=now;residencyApplied=residencyStep;return;
            }
            if(turnStage>=0&&mc.thePlayer!=null){
                float angle=yaw+validationTurnOffsets()[turnStage];
                mc.thePlayer.setPositionAndRotation(x,y,z,angle,pitch);
                mc.thePlayer.prevRotationYaw=angle;mc.thePlayer.prevRotationPitch=pitch;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;return;
            }
            if(altitudeStage>=0 && mc.thePlayer!=null){
                int index=altitudeViews[altitudeStage];
                double height=Double.isNaN(ALTITUDE_Y[index])?y:ALTITUDE_Y[index];
                float angle=index==ALTITUDE_Y.length-1?pitch:index==0?4:index==1?30:60;
                mc.thePlayer.setPositionAndRotation(x,height,z,yaw,angle);
                mc.thePlayer.prevRotationYaw=yaw;mc.thePlayer.prevRotationPitch=angle;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;return;
            }
            if(zoomStage>=0 && mc.thePlayer!=null){
                float angle=aimRoute!=null?aimRoute.before(yaw):zoomRefine||zoomContinuity&&flag("zoomWheelSteps",false)
                        ?yaw:yaw+(zoomContinuity?CONTINUITY_YAW:ZOOM_YAW_OFFSETS)[zoomStage];
                float look=aimRoute==null?pitch:aimRoute.pitch(pitch);
                mc.thePlayer.setPositionAndRotation(x,y,z,angle,look);
                mc.thePlayer.prevRotationYaw=angle;mc.thePlayer.prevRotationPitch=look;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;return;
            }
            if(temporalStage>=0 && mc.thePlayer!=null){
                mc.thePlayer.setPositionAndRotation(x,y,z,yaw,pitch);
                mc.thePlayer.prevRotationYaw=yaw;mc.thePlayer.prevRotationPitch=pitch;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;return;
            }
            if(visualDiagnostic>=0 && mc.thePlayer!=null){
                mc.thePlayer.setPositionAndRotation(x,y,z,yaw,pitch);
                mc.thePlayer.prevRotationYaw=yaw;mc.thePlayer.prevRotationPitch=pitch;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;return;
            }
            if(coarseStage>=0 && mc.thePlayer!=null){
                float a=new float[]{90,0,180,270}[coarseStage];
                mc.thePlayer.setPositionAndRotation(x,350,z,a,12);
                mc.thePlayer.prevRotationYaw=a;mc.thePlayer.prevRotationPitch=12;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;return;
            }
            if(stressStage>=0 && mc.thePlayer!=null){
                EdgeStage[] edgeStages = activeEdgeStages();
                if(edgeStages != null) {
                    EdgeStage edge = edgeStages[stressStage];
                    boolean edit = edgeStages == EDGE_EDIT_STAGES && stressStage == 0;
                    double nextX = edit ? 29999904.5 : edge.opposite ? -29999432.5 : x;
                    float nextPitch = edit ? -30.5f : edge.opposite ? -6.2f : pitch;
                    if (placeStressCamera(mc, nextX, edge.opposite ? -56.5 : z,
                            edge.opposite ? 90 : yaw, nextPitch, now, true)) {
                        LodZoom.benchmark(edge.zoom);
                    }
                    return;
                }
                double dx=STRESS_X[stressStage];
                if(stressStage==0)dx*=Math.min(1,(now-stressSince)/1e10);
                float viewPitch=stressStage==2?88:35,viewYaw=stressStage<=2?270:yaw;
                placeStressCamera(mc,x+dx,z,viewYaw,viewPitch,now,stressStage!=0);
                return;
            }
            if (diagnosticStage >= 0 && mc.thePlayer != null) {
                mc.thePlayer.setPositionAndRotation(x,y,z,yaw,pitch);
                mc.thePlayer.motionX = mc.thePlayer.motionY = mc.thePlayer.motionZ = 0;
                return;
            }
            if (flightValidation && mc.thePlayer != null) {
                double seconds=Math.min(30,(now-flightSince)/1e9);
                mc.thePlayer.setPositionAndRotation(x-seconds*24,y,z,90,25);
                mc.thePlayer.prevRotationYaw=90;mc.thePlayer.prevRotationPitch=25;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;
                return;
            }
            if(handoffCapture>=0 && mc.thePlayer!=null){
                double move=handoffDirection*Math.min(32,(now-handoffSince)/1e9*4),angle=Math.toRadians(yaw);
                mc.thePlayer.setPositionAndRotation(x-Math.sin(angle)*move,y,z+Math.cos(angle)*move,yaw,pitch);
                mc.thePlayer.prevRotationYaw=yaw;mc.thePlayer.prevRotationPitch=pitch;
                mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;return;
            }
            if (validationStage > 0 && mc.thePlayer != null) {
                float angle = validationStage == 1 ? yaw : VALIDATION_YAWS[validationStage - 1];
                double viewX = x + (validationStage == 6 ? 32 : 0);
                mc.thePlayer.setPositionAndRotation(viewX, y, z, angle, validationStage == 1 ? pitch : validationStage == 6 ? 32 : 12);
                mc.thePlayer.prevRotationYaw = angle; mc.thePlayer.prevRotationPitch = mc.thePlayer.rotationPitch;
                mc.thePlayer.motionX = mc.thePlayer.motionY = mc.thePlayer.motionZ = 0;
            }
            return;
        }
        if (AUTO && !launched) {
            launched = true;
            requestedWidth=(int)number("visualWidth",0);requestedHeight=(int)number("visualHeight",0);
            exclusiveFocus=flag("validationExclusiveFocus",false);
            if(exclusiveFocus){
                if(!"LOD-RENDER-BENCH".equals(config.getProperty("world")))throw new IllegalStateException("Exclusive input validation needs the disposable fixture");
                mc.gameSettings.borderlessFullscreen=false;
                if(!mc.isFullScreen())mc.toggleFullscreen();else mc.refreshFullscreen();
                requestedWidth=Display.getDesktopDisplayMode().getWidth();
                requestedHeight=Display.getDesktopDisplayMode().getHeight();
            }else if(number("visualWidth",0)>0 && number("visualHeight",0)>0) {
                int width=(int)number("visualWidth",854),height=(int)number("visualHeight",480);
                try {Display.setDisplayMode(new org.lwjgl.opengl.DisplayMode(width,height));}
                catch(org.lwjgl.LWJGLException e){throw new RuntimeException(e);}
                mc.displayWidth=width;mc.displayHeight=height;
            }
            String world = config.getProperty("world", "LOD-RENDER-BENCH");
            if (!Files.isRegularFile(mc.mcDataDir.toPath().resolve("saves").resolve(world).resolve("level.dat")))
                throw new IllegalStateException("Missing benchmark fixture: " + world + ". Run tools/benchmark.ps1 first.");
            mc.gameSettings.enableVsync = false;
            Display.setVSyncEnabled(false);
            mc.gameSettings.limitFramerate = 0;
            mc.gameSettings.renderDistance = (int)number("renderDistance", 0);
            mc.gameSettings.debugScreenState = 0;
            mc.gameSettings.hideGUI = true;
            mc.gameSettings.pauseOnLostFocus = false;
            mc.launchIntegratedServer(world, world, null);
        }
        if (mc.theWorld == null || mc.thePlayer == null || mc.currentScreen != null) return;
        makamys.neodymium.lod.LodZoom.benchmark(number("zoom",1));
        if(aimDiagnostic)LodZoom.benchmarkAim(2);
        if (joined == 0) {
            if(exclusiveFocus && !mc.inGameHasFocus)mc.setIngameFocus();
            x = AUTO ? number("cameraX", mc.thePlayer.posX) : mc.thePlayer.posX;
            z = AUTO ? number("cameraZ", mc.thePlayer.posZ) : mc.thePlayer.posZ;
            y = AUTO ? number("cameraY", mc.thePlayer.posY) : mc.thePlayer.posY;
            yaw = AUTO ? (float)number("cameraYaw", mc.thePlayer.rotationYaw) : mc.thePlayer.rotationYaw;
            pitch = AUTO ? (float)number("cameraPitch", mc.thePlayer.rotationPitch) : mc.thePlayer.rotationPitch;
            if(!BenchmarkHooks.placeCamera(mc,x,y,z,yaw,pitch))return;
            if (BenchmarkHooks.lastCameraJumpAckMillis > 0) {
                report.put("initialJumpAckMillis", BenchmarkHooks.lastCameraJumpAckMillis);
            }
            joined = now;
            savedProxyWitness=VISUAL_ONLY&&flag("savedProxyPixelWitness",false);
            hideSavedProxyDraws=savedProxyWitness;
            if(flag("validationEntities",false)&&!flag("entityPixelWitness",false))report.put("validationEntitySpawn",BenchmarkHooks.spawnValidationEntities(
                    mc,x,z,number("validationEntityDistance",0),yaw,flag("validationEntitiesPersist",false)));
            try {
                String id = Instant.now().toString().replace(':', '-');
                output = mc.mcDataDir.toPath().resolve("benchmarks").resolve(id);
                Files.createDirectories(output);
                report.put("protocolVersion", "claritas-benchmark-v1");
                report.put("sourceHarness", "BTW-source/c7e64240014c65ad69a45a33f20fab9426df2b61");
                report.put("status", "warming_up"); report.put("startedUtc", Instant.now().toString());
                report.put("timing", VISUAL_ONLY ? "Visual inspection only; no FPS sample" : "CPU frame-loop end-to-end cadence; not GPU time or presentation latency");
                report.put("visualOnly", VISUAL_ONLY);
                report.put("java", System.getProperty("java.version"));
                report.put("jvmArgs", ManagementFactory.getRuntimeMXBean().getInputArguments());
                report.put("heapMaxBytes", Runtime.getRuntime().maxMemory());
                List<String> collectors=new ArrayList<>();
                for(GarbageCollectorMXBean collector:ManagementFactory.getGarbageCollectorMXBeans())collectors.add(collector.getName());
                Collections.sort(collectors);report.put("garbageCollectors",collectors);
                List<String> runtimeControls=new ArrayList<>();
                for(String arg:ManagementFactory.getRuntimeMXBean().getInputArguments())
                    if(arg.startsWith("-XX:")&&!arg.startsWith("-XX:ErrorFile="))runtimeControls.add(arg);
                Collections.sort(runtimeControls);report.put("jvmRuntimeControls",runtimeControls);
                report.put("gpu", GL11.glGetString(GL11.GL_RENDERER));
                report.put("renderBackend", BenchmarkHooks.backend());
                report.put("driver", GL11.glGetString(GL11.GL_VERSION));
                report.put("cpuCount", Runtime.getRuntime().availableProcessors());
                report.put("camera", Arrays.asList(x,y,z,yaw,pitch));
                report.put("resolution", Arrays.asList(mc.displayWidth, mc.displayHeight));
                report.put("captureProtocol", "drawable-checked-v2");
                report.put("requestedResolution",Arrays.asList(requestedWidth,requestedHeight));
                report.put("displayDimensions",Arrays.asList(Display.getWidth(),Display.getHeight()));
                report.put("windowUndecorated",Boolean.getBoolean("org.lwjgl.opengl.Window.undecorated"));
                report.put("fullscreen",Display.isFullscreen());
                report.put("renderDistance", mc.gameSettings.renderDistance);
                report.put("vsync", mc.gameSettings.enableVsync);
                report.put("frameLimit", mc.gameSettings.limitFramerate);
                Map<String, Object> graphics = new LinkedHashMap<String, Object>();
                graphics.put("fancyGraphics", mc.gameSettings.fancyGraphics);
                graphics.put("ambientOcclusion", mc.gameSettings.ambientOcclusion);
                graphics.put("advancedOpengl", mc.gameSettings.advancedOpengl);
                graphics.put("fov", mc.gameSettings.fovSetting); graphics.put("gamma", mc.gameSettings.gammaSetting);
                graphics.put("clouds", mc.gameSettings.clouds); graphics.put("particles", mc.gameSettings.particleSetting);
                graphics.put("anaglyph", mc.gameSettings.anaglyph);
                report.put("graphics", graphics);
                report.put("freezeEntities", freezeEntities);
                report.put("audioEnabled",!audioDisabled());
                report.put("nativeLibraryPath",System.getProperty("org.lwjgl.librarypath",""));
                report.put("settings", config);
                save();
                System.out.println("[BENCH] Warmup; reports: " + output.toAbsolutePath());
            } catch (IOException e) { throw new RuntimeException(e); }
        }
        if (AUTO) {
            // Keep the saved fixture viewpoint stable; no mouse focus/input needed.
            double move=0;
            if(flag("loadingMovement",false) && joined!=0){double s=loadingElapsed(now);
                if(s>=120.5)move=s<125.5?4:s<130.5?8:s<135.5?16:s<140.5?32:0;}
            float loadingYaw=aimDiagnostic?yaw+180:yaw;
            if(flag("loadingTurns",false)&&joined!=0){
                double seconds=loadingElapsed(now);
                int stage=(int)((seconds-45)/10);
                if(seconds>=45&&stage<TURN_OFFSETS.length)loadingYaw+=TURN_OFFSETS[stage];
            }
            mc.thePlayer.setPositionAndRotation(x+move, y, z, loadingYaw, pitch);
            mc.thePlayer.motionX = mc.thePlayer.motionY = mc.thePlayer.motionZ = 0;
        }
    }
    public static void afterFrame(Minecraft mc) {
        if (!AUTO) return;
        if(stopAccepted)return;
        if(exclusiveFocus&&joined!=0){
            ++focusChecks;
            if(!mc.isFullScreen()||!Display.isFullscreen()||!Display.isActive()||(mc.currentScreen==null&&!mc.inGameHasFocus)){
                ++focusFailures;stopAccepted=true;report.put("status","invalid_fullscreen_or_focus");
                try{save();}catch(IOException e){throw new RuntimeException(e);}
                mc.shutdown();return;
            }
        }
        if(joined!=0){
            long memoryNow=System.nanoTime();
            if(memoryNow-heapSampledAt>=50_000_000L){sampleHeap();heapSampledAt=memoryNow;}
            if (report.containsKey("initialJumpAckMillis") && !report.containsKey("initialJumpNativeChunkMillis")
                    && mc.theWorld != null && !mc.theWorld.getChunkFromChunkCoords(
                            (int)Math.floor(x / 16), (int)Math.floor(z / 16)).isEmpty()) {
                report.put("initialJumpNativeChunkMillis", BenchmarkHooks.lastCameraJumpAckMillis + (memoryNow - joined) / 1e6);
            }
        }
        // Check after the OS has processed resize events, including throughout a sample.
        // Reading Display's cached dimensions performs no GL query or readback.
        if(joined!=0 && !resolutionMatches(mc)) {
            report.put("invalidDisplayDimensions",Arrays.asList(Display.getWidth(),Display.getHeight(),mc.displayWidth,mc.displayHeight));
            if(!finished)finish(mc,"invalid_display_resolution",System.nanoTime());
            else {report.put("status","invalid_display_resolution");try{save();}catch(IOException e){throw new RuntimeException(e);}mc.shutdown();}
            return;
        }
        if (finished) {
            if(flag("stressTiming",false))recordStressFrame();
            if(coverageStage>=0){
                if(++coverageHold<3)return;
                coverageHold=0;
                String name=coverageStage==16?"coverage-centre-repeat.png":String.format(java.util.Locale.ROOT,"coverage-%02d.png",coverageStage);
                ScreenShotHelper.func_74292_a(output.toFile(),name,mc.displayWidth,mc.displayHeight);
                if(coverageStage==16){
                    report.put("subpixelCoverage","4x4 true projection offsets over one pixel, with central control repeated");
                    report.put("status","complete");coverageStage=-1;
                    try{save();}catch(IOException e){throw new RuntimeException(e);}
                    mc.shutdown();return;
                }
                setCoverageOffset(++coverageStage);return;
            }
            if(entityPixelStage>0){
                if(++entityPixelStage==5){
                    report.put("validationEntityRanges",BenchmarkHooks.validationEntityRanges(mc));
                    report.put("validationEntityRenderCounts",BenchmarkHooks.entityRenderCounts(mc));
                    ScreenShotHelper.func_74292_a(output.toFile(),"entities-on.png",mc.displayWidth,mc.displayHeight);
                    if(savedProxyWitness)hideSavedProxyDraws=true;
                    else BenchmarkHooks.removeValidationEntities(mc);
                }else if(entityPixelStage==9){
                    ScreenShotHelper.func_74292_a(output.toFile(),"entities-off-repeat.png",mc.displayWidth,mc.displayHeight);
                    report.put("entityPixelWitness","scene.png=off, entities-on.png=on, entities-off-repeat.png=off");
                    report.put("status","complete");
                    try{save();}catch(IOException e){throw new RuntimeException(e);}
                    entityPixelStage=0;mc.shutdown();
                }
                return;
            }
            if(WandInputRoute.active!=null){
                WandInputRoute route=WandInputRoute.active;
                String outcome=route.frame(mc);
                if(outcome!=null){
                    route.result.put("passed",outcome.isEmpty());
                    if(!outcome.isEmpty())route.result.put("failure",outcome);
                    report.put("wandInputRoute",route.result);
                    if(flag("terrainMemorySurvey",false)){
                        report.put("gamePid",ProcessHandle.current().pid());
                        report.put("postWandBackend",BenchmarkHooks.backend());
                        report.put("postWandMemory",memorySnapshot());
                    }
                    report.put("status",outcome.isEmpty()?"complete":"invalid_wand_route");
                    try{save();}catch(IOException e){throw new RuntimeException(e);}
                    WandInputRoute.active=null;
                    mc.shutdown();
                }
                return;
            }
            if(BenchmarkHooks.cameraJumpPending())return;
            if(residencyStep>=0)captureResidency(mc);
            else if(turnStage>=0)captureTurns(mc);
            else if(altitudeStage>=0)captureAltitude(mc);
            else if(zoomStage>=0)captureZoom(mc);
            else if(temporalStage>=0)captureTemporal(mc);
            else if(visualDiagnostic>=0)captureVisualDiagnostic(mc);
            else if(coarseStage>=0)captureCoarse(mc);
            else if(stressStage>=0)captureStress(mc);
            else if (diagnosticStage >= 0) diagnosticFrame(mc);
            else if (flightValidation) captureFlight(mc);
            else if(handoffCapture>=0)captureHandoff(mc);
            else if (validationStage > 0) captureValidation(mc);
            else if (settingsStage > 0) captureSettings(mc);
            return;
        }
        if (joined == 0) return;
        long now = System.nanoTime();
        if (AUTO && expectedNeodymium != makamys.neodymium.Neodymium.isActive()) {
            finish(mc, "invalid_backend", now); return;
        }
        if(VISUAL_ONLY && flag("visualStartupCaptures",false) && visualStartupCapture<STARTUP_CAPTURE_SECONDS.length
                && mc.thePlayer!=null && mc.currentScreen==null && !mc.skipRenderWorld){
            double seconds=STARTUP_CAPTURE_SECONDS[visualStartupCapture];double elapsed=(now-joined)/1e9;
            if(elapsed>=seconds){String name=seconds<1?(int)(seconds*1000)+"ms":(int)seconds+"s";
                flightImage(mc,"startup-"+name,elapsed);++visualStartupCapture;}
        }
        if(VISUAL_ONLY && flag("visualStartupCaptures",false) && LodManager.overviewStage()!=overviewStage){
            overviewStage=LodManager.overviewStage();
            if(overviewStage>0)flightImage(mc,"overview-before-L"+overviewStage,(now-joined)/1e9);
        }
        if (number("loadingSeconds",0)>0) { loadingFrame(mc,now); return; }
        if (started == 0 && now-lastProgress > 10_000_000_000L) {
            lastProgress = now;
            System.out.println("[BENCH] Warmup seconds=" + (now-joined)/1e9 + " screen=" + mc.currentScreen
                + " skipRender=" + mc.skipRenderWorld + " pending=" + BenchmarkHooks.pendingRebuilds(mc)
                + " warmupPendingPeak=" + warmupPendingPeak + " bestReadySeconds=" + longestReady/1e9
                + " lodPending=" + LodManager.pending()+" detail="+LodManager.readinessDiagnostics());
        }
        if (started == 0 && now-joined > number("maxWarmupSeconds", 240)*1e9) {
            finish(mc, "invalid_not_ready", now); return;
        }
        if (mc.theWorld == null || mc.thePlayer == null || mc.currentScreen != null || mc.skipRenderWorld) {
            if (started != 0) finish(mc, "invalid_interrupted", now);
            stableSince = 0;
            previous = 0; return;
        }
        if (started == 0) {
            int pending = BenchmarkHooks.pendingRebuilds(mc);
            double elapsed = (now - joined) / 1e9;
            boolean speedup = serviceSettledSpeedup(mc, elapsed);
            boolean nativeReady=pending<=number("readyPendingLimit",8);
            boolean ready=nativeReady&&lodReady(mc);
            boolean startFromCoverage=flag("zoomFromUsefulCoverage",false)||flag("flightFromUsefulCoverage",false);
            boolean usefulOverview=nativeReady&&VISUAL_ONLY&&startFromCoverage&&LodManager.usefulCoverageReady();
            if(ready&&!report.containsKey("firstFullReadySeconds"))report.put("firstFullReadySeconds",elapsed);
            if(flag("lodDiagnostics",false)&&elapsed>=nextWarmupCapture)captureWarmup(elapsed,pending);
            // Live block changes can continuously enqueue a handful of rebuilds even in a settled scene.
            if (!speedup&&(ready||usefulOverview)) { if (stableSince == 0) stableSince = now; } else stableSince = 0;
            warmupPendingPeak = Math.max(warmupPendingPeak, pending);
            if (stableSince != 0) longestReady = Math.max(longestReady, now - stableSince);
            if (elapsed >= number("warmupSeconds", 60) && stableSince != 0 && now-stableSince >= settleSeconds*1e9) {
                Map<String,Object> backend=BenchmarkHooks.backend();
                report.put("renderBackendStart",backend);
                if(AUTO&&expectedNeodymium&&Boolean.TRUE.equals(backend.get("indexedQuadsAvailable"))
                        &&backend.get("renderedTriangles") instanceof Number triangles && triangles.longValue()>0
                        &&!Boolean.TRUE.equals(backend.get("indexedQuads"))) {
                    finish(mc,"invalid_indexed_backend",now);return;
                }
                if (VISUAL_ONLY) {
                    finished = true;
                    report.put("status",ready?"visual_ready":"useful_overview_ready");
                    if(flag("validationZoomContinuity",false))report.put("zoomContinuityInitialFullReady",ready);
                    if(flag("validationFlight",false))report.put("flightInitialFullReady",ready);
                    report.put("warmupActualSeconds", elapsed);
                    report.put("terrainLod", LodManager.statistics());
                    report.put("gpuDiagnostic", RendererGpuProfiler.statistics());
                    report.put("renderBackend", backend);
                    if(flag("observeEntities",false))report.put("observedEntities",BenchmarkHooks.observedEntities(mc));
                    report.put("screenshotResult", ScreenShotHelper.func_74292_a(output.toFile(), "scene.png", mc.displayWidth, mc.displayHeight));
                    if(flag("validationEntities",false)){
                        report.put("validationEntityRanges",BenchmarkHooks.validationEntityRanges(mc));
                        report.put("validationEntityRenderCounts",BenchmarkHooks.entityRenderCounts(mc));
                    }
                    writeSelection(mc,"scene");
                    try {
                        save();
                        Files.write(mc.mcDataDir.toPath().resolve("benchmarks/latest.txt"), output.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8));
                    } catch (IOException e) { throw new RuntimeException(e); }
                    System.out.println("[BENCH] "+(ready?"Visual ready":"Useful overview ready")+"; no FPS measurement; report=" + output.toAbsolutePath());
                    if(flag("visualEditHooks",false)&&!editHooksChecked){editHooksChecked=true;validateEditHooks(mc);}
                    validationClouds=mc.gameSettings.clouds;
                    startValidation(mc, "complete");
                    return;
                }
                started = previous = now;
                gcCount = gc(false); gcMillis = gc(true);
                report.put("workload", "settled-v1");
                report.put("settledSecondsBeforeSample", (now-stableSince)/1e9);
                report.put("warmupActualSeconds", elapsed);
                report.put("pendingRebuildsStart", pending);
                report.put("lodPendingStart", LodManager.pending());
                report.put("readyPendingLimit", number("readyPendingLimit", 8));
                report.put("status", "measuring");
                try { save(); } catch (IOException e) { throw new RuntimeException(e); }
                // Exclude status-file write from first measured interval.
                started = previous = System.nanoTime();
                if(flag("terrainMemorySurvey",false))report.put("sampleStartUtc",Instant.now().toString());
                System.out.println("[BENCH] Measuring " + number("sampleSeconds", 30) + " seconds");
            } else if (elapsed > number("maxWarmupSeconds", 240)) finish(mc, "invalid_not_ready", now);
            return;
        }
        if (count == frames.length) { finish(mc, "invalid_sample_capacity", now); return; }
        frames[count++] = now - previous;
        previous = now;
        if ((count & 255) == 0) {
            heapPeak = Math.max(heapPeak, Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory());
            pendingPeak = Math.max(pendingPeak, BenchmarkHooks.pendingRebuilds(mc));
        }
        if (now-started >= number("sampleSeconds", 30)*1e9) finish(mc, "complete", now);
    }
    private static boolean serviceSettledSpeedup(Minecraft mc,double elapsed){
        if(!flag("loadingSpeedup",false)||settledSpeedupFinished)return false;
        if(!settledSpeedupStarted){
            applyLoadingShortcut(mc,true);
            settledSpeedupStarted=true;
            report.put("startupSpeedupOnSeconds",elapsed);
        }
        if(elapsed<60)return true;
        applyLoadingShortcut(mc,false);
        settledSpeedupFinished=true;
        report.put("startupSpeedupOffSeconds",elapsed);
        return false;
    }
    private static void captureWarmup(double elapsed,int pending){
        Map<String,Object> progress=new LinkedHashMap<>();
        progress.put("elapsedSeconds",elapsed);
        progress.put("nativePending",pending);
        progress.put("terrainLod",LodManager.statistics());
        progress.put("readinessDiagnostics",LodManager.readinessDiagnostics());
        progress.put("memory",memorySnapshot());
        warmupProgress.add(progress);
        report.put("warmupProgress",warmupProgress);
        nextWarmupCapture = (Math.floor(elapsed/120)+1)*120;
        try{save();}catch(IOException error){throw new RuntimeException(error);}
    }
    private static boolean resolutionMatches(Minecraft mc) {
        return Display.getWidth()==mc.displayWidth && Display.getHeight()==mc.displayHeight
                && (requestedWidth==0 || (mc.displayWidth==requestedWidth && mc.displayHeight==requestedHeight));
    }
    private static long gc(boolean millis) {
        long total = 0;
        for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            // ZGC exposes concurrent cycle time separately from its short pauses.
            // Count cycles once and never label concurrent time as a frame pause.
            if(millis&&bean.getName().equals("ZGC Cycles")||!millis&&bean.getName().equals("ZGC Pauses"))continue;
            total += Math.max(0, millis ? bean.getCollectionTime() : bean.getCollectionCount());
        }
        return total;
    }
    /** Separate loading workload: never substitutes for the settled benchmark. Readbacks are
     * excluded from intervals; their wall time still counts toward the requested capture times. */
    private static void loadingFrame(Minecraft mc,long now) {
        boolean afterCoverage=flag("loadingAfterCoverage",false);
        if (afterCoverage && started==0 && (now-joined)/1e9>number("maxWarmupSeconds",240)) {
            finish(mc,"invalid_coverage_timeout",now);
            return;
        }
        if(mc.theWorld==null||mc.thePlayer==null||mc.currentScreen!=null||mc.skipRenderWorld){
            if(started!=0){report.put("loadingInterruptionScreen",mc.currentScreen==null?"none":mc.currentScreen.getClass().getName());finish(mc,"invalid_interrupted",now);}
            previous=0;return;
        }
        boolean speedup=flag("loadingSpeedup",false);
        if(started==0){
            if (afterCoverage && !LodManager.usefulCoverageReady()) return;
            started=windowSince=now;gcCount=gc(false);gcMillis=gc(true);
            report.put("workload",speedup?"loading-speedup-v1":flag("loadingTurns",false)?"loading-turns-v1":"loading-progress-v1");report.put("status","loading");
            if (afterCoverage) {
                report.put("loadingClock","published-coverage");
                report.put("loadingStartedSecondsSinceJoin",(now-joined)/1e9);
            }
            if(speedup)applyLoadingShortcut(mc,true);
        }
        if(previous!=0 && count<frames.length)frames[count++]=now-previous;
        previous=now;
        double elapsed=loadingElapsed(now);
        if(horizonQualityCapture<HORIZON_QUALITY_SECONDS.length&&flag("horizonQualityCheckpoints",false)
                &&elapsed>=HORIZON_QUALITY_SECONDS[horizonQualityCapture]){
            int referenceSeconds=HORIZON_QUALITY_SECONDS[horizonQualityCapture++];
            flightImage(mc,"horizon-reference-"+referenceSeconds+"s",elapsed);
            previous=System.nanoTime();
            return;
        }
        if(flag("loadingTurns",false)&&loadingTurnCapture<TURN_OFFSETS.length*2){
            double target=loadingTurnCapture<0?44.9:45+(loadingTurnCapture/2)*10+((loadingTurnCapture&1)==0?.1:9.9);
            if(elapsed>=target){
                String name=loadingTurnCapture<0?"loading-turn-base":"loading-turn-"+(loadingTurnCapture/2)+((loadingTurnCapture&1)==0?"-early":"-hold");
                flightImage(mc,name,elapsed);++loadingTurnCapture;
                // As with progress captures, exclude synchronous screenshot/report
                // output from frame intervals, while retaining wall-clock positions.
                previous=System.nanoTime();return;
            }
        }
        if(now-refinementPoll>=1_000_000_000L){refinementPoll=now;
            boolean ready=lodReady(mc)&&BenchmarkHooks.pendingRebuilds(mc)<=number("readyPendingLimit",8);
            if(ready){if(refinementStable==0)refinementStable=now;
                if(now-refinementStable>=2_000_000_000L && !report.containsKey("firstRefinedSeconds"))
                    report.put("firstRefinedSeconds",(now-joined)/1e9);
            }else refinementStable=0;
        }
        double target=progressMark==0?10:progressMark==1?60:progressMark==2?120:
                flag("loadingMovement",false)&&progressMark<7?120+(progressMark-2)*5:number("loadingSeconds",120);
        double duration=number("loadingSeconds",120);
        target=Math.min(target,duration);
        if(elapsed<target)return;
        Map<String,Object> p=new LinkedHashMap<>();p.put("elapsedSeconds",elapsed);
        if(speedup)p.put("speedupActive",LodLoading.pacesGame(mc));
        p.put("camera",Arrays.asList(mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ,mc.thePlayer.rotationYaw,mc.thePlayer.rotationPitch));
        long[] times=Arrays.copyOfRange(frames,windowStart,count);Arrays.sort(times);
        double sum=0;for(long n:times)sum+=n;
        p.put("frames",times.length);p.put("averageFps",times.length*1e9/sum);
        if(times.length>0){p.put("p99FrameMs",percentile(times,.99));
            int n=Math.max(1,(int)Math.ceil(times.length*.01));double slow=0;
            for(int i=times.length-n;i<times.length;i++)slow+=times[i];p.put("onePercentLowFps",n*1e9/slow);}
        p.put("terrainLod",LodManager.statistics());p.put("backend",BenchmarkHooks.backend());
        p.put("nativePending",BenchmarkHooks.pendingRebuilds(mc));
        p.put("memory",memorySnapshot());
        p.put("audioCommands",BenchmarkHooks.audioStatistics(mc));
        String name="loading-"+(int)target+"s.png";
        p.put("screenshot",ScreenShotHelper.func_74292_a(output.toFile(),name,mc.displayWidth,mc.displayHeight));
        writeSelection(mc,name.substring(0,name.length()-4));
        loadingProgress.add(p);report.put("loadingProgress",loadingProgress);
        System.out.println("[BENCH] Loading "+elapsed+"s FPS="+p.get("averageFps")+" lod="+LodManager.pending());
        try{save();}catch(IOException e){throw new RuntimeException(e);}
        if(speedup&&progressMark==1)applyLoadingShortcut(mc,false);
        ++progressMark;windowStart=count;windowSince=now;previous=System.nanoTime();
        if(elapsed>=duration)finish(mc,"complete",now);
    }

    private static double loadingElapsed(long now) {
        long origin=flag("loadingAfterCoverage",false)?started:joined;
        return origin==0?0:(now-origin)/1e9;
    }
    private static void applyLoadingShortcut(Minecraft mc,boolean expected){
        int f3=org.lwjgl.input.Keyboard.KEY_F3,right=org.lwjgl.input.Keyboard.KEY_RIGHT;
        LodLoading.keyEvent(mc,f3,true);
        LodLoading.keyEvent(mc,right,true);
        LodLoading.keyEvent(mc,right,false);
        LodLoading.keyEvent(mc,f3,false);
        if(LodLoading.turbo()!=expected)throw new IllegalStateException("F3+Right did not set renderer speedup to "+expected);
        System.out.println("[BENCH] F3+Right renderer speedup "+(expected?"on":"off"));
    }
    private static double percentile(long[] values, double q) {
        return values[Math.max(0, (int)Math.ceil(q*values.length)-1)]/1e6;
    }
    private static void finish(Minecraft mc, String status, long now) {
        finished = true;
        if(flag("terrainMemorySurvey",false)){
            report.put("sampleEndUtc",Instant.now().toString());
            report.put("gamePid",ProcessHandle.current().pid());
            report.put("sampleEndMemory",memorySnapshot());
            report.put("postSampleDetachedCensus",LodManager.benchmarkDetachedCensus());
        }
        report.put("status", status);
        if(flag("validationEntities",false)){
            report.put("validationEntityRanges",BenchmarkHooks.validationEntityRanges(mc));
            report.put("validationEntityRenderCounts",BenchmarkHooks.entityRenderCounts(mc));
        }
        report.put("renderBackend", BenchmarkHooks.backend());
        if(flag("observeEntities",false))report.put("observedEntities",BenchmarkHooks.observedEntities(mc));
        report.put("longestReadySeconds", longestReady/1e9);
        report.put("terrainLod", LodManager.statistics());
        report.put("rendererCaches", BenchmarkHooks.rendererStatistics(mc));
        report.put("gpuDiagnostic", RendererGpuProfiler.statistics());
        report.put("pendingRebuildsEnd", BenchmarkHooks.pendingRebuilds(mc));
        report.put("pendingRebuildsPeakSampled", pendingPeak);
        report.put("gcCount", gc(false)-gcCount); report.put("gcPauseMillis", gc(true)-gcMillis);
        report.put("heapUsedPeakSampledBytes", heapPeak);
        report.put("heapCommittedBytes", Runtime.getRuntime().totalMemory());
        if (count > 0) {
            long[] sorted = Arrays.copyOf(frames, count); Arrays.sort(sorted);
            double sum = 0, slowSum = 0; int slowCount = Math.max(1, (int)Math.ceil(count*.01));
            int above10 = 0, above33 = 0, above50 = 0, above100 = 0;
            for (long n : sorted) { sum += n; if(n>10_000_000) ++above10; if(n>33_333_333) ++above33; if(n>50_000_000) ++above50; if(n>100_000_000) ++above100; }
            for (int i=count-slowCount;i<count;i++) slowSum += sorted[i];
            report.put("frames", count); report.put("measuredSeconds", sum/1e9);
            report.put("averageFps", count*1e9/sum); report.put("meanFrameMs", sum/count/1e6);
            report.put("medianFrameMs", percentile(sorted,.5)); report.put("p95FrameMs", percentile(sorted,.95));
            report.put("p99FrameMs", percentile(sorted,.99)); report.put("worstFrameMs", sorted[count-1]/1e6);
            report.put("onePercentLowFps", 1e9/(slowSum/slowCount));
            report.put("onePercentLowDefinition", "1000 / mean of slowest ceil(frameCount * 0.01) frame intervals in ms");
            report.put("framesAbove10ms", above10);
            report.put("framesAbove10msPercent", 100.0*above10/count);
            report.put("allFramesWithin10ms", above10==0);
            report.put("stuttersAbove33_3ms", above33); report.put("stuttersAbove50ms", above50); report.put("stuttersAbove100ms", above100);
        }
        try {
            try (BufferedWriter out = Files.newBufferedWriter(output.resolve("frames.csv"), StandardCharsets.UTF_8)) {
                out.write("frame,interval_ns\n");
                for (int i=0;i<count;i++) { out.write(Integer.toString(i)); out.write(','); out.write(Long.toString(frames[i])); out.newLine(); }
            }
            report.put("screenshotResult", ScreenShotHelper.func_74292_a(output.toFile(), "scene.png", mc.displayWidth, mc.displayHeight));
            writeSelection(mc,"scene");
            save();
            Files.write(mc.mcDataDir.toPath().resolve("benchmarks/latest.txt"), output.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8));
            System.out.println("[BENCH] " + status + " average FPS=" + report.get("averageFps") + " report=" + output.toAbsolutePath());
        } catch (IOException e) { throw new RuntimeException(e); }
        if (AUTO && "complete".equals(status) && flag("diagnosticSweep", false) && makamys.neodymium.Neodymium.isActive()) {
            savedFixed=makamys.neodymium.config.Config.fixedFunction;
            savedIndirect=makamys.neodymium.config.Config.indirect;
            savedCull=makamys.neodymium.config.Config.cullFaces;
            diagnosticStage=0; beginDiagnostic();
        } else startValidation(mc,status);
    }
    private static void startValidation(Minecraft mc,String status) {
        if(VISUAL_ONLY&&AUTO&&"complete".equals(status)&&flag("orbitalCoverageWitness",false)){
            if(!exclusiveFocus||!makamys.neodymium.lod.LodSettings.fullWorld()||y<1000000)
                throw new IllegalStateException("Coverage test needs a focused, high Full World orbit");
            coverageStage=0;coverageHold=0;setCoverageOffset(0);return;
        }
        if(savedProxyWitness&&"complete".equals(status)){
            if(flag("validationEntities",false))throw new IllegalStateException("Saved witness must not spawn entities");
            report.put("savedProxyPixelWitness",true);
            hideSavedProxyDraws=false;entityPixelStage=1;return;
        }
        if(VISUAL_ONLY&&AUTO&&"complete".equals(status)&&flag("entityPixelWitness",false)){
            if(!flag("validationEntities",false)||flag("validationEntitiesPersist",false))
                throw new IllegalStateException("Pixel witness requires disposable client-only entity fixtures");
            report.put("validationEntitySpawn",BenchmarkHooks.spawnValidationEntities(mc,x,z,number("validationEntityDistance",0),yaw,false));
            entityPixelStage=1;return;
        }
        if(VISUAL_ONLY&&AUTO&&"complete".equals(status)&&flag("validationWandInput",false)){
            WandInputRoute.active=new WandInputRoute(mc,flag("terrainMemorySurvey",false));return;
        }
        if (AUTO && "complete".equals(status) && flag("validationViews", false)) {
            validationClouds = mc.gameSettings.clouds; mc.gameSettings.clouds = false;
            validationStage = 1; validationSince = System.nanoTime();
        } else if (VISUAL_ONLY && "complete".equals(status)) finishValidation(mc);
        else if (AUTO && flag("exitAfterSample", true)) mc.shutdown();
    }
    private static void beginDiagnostic() {
        makamys.neodymium.config.Config.fixedFunction=diagnosticStage==2||diagnosticStage==3||diagnosticStage==5;
        makamys.neodymium.config.Config.indirect=diagnosticStage!=0&&diagnosticStage!=2;
        makamys.neodymium.config.Config.cullFaces=diagnosticStage<4;
        diagnosticSince=System.nanoTime();diagnosticStart=0;diagnosticFrames=0;
    }
    private static void diagnosticFrame(Minecraft mc) {
        long now=System.nanoTime();
        if(now-diagnosticSince<5_000_000_000L)return;
        if(diagnosticStart==0) {diagnosticStart=now;return;}
        ++diagnosticFrames;
        if(now-diagnosticStart<5_000_000_000L)return;
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("diagnosticOnly",true);data.put("seconds",(now-diagnosticStart)/1e9);
        data.put("averageFps",diagnosticFrames*1e9/(now-diagnosticStart));
        data.put("backend",BenchmarkHooks.backend());data.put("gpu",RendererGpuProfiler.statistics());
        report.put("diagnostic-"+DIAGNOSTICS[diagnosticStage],data);
        System.out.println("[BENCH] Diagnostic "+DIAGNOSTICS[diagnosticStage]+" FPS="+data.get("averageFps"));
        try {save();}catch(IOException e){throw new RuntimeException(e);}
        if(++diagnosticStage<DIAGNOSTICS.length) beginDiagnostic();
        else {
            diagnosticStage=-1;makamys.neodymium.config.Config.fixedFunction=savedFixed;
            makamys.neodymium.config.Config.indirect=savedIndirect;makamys.neodymium.config.Config.cullFaces=savedCull;
            startValidation(mc,"complete");
        }
    }
    private static void captureValidation(Minecraft mc) {
        long now = System.nanoTime();
        boolean ready = BenchmarkHooks.pendingRebuilds(mc) <= number("readyPendingLimit", 8)
                && lodReady(mc);
        if (ready) { if (validationStable == 0) validationStable = now; } else validationStable = 0;
        boolean timeout = now - validationSince > 120_000_000_000L;
        if (!timeout && (now - validationSince < 8_000_000_000L || validationStable == 0 || now - validationStable < 2_000_000_000L)) return;
        String name = VALIDATION_NAMES[validationStage - 1];
        String result = ScreenShotHelper.func_74292_a(output.toFile(), name + ".png", mc.displayWidth, mc.displayHeight);
        writeSelection(mc,name);
        Map<String, Object> view = new LinkedHashMap<String, Object>();
        view.put("memory",memorySnapshot());view.put("rendererCaches",BenchmarkHooks.rendererStatistics(mc));view.put("audioCommands",BenchmarkHooks.audioStatistics(mc));
        view.put("ready", !timeout); view.put("clouds", mc.gameSettings.clouds); view.put("camera", Arrays.asList(mc.thePlayer.posX, mc.thePlayer.posY,
                mc.thePlayer.posZ, mc.thePlayer.rotationYaw, mc.thePlayer.rotationPitch));
        view.put("terrainLod", LodManager.statistics()); view.put("screenshot", result);
        view.put("nativeRenderer",BenchmarkHooks.backend());
        view.put("nativePending",BenchmarkHooks.pendingRebuilds(mc));
        view.put("lodVisualReady",LodManager.visualReady());
        view.put("readinessDiagnostics",LodManager.readinessDiagnostics());
        if(flag("stressTiming",false))view.put("cadenceDiagnostic",stressCadence());
        report.put(name, view);
        System.out.println("[BENCH] Validation " + name + " ready=" + !timeout);
        try { save(); } catch (IOException e) { throw new RuntimeException(e); }
        resetStressWindow();
        ++validationStage; validationSince = now; validationStable = 0;
        if (validationStage > VALIDATION_NAMES.length) {
            validationStage = 0;
            if(VISUAL_ONLY && flag("visualHandoff",false)){
                handoffDirection=flag("visualHandoffBackward",false)?-1:1;
                report.put("handoffBackward",handoffDirection<0);
                handoffCapture=0;handoffSince=System.nanoTime();
            }else if(flag("validationFlight",false)) {
                startFlight();
            } else if(VISUAL_ONLY && flag("visualStress",false)){
                startStress();
            } else finishValidation(mc);
        }
    }
    private static void startStress(){
        stressStage=0;stressFlightShot=0;stressStable=0;stressSince=System.nanoTime();
        stressReloaded=false;
        stressCycleEpoch=LodManager.statistics().get("epoch");
        if(stressCyclesCompleted==0){
            report.put("stressPassed",true);
            report.put("stressInitialEpoch",stressCycleEpoch);
            report.put("stressCyclesRequested",validationCycles);
        }
    }
    private static boolean placeStressCamera(Minecraft mc, double nextX, double nextZ, float nextYaw, float nextPitch,
                                             long now, boolean resetTimerAfterJump) {
        boolean waitingForJump = BenchmarkHooks.cameraJumpPending();
        if (!BenchmarkHooks.placeCamera(mc,nextX,y,nextZ,nextYaw,nextPitch)) return false;
        if (waitingForJump && resetTimerAfterJump) { stressSince=now;stressStable=0; }
        mc.thePlayer.prevRotationYaw=nextYaw;mc.thePlayer.prevRotationPitch=nextPitch;
        mc.thePlayer.motionX=mc.thePlayer.motionY=mc.thePlayer.motionZ=0;
        return true;
    }
    private static String cycleCapture(String route,int cyclesCompleted,String stage){
        return cyclesCompleted==0?route+"-"+stage:route+"-cycle-"+(cyclesCompleted+1)+"-"+stage;
    }
    private static EdgeStage[] activeEdgeStages() {
        if (flag("validationWorldEdit",false)) return EDGE_EDIT_STAGES;
        return flag("validationWorldEdges",false) ? EDGE_STAGES : null;
    }
    private static void captureStress(Minecraft mc){
        if(mc.thePlayer==null||mc.theWorld==null||mc.currentScreen!=null||BenchmarkHooks.cameraJumpPending())return;
        long now=System.nanoTime();double seconds=(now-stressSince)/1e9;
        EdgeStage[] edgeStages=activeEdgeStages();
        boolean worldEdges=edgeStages!=null;
        EdgeStage edge=worldEdges?edgeStages[stressStage]:null;
        int stageCount=worldEdges?edgeStages.length:STRESS_NAMES.length;
        if (edgeStages == EDGE_EDIT_STAGES && stressStage == 0) {
            boolean observed = BenchmarkHooks.landmarkEditObserved(mc);
            if (!observed && seconds < 120) return;
            report.put("landmarkEditObserved", observed);
            if (!observed) report.put("stressPassed", false);
        }
        if(!worldEdges&&stressStage==0 && stressFlightShot<2 && seconds>=(stressFlightShot==0?2:5)){
            flightImage(mc,cycleCapture("stress",stressCyclesCompleted,"flight-"+(++stressFlightShot)),seconds);
        }
        boolean needsReady=worldEdges?edge.ready:stressStage>=5 && (stressStage&1)==1 || stressStage==stageCount-1;
        boolean ready=lodReady(mc)&&BenchmarkHooks.pendingRebuilds(mc)<=number("readyPendingLimit",8);
        if(ready){if(stressStable==0)stressStable=now;}else stressStable=0;
        if(seconds<(worldEdges?edge.seconds:STRESS_SECONDS[stressStage]))return;
        boolean settled=stressStable!=0&&now-stressStable>=2_000_000_000L;
        if(needsReady&&!settled&&seconds<120)return;
        String name=cycleCapture("stress",stressCyclesCompleted,worldEdges?edge.name:STRESS_NAMES[stressStage]);flightImage(mc,name,seconds);
        report.put(name+"-ready",settled);
        if(needsReady&&!settled)report.put("stressPassed",false);
        ++stressStage;stressStable=0;stressSince=System.nanoTime();
        if(stressStage==stageCount-1&&!stressReloaded){
            stressReloaded=true;mc.loadWorld((WorldClient)null);
            mc.launchIntegratedServer(config.getProperty("world","LOD-RENDER-BENCH"),"Visual stress copy",null);
            stressSince=System.nanoTime();
        }else if(stressStage==stageCount){
            Object newEpoch=LodManager.statistics().get("epoch");
            boolean epochChanged=stressCycleEpoch!=null&&newEpoch!=null&&!Objects.equals(stressCycleEpoch,newEpoch);
            report.put("stressFinalEpoch",newEpoch);
            report.put(cycleCapture("stress",stressCyclesCompleted,"epoch-changed"),epochChanged);
            if(!epochChanged)report.put("stressPassed",false);
            report.put("stressCyclesCompleted",++stressCyclesCompleted);
            if(stressCyclesCompleted<validationCycles){startStress();return;}
            stressStage=-1;stressDone=true;
            if(flag("visualCoarse",false)){
                savedRadius=LodSettings.radius();savedQuality=Config.lodQuality;
                LodSettings.apply(2048,32);
                coarseStage=0;coarseSince=System.nanoTime();
            }else finishValidation(mc);
        }
    }
    private static void captureCoarse(Minecraft mc){
        long now=System.nanoTime();double seconds=(now-coarseSince)/1e9;
        boolean ready=lodReady(mc)&&BenchmarkHooks.pendingRebuilds(mc)<=number("readyPendingLimit",8);
        if(ready){if(coarseStable==0)coarseStable=now;}else coarseStable=0;
        if(seconds<(coarseStage==0?30:8))return;
        boolean settled=coarseStable!=0&&now-coarseStable>=2_000_000_000L;
        if(!settled&&seconds<180)return;
        String name="coarse-"+new String[]{"west","south","north","east"}[coarseStage];
        flightImage(mc,name,seconds);report.put(name+"-ready",settled);
        if(!settled)report.put("stressPassed",false);
        ++coarseStage;coarseSince=now;coarseStable=0;
        if(coarseStage==4){
            coarseStage=-1;LodSettings.apply(savedRadius,savedQuality);finishValidation(mc);
        }
    }
    private static void startFlight() {
        flightValidation=true;flightSince=System.nanoTime();
        System.out.println("[BENCH] Validation flight: 720 blocks west at 24 blocks/second, captures every 2.5 seconds");
    }

    private static void captureFlight(Minecraft mc) {
        long now=System.nanoTime();double seconds=(now-flightSince)/1e9;
        if(!flightSettling && seconds >= (flightCapture+1)*2.5) {
            ++flightCapture;String name=String.format(java.util.Locale.ROOT,"flight-%02d",flightCapture);
            flightImage(mc,name,seconds);
        }
        if(seconds<30)return;
        flightSettling=true;
        boolean ready=BenchmarkHooks.pendingRebuilds(mc)<=number("readyPendingLimit",8)&&lodReady(mc);
        if(ready) {if(flightStable==0)flightStable=now;}else flightStable=0;
        boolean settled=flightStable!=0&&now-flightStable>2_000_000_000L;
        if(!settled&&seconds<30+number("flightArrivalSeconds",120))return;
        flightImage(mc,"flight-arrival",seconds);
        report.put("flightArrivalReady",settled);
        try {save();}catch(IOException e){throw new RuntimeException(e);}
        flightValidation=false;flightDone=true;finishValidation(mc);
    }
    private static void captureHandoff(Minecraft mc){
        double elapsed=(System.nanoTime()-handoffSince)/1e9;
        if(handoffCapture<HANDOFF_OFFSETS.length && elapsed*4>=HANDOFF_OFFSETS[handoffCapture]){
            flightImage(mc,"handoff-"+(int)HANDOFF_OFFSETS[handoffCapture]+"b",elapsed);++handoffCapture;
        }
        if(elapsed>=16){
            flightImage(mc,"handoff-settled",elapsed);handoffCapture=-1;
            if(flag("visualStress",false)){
                startStress();
            }else finishValidation(mc);
        }
    }
    private static void flightImage(Minecraft mc,String name,double seconds) {
        Map<String,Object> view=new LinkedHashMap<>();view.put("elapsedSeconds",seconds);
        view.put("memory",memorySnapshot());
        view.put("audioCommands",BenchmarkHooks.audioStatistics(mc));
        view.put("rendererCaches",BenchmarkHooks.rendererStatistics(mc));
        view.put("camera",Arrays.asList(mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ,mc.thePlayer.rotationYaw,mc.thePlayer.rotationPitch));
        view.put("terrainLod",LodManager.statistics());view.put("nativePending",BenchmarkHooks.pendingRebuilds(mc));
        view.put("readinessDiagnostics",LodManager.readinessDiagnostics());
        view.put("nativeRenderer",BenchmarkHooks.backend());
        if(flag("stressTiming",false))view.put("cadenceDiagnostic",stressCadence());
        view.put("screenshot",ScreenShotHelper.func_74292_a(output.toFile(),name+".png",mc.displayWidth,mc.displayHeight));
        writeSelection(mc,name);
        report.put(name,view);
        try {save();}catch(IOException e){throw new RuntimeException(e);}
        System.out.println("[BENCH] Validation "+name+" nativePending="+view.get("nativePending"));
        resetStressWindow();
    }

    private static void writeSelection(Minecraft mc,String name) {
        if(!flag("lodDiagnostics",false))return;
        Map<String,Object> data=LodManager.selectionDiagnostics();data.put("resolution",Arrays.asList(mc.displayWidth,mc.displayHeight));
        java.nio.IntBuffer state=org.lwjgl.BufferUtils.createIntBuffer(16);
        GL11.glGetInteger(GL11.GL_VIEWPORT,state);
        data.put("viewport",Arrays.asList(state.get(0),state.get(1),state.get(2),state.get(3)));
        state.clear();GL11.glGetInteger(GL11.GL_SCISSOR_BOX,state);
        data.put("scissorBox",Arrays.asList(state.get(0),state.get(1),state.get(2),state.get(3)));
        data.put("scissorEnabled",GL11.glIsEnabled(GL11.GL_SCISSOR_TEST));
        data.put("displayDimensions",Arrays.asList(Display.getWidth(),Display.getHeight()));
        try(Writer writer=Files.newBufferedWriter(output.resolve(name+"-lod.json"),StandardCharsets.UTF_8)) {
            new GsonBuilder().create().toJson(data,writer);
        }catch(IOException e){throw new RuntimeException(e);}
    }

    private static void recordStressFrame() {
        if(stressFrames==null){stressFrames=new long[1_000_000];stressPrevious=System.nanoTime();return;}
        long now=System.nanoTime();
        if(stressPrevious!=0&&stressCount<stressFrames.length)stressFrames[stressCount++]=now-stressPrevious;
        stressPrevious=now;
    }

    private static Map<String,Object> stressCadence() {
        Map<String,Object> data=new LinkedHashMap<>();data.put("workload","stress-cadence-diagnostic-v1");data.put("frames",stressCount);
        if(stressCount==0)return data;
        long[] sorted=Arrays.copyOf(stressFrames,stressCount);Arrays.sort(sorted);
        double sum=0,slow=0;int above10=0,n=Math.max(1,(int)Math.ceil(stressCount*.01));
        for(long frame:sorted){sum+=frame;if(frame>10_000_000L)++above10;}
        for(int i=stressCount-n;i<stressCount;++i)slow+=sorted[i];
        data.put("averageFps",stressCount*1e9/sum);data.put("onePercentLowFps",n*1e9/slow);
        data.put("p95FrameMs",percentile(sorted,.95));
        data.put("p99FrameMs",percentile(sorted,.99));data.put("worstFrameMs",sorted[stressCount-1]/1e6);
        data.put("framesAbove10ms",above10);data.put("overflow",stressCount==stressFrames.length);return data;
    }

    private static void resetStressWindow(){if(stressFrames!=null){stressCount=0;stressPrevious=System.nanoTime();}}
    private static void finishValidation(Minecraft mc) {
        if(VISUAL_ONLY&&flag("validationTurnResidency",false)&&!report.containsKey("turnResidencyComplete")){
            report.put("turnResidencyPolicy","First rendered frame at 180 and back, then 90 degrees on each of four consecutive frames; no readback on intermediate spin frames. Hold reference after 2 seconds, not guaranteed settled.");
            report.put("gamePid",ProcessHandle.current().pid());
            residencyStep=0;residencySince=System.nanoTime();return;
        }
        if(VISUAL_ONLY&&flag("validationFlight",false)&&!flightDone){startFlight();return;}
        mc.gameSettings.clouds=validationClouds;
        if(VISUAL_ONLY&&flag("visualStress",false)&&!stressDone){startStress();return;}
        if(VISUAL_ONLY&&flag("validationTurns",false)&&!turnsDone){
            report.put("turnCapturePolicy",(flag("validationTurnReversals",false)?"direct 180-degree turn and return":"small turns through 180 degrees and return")
                    +"; captures at 100ms, 500ms, 1s and 10s; visual continuity inspection, no readiness waiver");
            turnStage=0;turnSince=System.nanoTime();turnCapture=0;return;
        }
        if(VISUAL_ONLY && flag("validationAltitude",false)&&!altitudeDone){
            report.put("altitudePassed",true);report.put("altitudeViewsCompleted",0);
            List<String> requested=new ArrayList<>();for(int index:altitudeViews)requested.add(ALTITUDE_NAMES[index]);
            report.put("altitudeRequestedViews",requested);
            altitudeStage=0;altitudeSince=System.nanoTime();altitudeStable=0;altitudeEarly=false;altitudeProgressMark=0;return;
        }
        if(VISUAL_ONLY && !zoomDone && flag("validationZoomRefine",false)){
            zoomRefine=true;
            zoomStage=0;
            if(aimDiagnostic){
                if(exclusiveFocus || Display.isFullscreen() || mc.displayWidth!=1920 || mc.displayHeight!=1080
                        || !"LOD-RENDER-BENCH".equals(config.getProperty("world")))
                    throw new IllegalStateException("Expected windowed disposable 1080p fixture");
                report.put("horizonPolicy","Warm up facing away. Shared session, not independent cold trials. "
                        +"1280x720 center crops include a 960x540 scoring area. Actual time from lens request. "
                        +"Shared desktop. Focus and display visibility are metadata only. Cadence includes aim; "
                        +"image capture can perturb it. No automatic visual verdict.");
                String surface=config.getProperty("horizonSurface","off");
                aimRoute=new HorizonAimRoute(output,flag("horizonAimProfile",false),config.getProperty("horizonFilm","off"),surface);
                report.put("horizonSurface",surface);
                if(aimRoute.film())report.put("horizonFilm",config.getProperty("horizonFilm"));
                resetStressWindow();
            }else startRefineHold();
            return;
        }
        if(VISUAL_ONLY && !zoomDone && (flag("validationZoom",false)||flag("validationZoomContinuity",false))){
            zoomContinuity=flag("validationZoomContinuity",false);
            if(zoomContinuity)report.put("zoomContinuityCapturePolicy",flag("zoomWheelSteps",false)
                    ?"fixed heading, 150ms, 1s and 3s per wheel stop":"unzoomed overview, then 100ms, 2s and 10s of each transition");
            else {report.put("zoomPassed",true);report.put("zoomCyclesRequested",validationCycles);}
            zoomStage=0;zoomSince=System.nanoTime();zoomStable=0;
            makamys.neodymium.lod.LodZoom.benchmark((zoomContinuity?CONTINUITY_ZOOM:ZOOM_STEPS)[0]);return;
        }
        if(VISUAL_ONLY && flag("visualTemporal",false)&&!temporalDone){
            temporalSavedLod=makamys.neodymium.config.Config.lodEnabled;
            report.put("temporalPassed",true);
            temporalStage=temporalFrame=0;temporalSince=System.nanoTime();return;
        }
        if(VISUAL_ONLY&&flag("visualDiagnostics",false)&&!visualDiagnosticDone){
            visualSavedLod=makamys.neodymium.config.Config.lodEnabled;
            visualSavedCull=makamys.neodymium.config.Config.cullFaces;
            visualSavedFixed=makamys.neodymium.config.Config.fixedFunction;
            visualDiagnostic=0;visualDiagnosticSince=System.nanoTime();return;
        }
        if(VISUAL_ONLY && flag("validationSettings",false) && !settingsChecked) {
            settingsMenu=new GuiVideoSettings(null,mc.gameSettings);
            mc.displayGuiScreen(settingsMenu);settingsStage=1;settingsSince=System.nanoTime();return;
        }
        if (VISUAL_ONLY) {
            boolean ready=(!flag("visualStress",false)||stressDone&&Boolean.TRUE.equals(report.get("stressPassed")))
                    &&!Boolean.FALSE.equals(report.get("flightArrivalReady"))&&!Boolean.FALSE.equals(report.get("stressPassed"))
                    &&!Boolean.FALSE.equals(report.get("altitudePassed"))
                    &&!Boolean.FALSE.equals(report.get("temporalPassed"))&&!Boolean.FALSE.equals(report.get("zoomPassed"))
                    &&!Boolean.FALSE.equals(report.get("editHookValidationPassed"));
            for(String name:VALIDATION_NAMES) {
                Object view=report.get(name);
                if(view instanceof Map && Boolean.FALSE.equals(((Map<?,?>)view).get("ready")))ready=false;
            }
            report.put("gpuDiagnostic", RendererGpuProfiler.statistics());
            report.put("status", ready?"complete":"invalid_visual_not_ready");
            try { save(); } catch (IOException e) { throw new RuntimeException(e); }
        }
        if(flag("exitAfterSample",true))mc.shutdown();
    }

    private static void validateEditHooks(Minecraft mc){
        Map<String,Object> probe=new LinkedHashMap<>();report.put("editHookValidation",probe);
        probe.put("scope","Client mutator/invalidation probe in disposable fixture; restored in the same frame; not server propagation");
        probe.put("phase","Initial ready viewpoint, before camera/travel validation");
        probe.put("camera",Arrays.asList(mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ));
        if(!"LOD-RENDER-BENCH".equals(config.getProperty("world"))||mc.theWorld==null){
            probe.put("error","Requires disposable benchmark world");report.put("editHookValidationPassed",false);return;
        }
        int[] pos=LodManager.diagnosticOccluderBlock();
        if(pos==null){probe.put("error","No proven opaque native target");report.put("editHookValidationPassed",false);return;}
        int bx=pos[0],by=pos[1],bz=pos[2],id=mc.theWorld.getBlockId(bx,by,bz),meta=mc.theWorld.getBlockMetadata(bx,by,bz);
        Map<String,Object> before=LodManager.statistics();boolean removed=false,restored=false;
        boolean metadataChanged=false,metadataRestored=false;
        try{
            removed=mc.theWorld.setBlock(bx,by,bz,0,0,3);
            restored=mc.theWorld.setBlock(bx,by,bz,id,meta,3);
            metadataChanged=mc.theWorld.setBlockMetadataWithNotify(bx,by,bz,meta^1,3);
            metadataRestored=mc.theWorld.setBlockMetadataWithNotify(bx,by,bz,meta,3);
        }finally{
            if(mc.theWorld.getBlockId(bx,by,bz)!=id||mc.theWorld.getBlockMetadata(bx,by,bz)!=meta)mc.theWorld.setBlock(bx,by,bz,id,meta,3);
        }
        Map<String,Object> after=LodManager.statistics();
        long events=((Number)after.get("clientBlockEditEvents")).longValue()-((Number)before.get("clientBlockEditEvents")).longValue();
        long invalidations=((Number)after.get("horizonInvalidationEvents")).longValue()-((Number)before.get("horizonInvalidationEvents")).longValue();
        long policyInvalidations=((Number)after.get("horizonPolicyRevision")).longValue()-((Number)before.get("horizonPolicyRevision")).longValue();
        boolean silhouette=pos.length>3&&pos[3]!=0;
        boolean passed=removed&&restored&&metadataChanged&&metadataRestored&&mc.theWorld.getBlockId(bx,by,bz)==id&&mc.theWorld.getBlockMetadata(bx,by,bz)==meta&&events>=4&&invalidations>=1&&(!silhouette||policyInvalidations>=1);
        probe.put("block",Arrays.asList(bx,by,bz,id,meta));probe.put("editHookEvents",events);probe.put("horizonInvalidations",invalidations);probe.put("restored",restored);
        probe.put("coarseningOccluderTarget",silhouette);probe.put("horizonPolicyInvalidations",policyInvalidations);
        report.put("editHookValidationPassed",passed);
        System.out.println("[BENCH] Edit hook probe passed="+passed+" events="+events+" invalidations="+invalidations);
    }

    private static void captureZoom(Minecraft mc) {
        if(zoomRefine){captureRefine(mc);return;}
        if(zoomContinuity){captureZoomContinuity(mc);return;}
        long now=System.nanoTime();double elapsed=(now-zoomSince)/1e9;
        boolean ready=lodReady(mc)&&BenchmarkHooks.pendingRebuilds(mc)<=number("readyPendingLimit",8);
        if(ready){if(zoomStable==0)zoomStable=now;}else zoomStable=0;
        boolean settled=zoomStable!=0&&now-zoomStable>=2_000_000_000L;
        if(elapsed<5||!settled&&elapsed<180)return;
        String name=cycleCapture("zoom",zoomCyclesCompleted,zoomStage+"-"+(int)ZOOM_STEPS[zoomStage]+"x");
        flightImage(mc,name,elapsed);report.put(name+"-ready",settled);
        if(!settled)report.put("zoomPassed",false);
        ++zoomStage;zoomSince=System.nanoTime();zoomStable=0;
        if(zoomStage==ZOOM_STEPS.length){
            report.put("zoomCyclesCompleted",++zoomCyclesCompleted);
            if(zoomCyclesCompleted==validationCycles){
                zoomStage=-1;zoomDone=true;makamys.neodymium.lod.LodZoom.benchmark(number("zoom",1));finishValidation(mc);return;
            }
            zoomStage=0;
        }
        makamys.neodymium.lod.LodZoom.benchmark(ZOOM_STEPS[zoomStage]);
    }

    private static void startRefineHold(){
        zoomSince=System.nanoTime();
        zoomCapture=0;
        resetStressWindow();
        LodManager.beginZoomTimeline(zoomSince);
        makamys.neodymium.lod.LodZoom.benchmark(number("zoomRefineTarget",16));
    }

    private static void captureRefine(Minecraft mc){
        if(aimRoute!=null){
            if(aimRoute.film()&&(mc.currentScreen!=null||!mc.gameSettings.hideGUI||mc.gameSettings.debugScreenState!=0
                    ||mc.theWorld==null||mc.thePlayer==null||mc.skipRenderWorld||aimRoute.timedOut())){
                report.put("status","invalid_film_frame");
                report.put("filmInterruption",mc.currentScreen!=null||!mc.gameSettings.hideGUI||mc.gameSettings.debugScreenState!=0
                        ?"menu_or_overlay":mc.theWorld==null||mc.thePlayer==null||mc.skipRenderWorld
                        ?"world_not_rendered":"capture_timed_out");
                report.put("foregroundActive",Display.isActive());report.put("displayVisible",Display.isVisible());
                try{save();}catch(IOException e){throw new RuntimeException(e);}
                mc.shutdown();return;
            }
            if(!aimRoute.capture())return;
            String name=aimRoute.name();
            try{
                Map<String,Object> data=aimRoute.finish();
                data.put("cadence",stressCadence());
                report.put(name,data);
                System.out.println("[BENCH] Horizon "+name+" aimMs="+data.get("aimMs")+" firstFullLensMs="+data.get("firstFullLensMs"));
                save();
            }catch(IOException e){throw new RuntimeException(e);}
            resetStressWindow();
            if(aimRoute.done()){
                aimRoute=null;zoomStage=-1;zoomDone=true;LodZoom.benchmarkAim(1);
                finishValidation(mc);
            }
            return;
        }
        double elapsed=(System.nanoTime()-zoomSince)/1e9;
        LodManager.sampleZoomTimeline();
        if(zoomStage==1){
            if(elapsed>=2){zoomStage=2;startRefineHold();}
            return;
        }
        int end=(int)number("zoomRefineSeconds",240);
        int checkpoint=zoomCapture<REFINE_TIMES.length?Math.min(end,REFINE_TIMES[zoomCapture]):end;
        if(elapsed<checkpoint)return;
        String prefix=zoomStage==0?"refine":"repeat";
        if(checkpoint==end)report.put(prefix,LodManager.endZoomTimeline());
        flightImage(mc,prefix+"-"+checkpoint+"s",elapsed);
        ++zoomCapture;
        if(checkpoint<end)return;
        makamys.neodymium.lod.LodZoom.benchmark(1);
        if(zoomStage==0&&flag("zoomRefineRepeat",false)){
            zoomStage=1;zoomSince=System.nanoTime();return;
        }
        zoomStage=-1;zoomDone=true;
        finishValidation(mc);
    }

    private static void captureZoomContinuity(Minecraft mc){
        boolean wheel=flag("zoomWheelSteps",false);
        double[] times=wheel?WHEEL_TIMES:CONTINUITY_TIMES, stops=wheel?WHEEL_ZOOM:CONTINUITY_ZOOM;
        String pose=(wheel?WHEEL_POSES:CONTINUITY_POSES)[zoomStage];
        double elapsed=(System.nanoTime()-zoomSince)/1e9;
        if(elapsed<times[zoomCapture])return;
        String name="continuity-"+pose+"-"+(wheel?WHEEL_TIMES_NAMES:CONTINUITY_TIMES_NAMES)[zoomCapture];
        flightImage(mc,name,elapsed);
        if(++zoomCapture<times.length)return;

        report.put("continuity-"+pose+"-ready",lodReady(mc));
        zoomCapture=0;
        if(++zoomStage==stops.length){
            zoomStage=-1;zoomDone=true;
            report.put("zoomContinuityCaptureCompleted",true);
            finishValidation(mc);
        }else {
            zoomSince=System.nanoTime();
            makamys.neodymium.lod.LodZoom.benchmark(stops[zoomStage]);
        }
    }
    private static void captureResidency(Minecraft mc){
        if(residencyApplied!=residencyStep)return;
        long end=System.nanoTime();
        double elapsed=(end-residencySince)/1e9;
        boolean hold=residencyStep==0||residencyStep==2||residencyStep==4||residencyStep==9;
        if(hold&&elapsed<2.0)return;
        String name="residency-"+RESIDENCY_NAMES[residencyStep];
        // End the frame measurement before screenshot/footprint readback or diagnostics.
        report.put(name+"-loopMs",(end-residencyFrameStart)/1e6);
        report.put(name+"-yaw",mc.thePlayer.rotationYaw);
        if(residencyStep<5||residencyStep>=8){
            flightImage(mc,name,elapsed);
            report.put(name+"-ready",lodReady(mc));
        }
        residencyApplied=-1;residencySince=System.nanoTime();
        if(++residencyStep==RESIDENCY_YAWS.length){
            residencyStep=-1;report.put("turnResidencyComplete",true);
            if(flag("terrainMemorySurvey",false))report.put("postTurnDetachedCensus",LodManager.benchmarkDetachedCensus());
            finishValidation(mc);
        }
    }
    private static void captureTurns(Minecraft mc){
        double elapsed=(System.nanoTime()-turnSince)/1e9;
        if(turnCapture>=TURN_CAPTURE_SECONDS.length||elapsed<TURN_CAPTURE_SECONDS[turnCapture])return;
        flightImage(mc,"turn-"+turnStage+"-"+TURN_CAPTURE_NAMES[turnCapture],elapsed);
        if(++turnCapture<TURN_CAPTURE_SECONDS.length)return;
        report.put("turn-"+turnStage+"-ready",lodReady(mc));
        ++turnStage;turnSince=System.nanoTime();turnCapture=0;
        if(turnStage==validationTurnOffsets().length){turnStage=-1;turnsDone=true;report.put("turnCaptureCompleted",true);finishValidation(mc);}
    }
    private static float[] validationTurnOffsets(){return flag("validationTurnReversals",false)?TURN_REVERSAL_OFFSETS:TURN_OFFSETS;}
    private static void captureAltitude(Minecraft mc){
        if(mc.theWorld==null||mc.thePlayer==null||mc.currentScreen!=null)return;
        long now=System.nanoTime();double elapsed=(now-altitudeSince)/1e9;
        String name="altitude-"+altitudeStage+"-"+ALTITUDE_NAMES[altitudeViews[altitudeStage]];
        if(!altitudeEarly&&elapsed>=.2){flightImage(mc,name+"-early",elapsed);altitudeEarly=true;}
        if(altitudeProgressMark<ALTITUDE_PROGRESS_SECONDS.length&&elapsed>=ALTITUDE_PROGRESS_SECONDS[altitudeProgressMark]){
            flightImage(mc,name+"-"+ALTITUDE_PROGRESS_SECONDS[altitudeProgressMark]+"s",elapsed);++altitudeProgressMark;
        }
        boolean ready=BenchmarkHooks.pendingRebuilds(mc)<=number("readyPendingLimit",8)&&lodReady(mc);
        if(ready){if(altitudeStable==0)altitudeStable=now;}else altitudeStable=0;
        boolean settled=altitudeStable!=0&&now-altitudeStable>=2_000_000_000L;
        if(elapsed<3||!settled&&elapsed<300)return;
        flightImage(mc,name+"-ready",elapsed);report.put(name+"-settled",settled);
        if(!settled)report.put("altitudePassed",false);
        ++altitudeStage;report.put("altitudeViewsCompleted",altitudeStage);
        altitudeSince=System.nanoTime();altitudeStable=0;altitudeEarly=false;altitudeProgressMark=0;
        if(altitudeStage==altitudeViews.length){
            if(altitudeViews[altitudeStage-1]==ALTITUDE_Y.length-1)report.put("altitudeRestoredReady",settled);
            altitudeStage=-1;altitudeDone=true;report.put("altitudeFinalReady",settled);finishValidation(mc);
        }
    }
    private static void captureTemporal(Minecraft mc){
        long now=System.nanoTime();double elapsed=(now-temporalSince)/1e9;
        boolean ready=BenchmarkHooks.pendingRebuilds(mc)<=number("readyPendingLimit",8)
                && (!makamys.neodymium.config.Config.lodEnabled||lodReady(mc));
        if(temporalFrame==0 && (elapsed<3||!ready&&elapsed<120))return;
        if(temporalStage==2){
            flightImage(mc,"temporal-restored",elapsed);report.put("temporal-restored-ready",ready);
            if(!ready)report.put("temporalPassed",false);
            temporalStage=-1;temporalDone=true;finishValidation(mc);return;
        }
        String name="temporal-"+TEMPORAL_NAMES[temporalStage]+"-"+temporalFrame;
        flightImage(mc,name,elapsed);
        if(makamys.neodymium.config.Config.lodEnabled){
            Object count=LodManager.statistics().get("nativeHandoffs");
            int handoffs=count instanceof Number?((Number)count).intValue():0;
            if(temporalFrame==0)temporalHandoffs=handoffs;
            else if(handoffs<temporalHandoffs)report.put("temporalPassed",false);
        }
        if(temporalFrame++==0){
            report.put(name+"-ready",ready);
            if(!ready)report.put("temporalPassed",false);
            // A redraw request without any world/block changes must not replace
            // already drawable native terrain with a different surface proxy.
            int bx=(int)Math.floor(x),bz=(int)Math.floor(z);
            mc.renderGlobal.markBlocksForUpdate(bx-96,0,bz-96,bx+96,255,bz+96);
        }
        if(temporalFrame<6)return;
        ++temporalStage;temporalFrame=0;temporalSince=now;
        if(temporalStage==1)makamys.neodymium.config.Config.lodEnabled=false;
        else makamys.neodymium.config.Config.lodEnabled=temporalSavedLod;
    }
    private static void captureVisualDiagnostic(Minecraft mc){
        if(System.nanoTime()-visualDiagnosticSince<3_000_000_000L)return;
        flightImage(mc,"visual-diagnostic-"+new String[]{"normal","no-native-buckets","no-lod","native-fixed"}[visualDiagnostic],3);
        ++visualDiagnostic;visualDiagnosticSince=System.nanoTime();
        if(visualDiagnostic==1)makamys.neodymium.config.Config.cullFaces=false;
        else if(visualDiagnostic==2){makamys.neodymium.config.Config.cullFaces=visualSavedCull;makamys.neodymium.config.Config.lodEnabled=false;}
        else if(visualDiagnostic==3)makamys.neodymium.config.Config.fixedFunction=true;
        else {
            makamys.neodymium.config.Config.lodEnabled=visualSavedLod;
            makamys.neodymium.config.Config.cullFaces=visualSavedCull;
            makamys.neodymium.config.Config.fixedFunction=visualSavedFixed;
            visualDiagnostic=-1;visualDiagnosticDone=true;finishValidation(mc);
        }
    }

    private static void click(GuiScreen screen,int id) {
        ((GuiScreenBenchmarkAccess)screen).claritas$click(settingsButton(screen,id));
    }

    private static GuiButton settingsButton(GuiScreen screen,int id) {
        for(Object value:screen.buttonList){GuiButton button=(GuiButton)value;if(button.id==id)return button;}
        throw new IllegalStateException("Missing settings button "+id);
    }

    private static void captureSettings(Minecraft mc) {
        if(System.nanoTime()-settingsSince<1_000_000_000L)return;
        if(settingsStage==1) {
            ScreenShotHelper.func_74292_a(output.toFile(),"video-settings.png",mc.displayWidth,mc.displayHeight);
            click(settingsMenu,201);
            settingsStage=2;settingsSince=System.nanoTime();return;
        }
        GuiLodSettings menu=(GuiLodSettings)mc.currentScreen;
        if(settingsStage==2){
            ScreenShotHelper.func_74292_a(output.toFile(),"lod-settings.png",mc.displayWidth,mc.displayHeight);
            settingsOriginalRadius=LodSettings.radius();settingsOriginalQuality=Config.lodQuality;
            settingsValidation=new LinkedHashMap<>();
            List<String> loadingCycle=new ArrayList<>();
            for(int i=0;i<5;++i){loadingCycle.add(settingsButton(menu,2).displayString);click(menu,2);}
            if(!loadingCycle.containsAll(List.of("Loading: Zoom burst","Loading: Zoom priority")))
                throw new IllegalStateException("Missing zoom loading modes");
            settingsValidation.put("loadingCycle",loadingCycle);
            int testSpeed=Config.lodLoadingSpeed==4?3:4;
            for(int i=0;i<testSpeed;++i)click(menu,2);
            for(int i=0;i<5-Config.lodLoadingSpeed;++i)click(menu,2);
            List<String> detailCycle=new ArrayList<>(),distanceCycle=new ArrayList<>();
            if(settingsButton(menu,1).displayString.contains("Custom"))click(menu,1);
            for(int i=0;i<5;++i){detailCycle.add(settingsButton(menu,1).displayString);click(menu,1);}
            for(int i=0;i<LodSettings.distances().length;++i){distanceCycle.add(settingsButton(menu,0).displayString);click(menu,0);}
            settingsValidation.put("detailCycle",detailCycle);settingsValidation.put("distanceCycle",distanceCycle);
            if(detailCycle.stream().noneMatch(v->v.endsWith("(512)")))throw new IllegalStateException("Missing Extreme detail");
            String fullWorldLabel="LOD distance: Full World (experimental)";
            for(int radius:LodSettings.distances()){
                String label=radius==LodSettings.FULL_WORLD?fullWorldLabel
                        :"LOD distance: "+radius+" blocks"+(radius>=4096?" (experimental)":"");
                if(!distanceCycle.contains(label))throw new IllegalStateException("Missing distance label: "+label);
            }
            for(int i=0;i<LodSettings.distances().length&&!settingsButton(menu,0).displayString.equals(fullWorldLabel);++i)click(menu,0);
            for(int i=0;i<5&&!settingsButton(menu,1).displayString.endsWith("(512)");++i)click(menu,1);
            click(menu,8);
            List<String> satelliteCycle=new ArrayList<>();
            for(int i=0;i<6;++i){satelliteCycle.add(settingsButton(menu,9).displayString);click(menu,9);}
            settingsValidation.put("satelliteCycle", satelliteCycle);
            for(String name:new String[]{"Auto","Low","Medium","High","Ultra","Extreme"})
                if(!satelliteCycle.contains("Satellite detail: "+name))throw new IllegalStateException("Missing satellite preset "+name);
            for(int i=0;i<6&&!settingsButton(menu,9).displayString.endsWith("Extreme");++i)click(menu,9);
            settingsStage=3;settingsSince=System.nanoTime();return;
        }
        ScreenShotHelper.func_74292_a(output.toFile(),"lod-settings-extreme.png",mc.displayWidth,mc.displayHeight);
        int distance=settingsOriginalRadius,quality=settingsOriginalQuality;
        boolean originalFog=Config.lodLoadingFog;
        int originalSatelliteDetail=Config.lodSatelliteDetail;
        int originalLoading=Config.lodLoadingSpeed;
        click(menu,200);
        Map<String,Object> check=settingsValidation;
        check.put("before",Arrays.asList(distance,quality));
        check.put("after",Arrays.asList(LodSettings.radius(),Config.lodQuality));
        boolean persisted=false;
        try {
            Properties options=new Properties();
            try (InputStream in=Files.newInputStream(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("claritas-lod.properties"))) { options.load(in); }
            persisted=Integer.toString(Config.lodDistance).equals(options.getProperty("distance"))
                    &&Integer.toString(Config.lodQuality).equals(options.getProperty("quality"))
                    &&Boolean.toString(Config.lodLoadingFog).equals(options.getProperty("loadingFog"))
                    &&Integer.toString(Config.lodLoadingSpeed).equals(options.getProperty("loadingSpeed"))
                    &&Integer.toString(Config.lodSatelliteDetail).equals(options.getProperty("satelliteDetail"));
        }catch(IOException e){check.put("readError",e.toString());}
        boolean applied=LodSettings.fullWorld() && Config.lodQuality==512
                &&Config.lodLoadingSpeed==(originalLoading==4?3:4)
                &&Config.lodLoadingFog!=originalFog
                &&Config.lodSatelliteDetail==512;
        check.put("loadingFogBefore",originalFog);check.put("loadingFogAfter",Config.lodLoadingFog);
        check.put("satelliteDetailBefore",originalSatelliteDetail);check.put("satelliteDetailAfter",Config.lodSatelliteDetail);
        check.put("applied",applied);check.put("persisted",persisted);report.put("lodSettingsControl",check);
        Config.lodLoadingFog=originalFog;
        Config.lodLoadingSpeed=originalLoading;
        Config.lodSatelliteDetail=originalSatelliteDetail;
        LodSettings.apply(distance,quality);
        mc.displayGuiScreen(null);settingsStage=0;settingsChecked=true;
        System.out.println("[BENCH] LOD settings applied="+applied+" persisted="+persisted);
        if(!applied||!persisted)throw new IllegalStateException("LOD settings validation failed");
        finishValidation(mc);
    }
    private static void sampleHeap(){
        Runtime runtime=Runtime.getRuntime();heapPeak=Math.max(heapPeak,runtime.totalMemory()-runtime.freeMemory());
    }
    private static Map<String,Object> memorySnapshot(){
        Runtime runtime=Runtime.getRuntime();long committed=runtime.totalMemory(),used=committed-runtime.freeMemory();
        heapPeak=Math.max(heapPeak,used);Map<String,Object> memory=new LinkedHashMap<>();
        memory.put("heapUsedBytes",used);memory.put("heapCommittedBytes",committed);memory.put("heapMaxBytes",runtime.maxMemory());
        memory.put("heapUsedPeakSampledBytes",heapPeak);
        memory.put("definition","Java heap sampled at most every 50 ms after world join and at captures; sub-interval peaks may be missed. Excludes native/off-heap/driver storage; compare the OS working-set trace separately.");
        return memory;
    }
    private static void save() throws IOException {
        if(exclusiveFocus){
            report.put("exclusiveFullscreen",Display.isFullscreen());
            report.put("foregroundActive",Display.isActive());
            report.put("inGameInputFocus",Minecraft.getMinecraft().inGameHasFocus);
            report.put("fullscreenFocusFrameChecks",focusChecks);
            report.put("fullscreenFocusFailures",focusFailures);
        }
        report.put("memory",memorySnapshot());report.put("heapUsedPeakSampledBytes",heapPeak);
        report.put("audioCommands",BenchmarkHooks.audioStatistics(Minecraft.getMinecraft()));
        try (Writer writer = Files.newBufferedWriter(output.resolve("summary.json"), StandardCharsets.UTF_8)) {
            new GsonBuilder().setPrettyPrinting().create().toJson(report, writer);
        }
    }
    private RendererBenchmark() {}
}
