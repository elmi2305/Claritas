package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.nio.FloatBuffer;
import makamys.neodymium.config.Config;

/** The actual selector keeps surface/zoom detail while allowing a bounded overview pixel target. */
public class LodOverviewDetailCheck {
    static void require(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    static Field field(Class<?> type,String name)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    static double far(LodManager manager)throws Exception{return field(LodManager.class,"selectionFarQuality").getDouble(manager);}
    public static void main(String[] args)throws Exception {
        double base=128+Math.sqrt(384)*8;
        int auto = LodOverviewDetail.AUTO_DETAIL;
        for(double quality:new double[]{16,32,64,128,base,512,1024}){
            double previous=quality;
            for(int i=0;i<=2000;i++){
                double gap=i*128d,q=LodOverviewDetail.quality(quality,gap,.8079971768,auto);
                require(q<=previous+1e-10&&q<=quality&&q>=Math.min(quality,128),"Altitude transition is unbounded or reverses");previous=q;
                if(quality<=128)require(q==quality,"Lower presets changed");
            }
        }
        for(double height:new double[]{0,64,320,8192,16384,65536,131072}){
            double previous=0;
            for(int i=0;i<=1000;i++){
                double scale=.25+i*.128,q=LodOverviewDetail.quality(base,height,scale,auto);
                require(q>=previous-1e-10,"Zoom loses detail");previous=q;
            }
        }
        require(LodOverviewDetail.quality(base,0,1,auto)==base,"Surface target changed");
        require(LodOverviewDetail.quality(base,65536,.8079971768,auto)==128,"Overview target not applied");
        require(LodOverviewDetail.quality(base,65536,.8079971768*16,auto)==base,"Zoom did not restore original target");
        require(LodOverviewDetail.quality(base,Double.NaN,1,auto)==base&&LodOverviewDetail.quality(base,65536,0,auto)==base,"Invalid projection reduced detail");
        for(double edge:new double[]{8192,32768})require(Math.abs(LodOverviewDetail.quality(base,edge-1e-3,1,auto)-LodOverviewDetail.quality(base,edge+1e-3,1,auto))<1e-6,"Overview blend jumps at boundary");
        require(LodSettings.clampSatelliteDetail(-1)==0 && LodSettings.clampSatelliteDetail(1)==128
                && LodSettings.clampSatelliteDetail(256)==256 && LodSettings.clampSatelliteDetail(1024)==512,"Detail setting out of bounds");
        for (int detail : new int[]{128,160,192,224,256,512}) {
            double expected = Math.min(base, detail);
            require(LodOverviewDetail.quality(base,131072,1,detail)==expected,"Satellite preset ignored");
            require(LodOverviewDetail.quality(64,131072,1,detail)==64,"Satellite preset exceeded the selected LOD detail");
            require(LodOverviewDetail.quality(base,256,1,detail)==base,"Satellite preset affected the surface");
            require(LodOverviewDetail.quality(base,131072,32,detail)==base,"Satellite preset affected the zoomed target");
        }
        require(LodOverviewDetail.fullWorldAutoCeiling(.01, 1)==64,"Subpixel wide overview retains expensive detail");
        require(LodOverviewDetail.fullWorldAutoCeiling(.125, 1)>64 && LodOverviewDetail.fullWorldAutoCeiling(.125, 1)<128,
                "Relief transition lacks an intermediate target");
        require(LodOverviewDetail.fullWorldAutoCeiling(.25, 1)==128,"Visible relief reduced detail");
        require(LodOverviewDetail.fullWorldAutoCeiling(.01, 2)==128,"Narrow lens lost the normal satellite target");

        require(Math.abs(LodOverviewDetail.fullWorldFlightFarQuality(base,0,1)-base*.10)<1e-9,"Ground flight did not use the measured far target");
        require(LodOverviewDetail.fullWorldFlightFarQuality(base,8192,1)==base,"High altitude flight lost its full detail target");
        require(LodOverviewDetail.fullWorldFlightFarQuality(base,0,2)==128,"Wide Full World zoom kept invisible far detail");
        require(LodOverviewDetail.fullWorldFlightFarQuality(base,0,4)==128,"4x Full World detail exceeded the measured far target");
        require(LodOverviewDetail.fullWorldFlightFarQuality(base,0,8)>128
                &&LodOverviewDetail.fullWorldFlightFarQuality(base,0,8)<base,"Zoom did not smoothly restore flight detail");
        require(LodOverviewDetail.fullWorldFlightFarQuality(base,0,16)==base,"16x zoom did not restore the configured far target");
        require(LodOverviewDetail.fullWorldFlightFarQuality(base,Double.NaN,1)==base,"Invalid altitude reduced flight detail");
        double previousZoomQuality=base*.10;
        for(double zoom:new double[]{1,1.25,1.5,1.75,2,4,8,12,16}){
            double q=LodOverviewDetail.fullWorldFlightFarQuality(base,0,zoom);
            require(q>=previousZoomQuality-1e-9&&q<=base,"Zoom transition lost detail or left the safe quality range");previousZoomQuality=q;
        }
        double previousAltitudeQuality=base*.10;
        for(double gap:new double[]{0,1024,2048,4096,6144,8192}){
            double q=LodOverviewDetail.fullWorldFlightFarQuality(base,gap,1);
            require(q>=previousAltitudeQuality-1e-9&&q<=base,"Altitude transition lost detail or left the safe quality range");previousAltitudeQuality=q;
        }

        Class<?> u=Class.forName("sun.misc.Unsafe");Field f=u.getDeclaredField("theUnsafe");f.setAccessible(true);Object unsafe=f.get(null);
        LodManager manager=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(unsafe,LodManager.class);LodView view=new LodView();field(LodManager.class,"view").set(manager,view);
        Method configure=LodManager.class.getDeclaredMethod("configureSelection");configure.setAccessible(true);
        int oldQuality=Config.lodQuality,oldDistance=Config.lodDistance,oldSatellite=Config.lodSatelliteDetail;
        Field zoomField=field(LodZoom.class,"current");double oldZoom=zoomField.getDouble(null);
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

            Config.lodDistance=LodSettings.FULL_WORLD/16;Config.lodQuality=512;Config.lodSatelliteDetail=512;
            field(LodManager.class,"camY").setDouble(manager,250);zoomField.setDouble(null,4);configure.invoke(manager);
            require(far(manager)==128,"Actual low-altitude Full World selection missed the 4x far-detail cap");
            zoomField.setDouble(null,8);configure.invoke(manager);double restoredAtEight=far(manager);
            require(restoredAtEight>128&&restoredAtEight<base,"Actual Full World selection did not blend detail at 8x");
            zoomField.setDouble(null,16);configure.invoke(manager);require(Math.abs(far(manager)-base)<1e-9,"Actual Full World selection did not restore configured detail at 16x");

            FloatBuffer model = FloatBuffer.allocate(16), projection = FloatBuffer.allocate(16);
            model.put(0,1).put(6,1).put(9,1).put(15,1); // Right +X, up +Z, forward -Y.
            projection.put(0,.64f).put(5,1.14f);
            view.update(model,projection,1920,1080,1);
            Config.lodDistance=16384;
            field(LodManager.class,"camY").setDouble(manager,20_000_000);
            Config.lodSatelliteDetail=0;configure.invoke(manager);require(far(manager)==128,"Numeric preset picked Full World detail");
            Config.lodDistance=LodSettings.FULL_WORLD/16;configure.invoke(manager);require(far(manager)==64,"Full World did not use the subpixel target");
            Config.lodSatelliteDetail=160;configure.invoke(manager);require(far(manager)==160,"Manual satellite detail was overridden");
            Config.lodSatelliteDetail=0;
            projection.put(0,1.28f).put(5,2.28f);view.update(model,projection,1920,1080,2);
            zoomField.setDouble(null,1);configure.invoke(manager);require(far(manager)==128,"Full World zoom failed to recover the normal overview target");
        }finally{Config.lodQuality=oldQuality;Config.lodDistance=oldDistance;Config.lodSatelliteDetail=oldSatellite;zoomField.setDouble(null,oldZoom);}
        System.out.println("PASS: low-altitude Full World far detail caps at 4x and restores by 16x; satellite presets, surface detail and native bands remain intact");
    }
}
