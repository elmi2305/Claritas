package makamys.neodymium.lod;

import net.minecraft.src.*;
import makamys.neodymium.config.Config;

/** LOD controls belong to the base video settings, including ordinary launches. */
public final class GuiLodSettings extends GuiScreen {
    private static final int[] DISTANCES=LodSettings.distances();
    private static final int[] QUALITIES={32,64,128,256,512};
    private static final String[] QUALITY_NAMES={"Low","Medium","High","Ultra","Extreme"};
    private static final int[] SATELLITE_DETAILS=LodOverviewDetail.PRESETS;
    private static final int[] BUDGETS={0,512,1024,2048,3072,4096,6144,8192};
    private static final int[] THREADS={0,1,2,3,4,6,8};
    private static final String[] LOADING_NAMES={"Smooth","Balanced","Fast","Zoom burst","Zoom priority"};
    private static final int[] CURVATURE_STRENGTHS = {25, 50, 75, 100, 125, 150, 200, 300, 400};
    private int curvatureStrength;
    private final GuiScreen parent;
    private int distance,quality,satelliteDetail,loading,threads,memory,gpuWork;
    private boolean generate,cache,loadingFog,curvature;

    public GuiLodSettings(GuiScreen parent) {
        this.parent=parent;
        distance=LodSettings.radius();quality=Config.lodQuality;
        satelliteDetail=Config.lodSatelliteDetail;
        loading=Config.lodLoadingSpeed;threads=Config.lodThreads;memory=Config.lodGpuMemoryMb;
        gpuWork=Config.lodGpuWork;
        generate=Config.lodGenerate;cache=Config.lodDiskCache;loadingFog=Config.lodLoadingFog;
        curvature=Config.worldCurvature;
        curvatureStrength=Config.worldCurvatureStrength;
    }

    public void initGui() {
        buttonList.clear();
        int y=Math.max(38,height/6);
        buttonList.add(new GuiButton(0,width/2-155,y,310,20,distanceText()));
        buttonList.add(new GuiButton(1,width/2-155,y+24,152,20,qualityText()));
        buttonList.add(new GuiButton(8,width/2+3,y+24,152,20,loadingFogText()));
        buttonList.add(new GuiButton(2,width/2-155,y+48,152,20,loadingText()));
        buttonList.add(new GuiButton(3,width/2+3,y+48,152,20,threadsText()));
        buttonList.add(new GuiButton(4,width/2-155,y+72,152,20,memoryText()));
        buttonList.add(new GuiButton(7,width/2+3,y+72,152,20,gpuWorkText()));
        buttonList.add(new GuiButton(5,width/2-155,y+96,152,20,"Generation: "+(generate?"On":"Off")));
        buttonList.add(new GuiButton(6,width/2+3,y+96,152,20,"Cache next world: "+(cache?"On":"Off")));
        buttonList.add(new GuiButton(9,width/2-155,y+120,152,20,satelliteDetailText()));
        GuiButton curvatureButton=new GuiButton(10,width/2+3,y+120,152,20,curvatureText());
        curvatureButton.enabled=!Config.fixedFunction;
        buttonList.add(curvatureButton);
        buttonList.add(new GuiButton(200,width/2-100,height-32,I18n.getString("gui.done")));
    }
    private String satelliteDetailText(){
        for(int i=1;i<SATELLITE_DETAILS.length;i++)
            if(satelliteDetail==SATELLITE_DETAILS[i])return "Satellite detail: "+QUALITY_NAMES[i-1];
        return "Satellite detail: Auto";
    }
    private String curvatureText(){return Config.fixedFunction?"Curvature: Shader only":"Curvature: "+(curvature?curvatureStrength+"%":"Off");}

    private String distanceText(){return distance==LodSettings.FULL_WORLD?"LOD distance: Full World (experimental)"
            :"LOD distance: "+distance+" blocks"+(distance>=4096?" (experimental)":"");}
    private String qualityText(){
        for(int i=0;i<QUALITIES.length;++i)if(quality==QUALITIES[i])return "LOD detail: "+QUALITY_NAMES[i]+" ("+quality+")";
        return "LOD detail: Custom ("+quality+")";
    }
    private static int next(int[] choices,int current){for(int n:choices)if(n>current)return n;return choices[0];}
    private String loadingText(){return "Loading: "+LOADING_NAMES[loading];}
    private String threadsText(){return "Workers: "+(threads==0?"Auto":threads);}
    private String memoryText(){return "Terrain VRAM: "+(memory==0?"Auto":memory+" MiB");}
    private String gpuWorkText(){return "Terrain noise: "+new String[]{"CPU only","Balanced","High GPU"}[gpuWork];}
    private String loadingFogText(){return "Loading fog: "+(loadingFog?"On":"Off");}

    protected void actionPerformed(GuiButton button) {
        if(button.id==0){distance=next(DISTANCES,distance);button.displayString=distanceText();}
        if(button.id==1){quality=next(QUALITIES,quality);button.displayString=qualityText();}
        if(button.id==2){loading=(loading+1)%LOADING_NAMES.length;button.displayString=loadingText();}
        if(button.id==3){threads=next(THREADS,threads);button.displayString=threadsText();}
        if(button.id==4){memory=next(BUDGETS,memory);button.displayString=memoryText();}
        if(button.id==5){generate=!generate;button.displayString="Generation: "+(generate?"On":"Off");}
        if(button.id==6){cache=!cache;button.displayString="Cache next world: "+(cache?"On":"Off");}
        if(button.id==7){gpuWork=(gpuWork+1)%3;button.displayString=gpuWorkText();}
        if(button.id==8){loadingFog=!loadingFog;button.displayString=loadingFogText();}
        if(button.id==9){satelliteDetail=next(SATELLITE_DETAILS,satelliteDetail);button.displayString=satelliteDetailText();}
        if (button.id == 10 && !Config.fixedFunction) {
            if (!curvature) {
                curvature = true;
                curvatureStrength = CURVATURE_STRENGTHS[0];
            } else if (curvatureStrength >= CURVATURE_STRENGTHS[CURVATURE_STRENGTHS.length - 1]) {
                curvature = false;
            } else {
                curvatureStrength = next(CURVATURE_STRENGTHS, curvatureStrength);
            }
            button.displayString = curvatureText();
        }
        if(button.id==200) {
            Config.lodLoadingSpeed=loading;Config.lodThreads=threads;Config.lodGpuMemoryMb=memory;Config.lodGenerate=generate;Config.lodDiskCache=cache;
            Config.lodGpuWork=gpuWork;
            Config.lodLoadingFog=loadingFog;
            Config.lodSatelliteDetail=satelliteDetail;
            Config.worldCurvature=curvature;
            Config.worldCurvatureStrength=curvatureStrength;
            makamys.neodymium.renderer.GpuMemoryLedger.configure(memory);LodLoading.applyWorkers();
            LodSettings.apply(distance, quality);
            mc.displayGuiScreen(parent);
        }
    }

    protected void keyTyped(char c,int key){if(key==1)mc.displayGuiScreen(parent);else super.keyTyped(c,key);}

    public void drawScreen(int mouseX,int mouseY,float partialTick) {
        drawDefaultBackground();
        drawCenteredString(fontRenderer,"Terrain LOD",width/2,18,0xFFFFFF);
        int y=Math.max(38,height/6)+146;
        String hint="F3 + Right loads at 15 FPS. F3 + Left reloads terrain.";
        int row=mouseY-Math.max(38,height/6);
        if(row>=24&&row<44&&mouseX>=width/2)hint="Fog recedes as distant terrain becomes drawable.";
        if(row>=48&&row<68)hint=mouseX<width/2?"Fast loading spends more frame time preparing terrain.":"More workers use more CPU; Auto leaves room for gameplay.";
        if(row>=48&&row<68&&mouseX<width/2){
            if(loading==LodLoading.ZOOM_BURST)hint="Hold still at 16x+ for faster initial terrain detail.";
            if(loading==LodLoading.ZOOM_PRIORITY)hint="Aim to prepare 16x+ terrain. Wheel: 2x steps. Uses spare frame time.";
        }
        if(row>=72&&row<92)hint=mouseX<width/2?"VRAM budget limits new terrain allocations.":"High GPU sends larger terrain noise batches to the GPU.";
        if(row>=96&&row<116)hint=mouseX<width/2?"Generation prepares unexplored terrain in singleplayer.":"Disk-cache changes apply when entering the next world.";
        if(row>=120&&row<140)hint=mouseX<width/2?"Auto follows LOD detail. Pick a preset to set orbital detail separately.":
                Config.fixedFunction?"Curvature requires the shader renderer.":"Cycle curvature strength. Higher percentages bend the horizon more.";
        drawCenteredString(fontRenderer,hint,width/2,y,0xCCCCCC);
        String zoomKey=LodZoom.key==null?"C":GameSettings.getKeyDisplayString(LodZoom.key.keyCode);
        drawCenteredString(fontRenderer,"Hold "+zoomKey+" to zoom and scroll to adjust magnification.",width/2,y+13,0xCCCCCC);
        super.drawScreen(mouseX,mouseY,partialTick);
    }
}
