package makamys.neodymium.lod;

import java.lang.reflect.*;
import makamys.neodymium.config.Config;

/** The actual selector keeps surface/zoom detail while allowing a bounded overview pixel target. */
public class LodOverviewDetailCheck {
    static void require(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    static Field field(Class<?> type,String name)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    static double far(LodManager manager)throws Exception{return field(LodManager.class,"selectionFarQuality").getDouble(manager);}
    public static void main(String[] args)throws Exception {
        double base=128+Math.sqrt(384)*8;
        for(double quality:new double[]{16,32,64,128,base,512,1024}){
            double previous=quality;
            for(int i=0;i<=2000;i++){
                double gap=i*128d,q=LodOverviewDetail.quality(quality,gap,.8079971768,0);
                require(q<=previous+1e-10&&q<=quality&&q>=Math.min(quality,128),"Altitude transition is unbounded or reverses");previous=q;
                if(quality<=128)require(q==quality,"Lower presets changed");
            }
        }
        for(double height:new double[]{0,64,320,8192,16384,65536,131072}){
            double previous=0;
            for(int i=0;i<=1000;i++){
                double scale=.25+i*.128,q=LodOverviewDetail.quality(base,height,scale,0);
                require(q>=previous-1e-10,"Zoom loses detail");previous=q;
            }
        }
        require(LodOverviewDetail.quality(base,0,1,0)==base,"Surface target changed");
        require(LodOverviewDetail.quality(base,65536,.8079971768,0)==128,"Overview target not applied");
        require(LodOverviewDetail.quality(base,65536,.8079971768*16,0)==base,"Zoom did not restore original target");
        require(LodOverviewDetail.quality(base,Double.NaN,1,0)==base&&LodOverviewDetail.quality(base,65536,0,0)==base,"Invalid projection reduced detail");
        for(double edge:new double[]{8192,32768})require(Math.abs(LodOverviewDetail.quality(base,edge-1e-3,1,0)-LodOverviewDetail.quality(base,edge+1e-3,1,0))<1e-6,"Overview blend jumps at boundary");
        require(LodSettings.clampSatelliteDetail(-1)==0 && LodSettings.clampSatelliteDetail(1)==128
                && LodSettings.clampSatelliteDetail(256)==256 && LodSettings.clampSatelliteDetail(1024)==512,"Detail setting out of bounds");
        for (int detail : new int[]{0,160,192,224,256,512}) {
            double expected = Math.min(base, detail == 0 ? 128 : detail);
            require(LodOverviewDetail.quality(base,131072,1,detail)==expected,"Satellite preset ignored");
            require(LodOverviewDetail.quality(64,131072,1,detail)==64,"Satellite preset exceeded the selected LOD detail");
            require(LodOverviewDetail.quality(base,256,1,detail)==base,"Satellite preset affected the surface");
            require(LodOverviewDetail.quality(base,131072,32,detail)==base,"Satellite preset affected the zoomed target");
        }

        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);Object unsafe=f.get(null);
        LodManager manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(unsafe,LodManager.class);LodView view=new LodView();field(LodManager.class,"view").set(manager,view);
        Method configure=LodManager.class.getDeclaredMethod("configureSelection");configure.setAccessible(true);
        int oldQuality=Config.lodQuality,oldDistance=Config.lodDistance,oldSatellite=Config.lodSatelliteDetail;
        try {
            Config.lodQuality=512;Config.lodDistance=16384;Config.lodSatelliteDetail=0;
            field(LodView.class,"scale").setDouble(view,.8079971768);field(LodManager.class,"camY").setDouble(manager,68.62);configure.invoke(manager);
            require(Math.abs(far(manager)-base)<1e-9,"Actual surface selection changed");double[] bands=new double[3];String[] names={"nearOne","nearTwo","nearFour"};
            for(int i=0;i<3;i++)bands[i]=field(LodManager.class,names[i]).getDouble(manager);
            field(LodManager.class,"camY").setDouble(manager,65536);configure.invoke(manager);require(far(manager)==128,"Actual overview selection ignored target");
            Config.lodSatelliteDetail=256;configure.invoke(manager);require(far(manager)==256,"Selector ignored the raised ceiling");
            Config.lodSatelliteDetail=512;configure.invoke(manager);require(Math.abs(far(manager)-base)<1e-9,"Selector did not preserve the full LOD preset");
            Config.lodSatelliteDetail=256;
            field(LodView.class,"scale").setDouble(view,.8079971768*16);configure.invoke(manager);require(Math.abs(far(manager)-base)<1e-9,"Actual zoom selection did not recover fine target");
            for(int i=0;i<3;i++)require(field(LodManager.class,names[i]).getDouble(manager)==bands[i],"Native handoff bands changed");
        }finally{Config.lodQuality=oldQuality;Config.lodDistance=oldDistance;Config.lodSatelliteDetail=oldSatellite;}
        System.out.println("PASS: bounded overview and satellite presets, unchanged lower presets and surface; actual 256k selector restores full detail at 16x with native bands preserved");
    }
}
