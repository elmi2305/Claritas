package makamys.neodymium.config;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;

import java.io.File;
import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.file.FileSystems;
import java.util.*;
import java.nio.file.WatchEvent;

import api.BTWAddon;
import api.config.AddonConfig;
import java.nio.file.WatchKey;
import makamys.neodymium.Constants;
import makamys.neodymium.command.NeodymiumCommand;
import makamys.neodymium.item.TeleportWand;
import java.nio.file.WatchService;
import org.lwjgl.input.Keyboard;

public class Config extends BTWAddon {
    public static Config instance;

    @ConfigBoolean(cat="_general", def=true, com="Set this to false to fully disable the mod.")
    public static boolean enabled;
    @ConfigBoolean(cat="_general", def=false, com="Apply changes made in the config file immediately without having to manually reload the renderer. Off by default because it could potentially cause poor performance on certain platforms.")
    public static boolean hotswap;
    @ConfigBoolean(cat="_general", def=true, com="Set this to false to disable update checking.")
    public static boolean updateChecker;

    @ConfigBoolean(cat="render", def=true, com="Don't submit faces for rendering if they are facing away from the camera. Reduces GPU workload at the cost of increasing driver overhead. This will improve the framerate most of the time, but may reduce it if you are not fillrate-limited (such as when playing on a small resolution).")
    public static boolean cullFaces;
    @NeedsReload
    @ConfigBoolean(cat="render", def=false, com="Store texture coordinates as shorts instead of floats. Slightly reduces memory usage and might improve performance by small amount. Might affect visuals slightly, but it's only noticable if the texture atlas is huge.\nDoes nothing if OptiFine with shaders or RPLE is present.")
    public static boolean shortUV;
    @ConfigInt(cat="render", def=1, min=1, max=Integer.MAX_VALUE, com="Interval (in frames) between the sorting of transparent meshes. Increasing this will reduce CPU usage, but also increase the likelyhood of graphical artifacts appearing when transparent chunks are loaded.")
    public static int sortFrequency;
    @ConfigBoolean(cat="render", def=true, com="Don't render meshes that are shrouded in fog. OptiFine also does this when fog is turned on, this setting makes Neodymium follow suit.")
    public static boolean fogOcclusion;
    @ConfigBoolean(cat="render", def=false, com="Do fog occlusion even if fog is disabled.")
    public static boolean fogOcclusionWithoutFog;
    @ConfigBoolean(cat="render", def=false, com="Build chunk meshes in parallel on multiple threads. Significantly improves chunk rebuild performance but may cause issues on some systems. Experimental feature.")
    public static boolean parallelMeshBuilding;
    
    @ConfigEnum(cat="render", def="auto", clazz=AutomatableBoolean.class, com="Render fog? Slightly reduces framerate. `auto` means the OpenGL setting will be respected (as set by mods like OptiFine). Valid values: true, false, auto")
    public static AutomatableBoolean renderFog;
    @ConfigInt(cat="render", def=Integer.MAX_VALUE, min=0, max=Integer.MAX_VALUE, com="Chunks further away than this distance (in chunks) will not have unaligned polygons such as tall grass rendered.")
    public static int maxUnalignedPolygonDistance;
    @ConfigInt(cat="render", def=256,min=16,max=1024,com = "The size of the allocation chunks for opaque geometry (in Megabytes). Requires game restart to apply.")
    public static int bufferSizePass0;
    @ConfigInt(cat="render", def=64,min=16,max=1024,com = "The size of the allocation chunks for transparent geometry (in Megabytes). Requires game restart to apply.")
    public static int bufferSizePass1;

    @ConfigBoolean(cat="misc", def=true, com="Replace splash that says 'OpenGL 1.2!' with 'OpenGL 3.3!'. Just for fun.")
    public static boolean replaceOpenGLSplash;
    @ConfigBoolean(cat="misc", def=false, com="Don't warn about incompatibilities in chat, and activate renderer even in spite of critical ones.")
    public static boolean ignoreIncompatibilities;
    @ConfigBoolean(cat="misc", def=false, com="Don't print non-critical rendering errors.")
    public static boolean silenceErrors;
    
    @ConfigInt(cat="debug", def=-1, min=-1, max=Integer.MAX_VALUE)
    public static int maxMeshesPerFrame;
    @ConfigInt(cat="debug", def=Keyboard.KEY_F4, min=-1, max=Integer.MAX_VALUE, com="The LWJGL keycode of the key that has to be held down while pressing the debug keybinds. Setting this to 0 will make the keybinds usable without holding anything else down. Setting this to -1 will disable debug keybinds entirely.")
    public static int debugPrefix;
    @ConfigBoolean(cat="debug", def=true, com="Set this to false to stop showing the debug info in the F3 overlay.")
    public static boolean showDebugInfo;
    @ConfigBoolean(cat="debug", def=false)
    public static boolean wireframe;
    @ConfigBoolean(cat="debug", def=false, com="Enable building of vanilla chunk meshes. Makes it possible to switch to the vanilla renderer on the fly, at the cost of reducing chunk update performance. Also fixes compatibility with Factorization (see issue #49).\nCompatibility note: Not compatible with FalseTweaks, so enabling this will have no effect if FalseTweaks is present.")
    public static boolean enableVanillaChunkMeshes;
    
    // --- Level of detail (LOD) rendering of distant terrain ---
    public static boolean lodEnabled = true;
    public static int lodDistance = 32;
    public static final boolean optimize = launchFlag("btw.neodymium.optimize", true);
    public static final boolean indexedQuads = launchFlag("btw.neodymium.indexedQuads", true);
    public static final boolean lodOptimize = launchFlag("btw.terrainLod.optimize", true);
    public static final boolean lodIndexed = launchFlag("btw.terrainLod.indexed", true);
    public static final boolean lodSurfaceGenerator = launchFlag("btw.terrainLod.surfaceGenerator", true);
    public static final int lodValidateSurfaceSamples = Math.max(0, Math.min(256, Integer.getInteger("btw.terrainLod.validateSurfaceSamples", 4)));
    public static boolean indirect = launchFlag("btw.neodymium.indirect", true);
    public static boolean fixedFunction = "fixed".equals(System.getProperty("btw.neodymium.pipeline", "shader"));
    public static int lodQuality = 128;
    public static int lodSatelliteDetail;
    public static boolean lodGenerate = true;
    public static int lodGenBudgetMs = 20;
    public static boolean lodDiskCache = true;
    public static int lodThreads,lodGpuMemoryMb;
    public static int lodLoadingSpeed=1;

    /** RC1 persisted Horizon as 5. It now shares the existing Zoom priority mode. */
    public static int normalizeLoadingSpeed(int raw){return Math.max(0,Math.min(4,raw));}
    public static volatile int lodGpuWork=1;
    public static boolean lodLoadingFog=true;
    public static boolean worldCurvature;
    public static int worldCurvatureStrength = 100;

    private static boolean launchFlag(String key, boolean fallback) {
        return Boolean.parseBoolean(System.getProperty(key, Boolean.toString(fallback)));
    }

    private static Map<String, Map<String, String>> config;
    private static File configFile = null;//new File(FabricLauncherBase.getLauncher()., "config/" + MODID + ".cfg");
    private static WatchService watcher;

    public Config() {
        //super("Neodymium BTW", Constants.VERSION, "ND");
    }

    /*public static void reloadConfig(ReloadInfo info) {
        try {
            if(configFile.exists() && Files.size(configFile.toPath()) == 0) {
                // Sometimes the watcher fires twice, and the first time the file is empty.
                // I don't know why. This is the workaround.
                return;
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        
        config = new Configuration(configFile, VERSION);
        
        config.load();
        
        boolean needReload = loadFields(config);
        if(info != null) {
            info.needReload = needReload;
        }
        Map map = new HashMap<>();
        map.put("", "Note: Some debug features are only available in creative mode or dev environments.");
        config.put("debug", map);
        
        if(config.hasChanged() || (!config.getLoadedConfigVersion().equals(config.getDefinedConfigVersion()))) {
            config.save();
        }
        
        if(hotswap && watcher == null) {
            try {
                registerWatchService();
            } catch(IOException e) {
                LOGGER.log(System.Logger.Level.WARNING,  "Failed to register watch service: " + e + " (" + e.getMessage() + "). Changes to the config file will not be reflected");
            }
        }
    }*/
    
    private static java.nio.file.Path lodSettingsPath() {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("claritas-lod.properties");
    }

    private static int clampCurvatureStrength(int percent) {
        return Math.max(25, Math.min(400, percent));
    }

    private static void loadLodSettings() {
        java.nio.file.Path path = lodSettingsPath();
        if (!java.nio.file.Files.isRegularFile(path)) return;
        java.util.Properties settings = new java.util.Properties();
        try (var input = java.nio.file.Files.newInputStream(path)) {
            settings.load(input);
            int distance = Integer.parseInt(settings.getProperty("distance", Integer.toString(lodDistance)));
            int quality = Integer.parseInt(settings.getProperty("quality", Integer.toString(lodQuality)));
            lodDistance = makamys.neodymium.lod.LodSettings.clampDistanceChunks(distance,false);
            lodQuality = Math.max(16, Math.min(512, quality == 96 ? 128 : quality == 192 ? 256 : quality));
            lodSatelliteDetail = makamys.neodymium.lod.LodSettings.clampSatelliteDetail(Integer.parseInt(
                    settings.getProperty("satelliteDetail", Integer.toString(lodSatelliteDetail))));
            lodThreads=Math.max(0,Math.min(8,Integer.parseInt(settings.getProperty("threads",Integer.toString(lodThreads)))));
            lodLoadingSpeed=normalizeLoadingSpeed(Integer.parseInt(settings.getProperty("loadingSpeed",Integer.toString(lodLoadingSpeed))));
            lodGpuWork=Math.max(0,Math.min(2,Integer.parseInt(settings.getProperty("gpuWork",Integer.toString(lodGpuWork)))));
            lodLoadingFog=Boolean.parseBoolean(settings.getProperty("loadingFog",Boolean.toString(lodLoadingFog)));
            worldCurvature=Boolean.parseBoolean(settings.getProperty("curvature",Boolean.toString(worldCurvature)));
            worldCurvatureStrength = clampCurvatureStrength(Integer.parseInt(settings.getProperty("curvatureStrength", "100")));
            lodGpuMemoryMb=Math.max(0,Math.min(16384,Integer.parseInt(settings.getProperty("gpuMemoryMb",Integer.toString(lodGpuMemoryMb)))));
            lodGenerate=Boolean.parseBoolean(settings.getProperty("generate",Boolean.toString(lodGenerate)));
            lodDiskCache=Boolean.parseBoolean(settings.getProperty("diskCache",Boolean.toString(lodDiskCache)));
        } catch (java.io.IOException | IllegalArgumentException e) {
            System.getLogger("Claritas").log(System.Logger.Level.WARNING, "Could not read Claritas LOD settings", e);
        }
    }

    public static void setLodSettings(int distance, int quality) {
        lodDistance = makamys.neodymium.lod.LodSettings.clampDistanceChunks(distance,false);
        lodQuality = Math.max(16, Math.min(512, quality));
        java.util.Properties settings = new java.util.Properties();
        settings.setProperty("distance", Integer.toString(lodDistance));
        settings.setProperty("quality", Integer.toString(lodQuality));
        settings.setProperty("satelliteDetail", Integer.toString(lodSatelliteDetail));
        settings.setProperty("threads",Integer.toString(lodThreads));settings.setProperty("loadingSpeed",Integer.toString(lodLoadingSpeed));
        settings.setProperty("gpuWork",Integer.toString(lodGpuWork));
        settings.setProperty("loadingFog",Boolean.toString(lodLoadingFog));
        settings.setProperty("curvature",Boolean.toString(worldCurvature));
        settings.setProperty("curvatureStrength", Integer.toString(worldCurvatureStrength));
        settings.setProperty("gpuMemoryMb",Integer.toString(lodGpuMemoryMb));settings.setProperty("generate",Boolean.toString(lodGenerate));
        settings.setProperty("diskCache",Boolean.toString(lodDiskCache));
        java.nio.file.Path path = lodSettingsPath();
        try {
            java.nio.file.Files.createDirectories(path.getParent());
            java.nio.file.Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
            try (var output = java.nio.file.Files.newOutputStream(temporary)) {
                settings.store(output, "Claritas LOD settings");
            }
            java.nio.file.Files.move(temporary, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.io.IOException e) {
            System.getLogger("Claritas").log(System.Logger.Level.WARNING, "Could not save Claritas LOD settings", e);
        }
    }

    public static void reloadConfig() {
        //reloadConfig(null);
    }

    @Override
    public void registerConfigProperties(AddonConfig config) {
        config.registerBoolean("enabled", true, "Set this to false to fully disable the mod.");
        config.registerBoolean("hotswap", false, "DOESNT WORK: Apply changes made in the config file immediately without having to manually reload the renderer. Off by default because it could potentially cause poor performance on certain platforms.");
        config.registerBoolean("simplifyChunkMeshes", false, "Simplify chunk meshes so they are made of less vertices. Reduces vertex count at the cost of increasing shader complexity. It seems to reduce performance overall.");
        config.registerBoolean("cullFaces", true, "Don't submit faces for rendering if they are facing away from the camera. Reduces GPU workload at the cost of increasing driver overhead. This will improve the framerate most of the time, but may reduce it if you are not fillrate-limited (such as when playing on a small resolution).");
        config.registerBoolean("shortUV", false, "Store texture coordinates as shorts instead of floats. Slightly reduces memory usage and might improve performance by small amount. Might affect visuals slightly, but it's only noticable if the texture atlas is huge.");
        config.registerInt("sortFrequency", 1, "Interval (in frames) between the sorting of transparent meshes. Increasing this will reduce CPU usage, but also increase the likelyhood of graphical artifacts appearing when transparent chunks are loaded.");
        config.registerBoolean("fogOcclusion", true, "Don't render meshes that are shrouded in fog. OptiFine also does this when fog is turned on, this setting makes Neodymium follow suit.");
        config.registerBoolean("fogOcclusionWithoutFog", false, "Do fog occlusion even if fog is disabled.");
        //registerProperty("VRAMSize", "512", "VRAM buffer size (MB). 512 seems to be a good value on Normal render distance. Increase this if you encounter warnings about the VRAM getting full. Does not affect RAM usage.");
        config.registerString("renderFog", "auto", "Render fog? Slightly reduces framerate. `auto` means the OpenGL setting will be respected (as set by mods like OptiFine). Valid values: true, false, auto");
        config.registerInt("maxUnalignedPolygonDistance", 2147483647, "Chunks further away than this distance (in chunks) will not have unaligned polygons such as tall grass rendered.");
        config.registerInt("bufferSizePass0", 256, "The size of the allocation chunks for opaque geometry (in Megabytes). Requires game restart to apply.");
        config.registerInt("bufferSizePass1", 64, "The size of the allocation chunks for transparent geometry (in Megabytes). Requires game restart to apply.");
        config.registerBoolean("replaceOpenGLSplash", true, "DOESNT WORK: Replace splash that says 'OpenGL 1.2!' with 'OpenGL 3.3!'. Just for fun.");
        config.registerBoolean("ignoreIncompatibilities", false, "Don't warn about incompatibilities in chat, and activate renderer even in spite of critical ones.");
        config.registerBoolean("silenceErrors", false, "Don't print non-critical rendering errors.");
        config.registerInt("maxMeshesPerFrame", -1, "");
        config.registerInt("debugPrefix", 61, "The LWJGL keycode of the key that has to be held down while pressing the debug keybinds. Setting this to 0 will make the keybinds usable without holding anything else down. Setting this to -1 will disable debug keybinds entirely.");
        config.registerBoolean("showDebugInfo", true, "Set this to false to stop showing the debug info in the F3 overlay.");
        config.registerBoolean("wireframe", false, "");
        config.registerBoolean("enableVanillaChunkMeshes", false, "Enable building of vanilla chunk meshes. Makes it possible to switch to the vanilla renderer on the fly, at the cost of reducing chunk update performance.");
        config.registerBoolean("parallelMeshBuilding", false, "Build chunk meshes in parallel on multiple threads. Significantly improves chunk rebuild performance but may cause issues on some systems. Experimental feature.");
        config.registerBoolean("lodEnabled", true, "Render simplified level-of-detail terrain beyond the normal render distance.");
        config.registerInt("lodDistance", 32, 16, makamys.neodymium.lod.LodSettings.FULL_WORLD / 16, "LOD distance in chunks, including the Full World value.");
        config.registerInt("lodQuality", 128, 16, 512, "LOD detail. Terrain cells are never larger than (distance / lodQuality) blocks, so detail falls off gradually with distance. Higher = more detail, more GPU and generation work.");
        config.registerInt("lodSatelliteDetail", 0, 0, 512, "Detail ceiling for wide satellite views. 0 is Auto. 512 uses the full LOD detail setting.");
        config.registerBoolean("lodGenerate", true, "In singleplayer, generate LOD data for terrain that hasn't been explored yet (in the background, on the integrated server thread).");
        config.registerInt("lodGenBudgetMs", 20, 0, 40, "At most this many milliseconds per server tick may be spent generating LOD data for unexplored terrain (only the idle part of the tick is used).");
        config.registerBoolean("lodDiskCache", true, "Cache LOD data on disk (in the neodymium-lod folder) so it doesn't need to be regenerated.");
        config.registerInt("lodThreads",0,0,8,"Background density workers. 0 selects the automatic count.");
        config.registerInt("lodLoadingSpeed",1,0,4,"Loading: 0 smooth, 1 balanced, 2 fast, 3 zoom burst, 4 zoom priority with aim preparation.");
        config.registerInt("lodGpuWork",1,0,2,"Terrain noise: 0 CPU only, 1 balanced GPU batches with CPU sharing during renderer speedup, 2 larger GPU batches.");
        config.registerBoolean("lodLoadingFog",true,"Hide the unbuilt terrain edge with distance fog that recedes as terrain becomes drawable.");
        config.registerInt("lodGpuMemoryMb",0,0,16384,"Shared terrain/LOD GPU allocation budget in MiB; 0 keeps the automatic 3072 MiB budget. Lower limits affect new allocations.");
    }

    @Override
    public void handleConfigProperties(AddonConfig config) {
        enabled = config.getBoolean("enabled");
        hotswap = config.getBoolean("hotswap");
        cullFaces = config.getBoolean("cullFaces");
        shortUV = config.getBoolean("shortUV");
        sortFrequency = config.getInt("sortFrequency");
        fogOcclusion = config.getBoolean("fogOcclusion");
        fogOcclusionWithoutFog = config.getBoolean("fogOcclusionWithoutFog");
        //VRAMSize = Integer.parseInt(propertyValues.get("VRAMSize"));
        renderFog = AutomatableBoolean.valueOf(config.getString("renderFog").toUpperCase());
        maxUnalignedPolygonDistance = config.getInt("maxUnalignedPolygonDistance");
        bufferSizePass0 = config.getInt("bufferSizePass0");
        bufferSizePass1 = config.getInt("bufferSizePass1");
        replaceOpenGLSplash = config.getBoolean("replaceOpenGLSplash");
        ignoreIncompatibilities = config.getBoolean("ignoreIncompatibilities");
        silenceErrors = config.getBoolean("silenceErrors");
        maxMeshesPerFrame = config.getInt("maxMeshesPerFrame");
        debugPrefix = config.getInt("debugPrefix");
        showDebugInfo = config.getBoolean("showDebugInfo");
        wireframe = config.getBoolean("wireframe");
        enableVanillaChunkMeshes = config.getBoolean("enableVanillaChunkMeshes");
        parallelMeshBuilding = config.getBoolean("parallelMeshBuilding");
        lodEnabled = config.getBoolean("lodEnabled");
        lodDistance = makamys.neodymium.lod.LodSettings.clampDistanceChunks(config.getInt("lodDistance"),false);
        lodQuality = config.getInt("lodQuality");
        lodSatelliteDetail = config.getInt("lodSatelliteDetail");
        lodGenerate = config.getBoolean("lodGenerate");
        lodGenBudgetMs = config.getInt("lodGenBudgetMs");
        lodDiskCache = config.getBoolean("lodDiskCache");
        lodThreads=config.getInt("lodThreads");lodLoadingSpeed=normalizeLoadingSpeed(config.getInt("lodLoadingSpeed"));lodGpuMemoryMb=config.getInt("lodGpuMemoryMb");
        lodGpuWork=config.getInt("lodGpuWork");
        lodLoadingFog=config.getBoolean("lodLoadingFog");
        loadLodSettings();
        worldCurvature=launchFlag("btw.terrainLod.curvature",worldCurvature);
        worldCurvatureStrength = clampCurvatureStrength(Integer.getInteger("btw.terrainLod.curvatureStrength", worldCurvatureStrength));
        boolean benchmark=Boolean.getBoolean("btw.benchmark.auto");
        lodSatelliteDetail = makamys.neodymium.lod.LodSettings.clampSatelliteDetail(
                Integer.getInteger("btw.terrainLod.satelliteDetail", benchmark ? 0 : lodSatelliteDetail));
        lodLoadingSpeed=normalizeLoadingSpeed(Integer.getInteger("neodymium.lod.loadingSpeed",benchmark?1:lodLoadingSpeed));
        lodThreads=Math.max(0,Math.min(8,Integer.getInteger("neodymium.lod.threads",benchmark?0:lodThreads)));
        lodGpuWork=Math.max(0,Math.min(2,Integer.getInteger("neodymium.lod.gpuWork",benchmark?1:lodGpuWork)));
        lodLoadingFog=launchFlag("neodymium.lod.loadingFog",!benchmark&&lodLoadingFog);
        makamys.neodymium.renderer.GpuMemoryLedger.configure(lodGpuMemoryMb);
        // Explicit launch controls override saved choices without persisting the benchmark workload.
        enabled = launchFlag("btw.neodymium", enabled);
        lodEnabled = launchFlag("btw.terrainLod", lodEnabled);
        if (System.getProperty("btw.terrainLod.radius") != null)
            lodDistance = makamys.neodymium.lod.LodSettings.clampDistanceChunks(
                    Integer.getInteger("btw.terrainLod.radius", 512) / 16,true);
        if (System.getProperty("btw.terrainLod.quality") != null)
            lodQuality = Math.max(16, Math.min(512, Integer.getInteger("btw.terrainLod.quality", 128)));
        if (Boolean.getBoolean("btw.benchmark.auto"))
            lodDiskCache = Boolean.getBoolean("btw.benchmark.visualOnly") && Boolean.getBoolean("btw.benchmark.visualCache");
    }


    /*private static boolean loadFields(Map<String, Map<String, String>> config) {
        boolean needReload = false;
        
        for(Field field : Config.class.getFields()) {
            if(!Modifier.isStatic(field.getModifiers())) continue;
            
            NeedsReload needsReload = null;
            ConfigBoolean configBoolean = null;
            ConfigInt configInt = null;
            ConfigEnum configEnum = null;
            
            for(Annotation an : field.getAnnotations()) {
                if(an instanceof NeedsReload) {
                    needsReload = (NeedsReload) an;
                } else if(an instanceof ConfigInt) {
                    configInt = (ConfigInt) an;
                } else if(an instanceof ConfigBoolean) {
                    configBoolean = (ConfigBoolean) an;
                } else if(an instanceof ConfigEnum) {
                    configEnum = (ConfigEnum) an;
                }
            }
            
            if(configBoolean == null && configInt == null && configEnum == null) continue;
            
            Object currentValue = null;
            Object newValue = null;
            try {
                currentValue = field.get(null);
            } catch (Exception e) {
                LOGGER.log(System.Logger.Level.ERROR, "Failed to get value of field " + field.getName());
                e.printStackTrace();
                continue;
            }
            
            if(configBoolean != null) {
                newValue = config.getBoolean(field.getName(), configBoolean.cat(), configBoolean.def(), configBoolean.com());
            } else if(configInt != null) {
                newValue = config.getInt(field.getName(), configInt.cat(), configInt.def(), configInt.min(), configInt.max(), configInt.com()); 
            } else if(configEnum != null) {
                boolean lowerCase = true;
                
                Class<? extends Enum> configClass = configEnum.clazz();
                Map<String, ? extends Enum> enumMap = EnumUtils.getEnumMap(configClass);
                String[] valuesStrUpper = (String[])enumMap.keySet().stream().toArray(String[]::new);
                String[] valuesStr = Arrays.stream(valuesStrUpper).map(s -> lowerCase ? s.toLowerCase() : s).toArray(String[]::new);
                
                // allow upgrading boolean to string list
                ConfigCategory cat = config.getCategory(configEnum.cat());
                Property oldProp = cat.get(field.getName());
                String oldVal = null;
                if(oldProp != null && oldProp.getType() != Type.STRING) {
                    oldVal = oldProp.getString();
                    cat.remove(field.getName());
                }
                
                String newValueStr = config.getString(field.getName(), configEnum.cat(),
                        lowerCase ? configEnum.def().toLowerCase() : configEnum.def().toUpperCase(), configEnum.com(), valuesStr);
                if(oldVal != null) {
                    newValueStr = oldVal;
                }
                if(!enumMap.containsKey(newValueStr.toUpperCase())) {
                    newValueStr = configEnum.def().toUpperCase();
                    if(lowerCase) {
                        newValueStr = newValueStr.toLowerCase();
                    }
                }
                newValue = enumMap.get(newValueStr.toUpperCase());
                
                Property newProp = cat.get(field.getName());
                if(!newProp.getString().equals(newValueStr)) {
                    newProp.set(newValueStr);
                }
            }
            
            if(needsReload != null && !newValue.equals(currentValue)) {
                needReload = true;
            }
            
            try {
                field.set(null, newValue);
            } catch (Exception e) {
                LOGGER.log(System.Logger.Level.ERROR, "Failed to set value of field " + field.getName());
                e.printStackTrace();
            }
        }
        
        return needReload;
    }*/
    
    public static boolean reloadIfChanged(ReloadInfo info) {
        boolean reloaded = false;
        if(watcher != null) {
            WatchKey key = watcher.poll();
            
            if(key != null) {
                for(WatchEvent<?> event: key.pollEvents()) {
                    if(event.context().toString().equals(configFile.getName())) {
                        //reloadConfig(info);
                        reloaded = true;
                    }
                }
                key.reset();
            }
        }
        
        return reloaded;
    }
    
    private static void registerWatchService() throws IOException {
        watcher = FileSystems.getDefault().newWatchService();
        configFile.toPath().getParent().register(watcher, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY);
    }
    
    public static List<HumanReadableConfigElement> getElements() {
        List<HumanReadableConfigElement> list = new ArrayList<>();
        for(String prop : config.get("render").values()) {
            list.add(new HumanReadableConfigElement(prop));
        }
        return list;
    }


    @Override
    public void initialize() {
        instance = this;
        NeodymiumCommand.init();
        TeleportWand.register();
    }
    
    /*public static void flush() {
        if(config.hasChanged()) {
            config.save();
        }
    }*/
    
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public static @interface NeedsReload {

    }
    
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public static @interface ConfigBoolean {

        String cat();
        boolean def();
        String com() default "";

    }
    
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public static @interface ConfigInt {

        String cat();
        int min();
        int max();
        int def();
        String com() default "";

    }
    
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    public static @interface ConfigEnum {

        String cat();
        String def();
        String com() default "";
        Class<? extends Enum> clazz();

    }
    
    public static class ReloadInfo {
        public boolean needReload;
    }
    
    public static enum AutomatableBoolean {
        FALSE, TRUE, AUTO
    }
    
}
