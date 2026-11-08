package makamys.neodymium.lod;

import net.minecraft.src.*;
import makamys.neodymium.config.Config;

/** LOD controls belong to the base video settings, including ordinary launches. */
public final class GuiLodSettings extends GuiScreen {
    private static final int[] DISTANCES={256,512,1024,2048,4096,8192,LodSettings.MAX_RADIUS};
    private static final int[] QUALITIES={32,64,128,256,512};
    private static final String[] QUALITY_NAMES={"Low","Medium","High","Ultra","Extreme"};
    private final GuiScreen parent;
    private int distance,quality;

    public GuiLodSettings(GuiScreen parent) {
        this.parent=parent;
        distance=LodSettings.radius();quality=Config.lodQuality;
    }

    public void initGui() {
        buttonList.clear();
        int y=height/6+20;
        buttonList.add(new GuiButton(0,width/2-155,y,310,20,distanceText()));
        buttonList.add(new GuiButton(1,width/2-155,y+24,310,20,qualityText()));
        buttonList.add(new GuiButton(200,width/2-100,height-32,I18n.getString("gui.done")));
    }

    private String distanceText(){return "LOD distance: "+distance+" blocks"+(distance>=4096?" (experimental)":"");}
    private String qualityText(){
        for(int i=0;i<QUALITIES.length;++i)if(quality==QUALITIES[i])return "LOD detail: "+QUALITY_NAMES[i]+" ("+quality+")";
        return "LOD detail: Custom ("+quality+")";
    }
    private static int next(int[] choices,int current){for(int n:choices)if(n>current)return n;return choices[0];}

    protected void actionPerformed(GuiButton button) {
        if(button.id==0){distance=next(DISTANCES,distance);button.displayString=distanceText();}
        if(button.id==1){quality=next(QUALITIES,quality);button.displayString=qualityText();}
        if(button.id==200) {
            LodSettings.apply(distance, quality);
            mc.displayGuiScreen(parent);
        }
    }

    protected void keyTyped(char c,int key){if(key==1)mc.displayGuiScreen(parent);else super.keyTyped(c,key);}

    public void drawScreen(int mouseX,int mouseY,float partialTick) {
        drawDefaultBackground();
        drawCenteredString(fontRenderer,"Terrain LOD",width/2,18,0xFFFFFF);
        int y=height/6+76;
        drawCenteredString(fontRenderer,"Higher detail keeps distant hills and trees smaller.",width/2,y,0xCCCCCC);
        drawCenteredString(fontRenderer,"Large distances and high detail take longer to load.",width/2,y+13,0xCCCCCC);
        drawCenteredString(fontRenderer,"Detail also adapts to your height above the terrain.",width/2,y+26,0xCCCCCC);
        drawCenteredString(fontRenderer,"Shorter distances concentrate detail nearby.",width/2,y+39,0xCCCCCC);
        drawCenteredString(fontRenderer,"Done applies changes. LOD requires Far in the Overworld.",width/2,y+62,0xAAAAAA);
        super.drawScreen(mouseX,mouseY,partialTick);
    }
}
