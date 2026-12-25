package makamys.neodymium.lod;

import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import makamys.neodymium.config.Config;

/** Exercise the actual split predicate with identical ready ancestors in every direction. */
public class LodOverviewDetailCheck {
    static void require(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    static Field field(Class<?> type,String name)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    static void set(LodManager m,String key,Object v)throws Exception{field(LodManager.class,key).set(m,v);}

    public static void main(String[] args)throws Exception {
        Class<?> u=Class.forName("sun.misc.Unsafe");
        LodManager m=(LodManager)u.getMethod("allocateInstance",Class.class).invoke(field(u,"theUnsafe").get(null),LodManager.class);
        Method configure=LodManager.class.getDeclaredMethod("configureSelection");configure.setAccessible(true);
        Method split=LodManager.class.getDeclaredMethod("shouldSplit",int.class,int.class,int.class,double.class,boolean.class);
        split.setAccessible(true);
        set(m,"store",new LodStore(r->r.state=LodStore.REGION_LOADED,false));
        set(m,"horizon",new TerrainHorizon());
        set(m,"blockedRefinement",new LodLongSet());
        LodLongSet ready=new LodLongSet();set(m,"splitTiles",ready);
        Config.lodDistance=LodSettings.FULL_WORLD/16;
        int[] presets={32,64,128,256,512};
        int checks=0;
        for(double height:new double[]{175,16000,65536,20_000_000}){
            set(m,"camY",height);
            double previous=0;
            for(int i=0;i<presets.length;i++){
                Config.lodQuality=presets[i];
                int setting=LodOverviewDetail.PRESETS[i+1];
                int satellite=LodOverviewDetail.satelliteTarget(setting,32);
                require(satellite==LodOverviewDetail.satelliteTarget(0,presets[i]),"Auto does not follow ground preset");
                require(satellite==LodOverviewDetail.satelliteTarget(setting,512),"Manual satellite detail capped by ground preset");
                double q=LodOverviewDetail.quality(presets[i],Math.max(0,height-256),satellite);
                require(q>previous*1.5,"Presets too close");previous=q;
                for(int mode:new int[]{0,setting}){
                    Config.lodSatelliteDetail=mode;
                    boolean[] reference=new boolean[23*128];
                    // Unzoomed (1x) rings must be 100% independent of camera yaw and pitch.
                    for(int yaw:new int[]{0,45,90,180,270,0}){
                        LodView view=LodProjectionConeCheck.camera(yaw,yaw==45?90:15,1);
                        field(LodView.class,"magnification").setDouble(view,1);
                        set(m,"view",view);configure.invoke(m);
                        require(field(LodManager.class,"selectionFarQuality").getDouble(m)==q,"Selector ignored preset");
                        for(int level=1;level<=22;level++){
                            boolean coarse=false;
                            int size=LodMath.tileSizeBlocks(level);
                            for(int tx=0;tx<128;tx++){
                                double d=tx*(double)size;
                                if(d>=30_000_000)break;
                                ready.add(LodMath.tileKey(level,tx,0));
                                boolean yes=(boolean)split.invoke(m,level,tx,0,d,false);
                                int k=level*128+tx;
                                if(yaw==0)reference[k]=yes;
                                require(reference[k]==yes,"Unzoomed turn changed split");
                                require(!yes||!coarse,"Fine island outside a coarser unzoomed ring");
                                if(!yes)coarse=true;
                                if(height==20_000_000&&i==4&&level==15&&tx==0)require(yes,"Extreme stopped at L15");
                                ++checks;
                            }
                        }
                    }
                    // Zoomed (16x): off-lens tiles keep the exact 1x radial ring (no coarsening, no 360-degree explosion),
                    // while in-lens tiles form monotonic concentric rings with no center-vs-edge skew.
                    LodView away=LodProjectionConeCheck.camera(90,15,16);
                    field(LodView.class,"magnification").setDouble(away,16);
                    set(m,"view",away);configure.invoke(m);
                    for(int level=1;level<=22;level++){
                        int size=LodMath.tileSizeBlocks(level);
                        for(int tx=1;tx<128;tx++){
                            double d=tx*(double)size;
                            if(d>=30_000_000)break;
                            if(away.visible(tx*(double)size,0,size,height))continue;
                            ready.add(LodMath.tileKey(level,tx,0));
                            boolean yes=(boolean)split.invoke(m,level,tx,0,d,false);
                            require(yes==reference[level*128+tx],"Off-lens zoomed tile diverged from 1x ring");
                            ++checks;
                        }
                    }
                    LodView aimedCenter=LodProjectionConeCheck.camera(270,height>10000?85:2,16);
                    LodView aimedEdge=LodProjectionConeCheck.camera(272,height>10000?85:2,16);
                    field(LodView.class,"magnification").setDouble(aimedCenter,16);
                    field(LodView.class,"magnification").setDouble(aimedEdge,16);
                    for(int level=1;level<=22;level++){
                        boolean coarse=false;
                        int size=LodMath.tileSizeBlocks(level);
                        for(int tx=0;tx<128;tx++){
                            double d=tx*(double)size;
                            if(d>=30_000_000)break;
                            if(!aimedCenter.visible(tx*(double)size,0,size,height))continue;
                            ready.add(LodMath.tileKey(level,tx,0));
                            set(m,"view",aimedCenter);configure.invoke(m);
                            boolean centerYes=(boolean)split.invoke(m,level,tx,0,d,false);
                            require(!centerYes||!coarse,"Fine island outside coarser zoomed ring");
                            if(!centerYes)coarse=true;
                            if(aimedEdge.visible(tx*(double)size,0,size,height)){
                                set(m,"view",aimedEdge);configure.invoke(m);
                                boolean edgeYes=(boolean)split.invoke(m,level,tx,0,d,false);
                                require(centerYes==edgeYes,"Zoomed center-vs-edge view angle changed ring");
                            }
                            ++checks;
                        }
                    }
                }
            }
        }
        // Verify 64x optical zoom genuinely refines distant ground & orbital tiles and withinRings admits them.
        Config.lodQuality=512;Config.lodSatelliteDetail=0;
        set(m,"camX",0d);set(m,"camZ",0d);set(m,"camY",175d);
        LodView zoom64=LodProjectionConeCheck.camera(270,1,64);
        field(LodView.class,"magnification").setDouble(zoom64,64);
        set(m,"view",zoom64);configure.invoke(m);
        ready.add(LodMath.tileKey(1,125,0)); // 4,000 blocks along +X
        require((boolean)split.invoke(m,1,125,0,4000d,false),"64x ground zoom failed to split L1->L0 at 4km");
        Method withinRings=LodManager.class.getDeclaredMethod("withinRings",LodTile.class);withinRings.setAccessible(true);
        LodTile farL0=new LodTile(0,250,0); // 4,000 blocks along +X
        require((boolean)withinRings.invoke(m,farL0),"withinRings rejected 4km L0 under 64x zoom");
        LodView unzoomed=LodProjectionConeCheck.camera(270,1,1);
        field(LodView.class,"magnification").setDouble(unzoomed,1);
        set(m,"view",unzoomed);configure.invoke(m);
        require(!(boolean)withinRings.invoke(m,farL0),"withinRings leaked 4km L0 while unzoomed");
        set(m,"camY",20_000_000d);
        LodView orbit64=LodProjectionConeCheck.camera(0,90,64);
        field(LodView.class,"magnification").setDouble(orbit64,64);
        set(m,"view",orbit64);configure.invoke(m);
        ready.add(LodMath.tileKey(12,0,0));
        require((boolean)split.invoke(m,12,0,0,0d,false),"64x orbital zoom failed to refine below L14");
        require(LodSettings.clampSatelliteDetail(224)==256 && LodSettings.clampSatelliteDetail(-1)==0,"Legacy preset migration");
        ByteBuffer pixels=ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<=LodMath.MAX_LEVEL;i++){
            int rgb=LodDetailLegend.COLORS[i];
            pixels.putInt(0,rgb|0xff000000).putInt(4,rgb).putInt(8,0x123456);
            require(LodDetailLegend.levels(pixels,(1<<23)-1)==(1<<i),"Missing or ambiguous legend color");
            require(LodDetailLegend.levels(pixels,~(1<<i))==0,"Occluded level in legend");
        }
        System.out.println("PASS: "+checks+" radial split probes, Auto and manual presets, zoom, turns and all legend colors");
    }
}
