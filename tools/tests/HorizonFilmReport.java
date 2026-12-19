import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/**
 * Offline inspection of paired framebuffer and first-surface checkpoints.
 * Never use the last frame as settled ground truth just because the run ended.
 * All differences are between frames with the same pose and final lens.
 */
public final class HorizonFilmReport {
    private static final int W=240,H=135,N=W*H;
    private static final String[] CASES={"film-oblique-64","film-turn-64","film-return-64","film-fresh-16"};

    private static final class Frame {
        final double zoom,ms;
        final int tier,target;
        final boolean pending,ready;
        final int[] rgb=new int[N],raw=new int[960*540],distance=new int[N],level=new int[N],flags=new int[N];
        int terrain,unknown,coarse,water,sky,aim;
        Frame(Path dir,String name,String line,ByteBuffer bytes)throws Exception{
            String[] c=line.split(",");
            target=Integer.parseInt(c[0]);ms=Long.parseLong(c[1])/1000d;zoom=Double.parseDouble(c[3]);
            tier=Integer.parseInt(c[4]);pending=Boolean.parseBoolean(c[5]);ready=Boolean.parseBoolean(c[6]);
            String label=target<0?"full":c[0];
            BufferedImage image=ImageIO.read(dir.resolve(name+"-"+label+".png").toFile());
            if(image==null||image.getWidth()!=1280||image.getHeight()!=720)throw new IllegalArgumentException("guard frame");
            image.getRGB(160,90,960,540,raw,0,960);
            // Raw GL field coordinates are bottom-up; PNG coordinates are top-down.
            for(int j=0;j<N;j++){
                int x=j%W,y=H-1-j/W,i=x+y*W;
                int l=level[i]=bytes.get()&255;
                flags[i]=bytes.get()&255;bytes.getShort();
                distance[i]=bytes.getInt();
                rgb[i]=raw[(4*y+1)*960+4*x+2];
                if(l==255)++sky;
                else if(l==254)++unknown;
                else{
                    ++terrain;
                    if(l>=5)++coarse;
                    if((flags[i]&2)!=0)++water;
                    if((flags[i]&1)!=0)++aim;
                }
            }
        }
        boolean stableTier(){return ready&&!pending;}
    }

    private static List<Frame> load(Path dir,String name)throws Exception{
        List<String> lines=Files.readAllLines(dir.resolve(name+"-timeline.csv"));
        ByteBuffer bytes=ByteBuffer.wrap(Files.readAllBytes(dir.resolve(name+"-field.bin")));
        if(bytes.remaining()!=N*8*(lines.size()-1))throw new IllegalArgumentException("field size");
        List<Frame> frames=new ArrayList<>();
        for(String s:lines.subList(1,lines.size()))frames.add(new Frame(dir,name,s,bytes));
        return frames;
    }
    private static int color(int a,int b){
        int d=0;
        for(int i=0;i<24;i+=8)d=Math.max(d,Math.abs(((a>>i)&255)-((b>>i)&255)));
        return d;
    }
    private static boolean blue(int c){return (c&255)>2*((c>>16)&255)&&(c&255)>1.5*((c>>8)&255);}
    private static double pct(int n,int den){return 100d*n/Math.max(1,den);}
    private static int band(int d){return d<4000?0:d<8000?1:d<16000?2:d<32000?3:d<64000?4:5;}

    private static final class Diff {
        int rgb,minor,outline,range,shore,unconfirmed,geom,largeCluster,largest,x0,x1,y0,y1,colorOnly,replaced,refined,regressed;
        final int[] bands=new int[6];
        final int[] byLevel=new int[6];
        Diff(Frame a,Frame b){
            if(a.zoom!=b.zoom)throw new IllegalArgumentException("Unequal lenses");
            for(int i=0;i<a.raw.length;i++){
                int d=color(a.raw[i],b.raw[i]);
                if(d>=32)++rgb;else if(d>0&&d<12)++minor;
            }
            boolean[] marks=new boolean[N];
            for(int i=0;i<N;i++){
                int p=a.level[i],q=b.level[i];
                if(p==254||q==254)continue;
                if(p!=q){++replaced;if(Math.max(p,q)<254){if(q<p)++refined;else ++regressed;}}
                if((p==255)!=(q==255)){++outline;marks[i]=true;}
                if(p<254&&q<254){
                    int near=Math.min(a.distance[i],b.distance[i]);
                    // Conservative range threshold to suppress depth quantization
                    // and tiny within-face changes; not a semantic detection rule.
                    if(Math.abs(a.distance[i]-b.distance[i])>Math.max(64,.02*near)){++range;marks[i]=true;}
                    boolean classified=((a.flags[i]^b.flags[i])&2)!=0;
                    boolean visible=blue(a.rgb[i])!=blue(b.rgb[i]);
                    if(classified&&visible){++shore;marks[i]=true;}
                    else if(classified||visible)++unconfirmed;
                }
                if(marks[i]){
                    ++geom;
                    ++bands[band(p==255?b.distance[i]:a.distance[i])];
                    ++byLevel[p<3?0:p<7?p-2:5];
                }else if(color(a.rgb[i],b.rgb[i])>=32)++colorOnly;
            }
            int[] queue=new int[N];
            for(int i=0;i<N;i++){
                if(!marks[i])continue;
                int size=1,left=W,top=H,right=-1,bottom=-1;
                queue[0]=i;marks[i]=false;
                for(int k=0;k<size;k++){
                    int pos=queue[k],x=pos%W,y=pos/W;
                    left=Math.min(left,x);right=Math.max(right,x);top=Math.min(top,y);bottom=Math.max(bottom,y);
                    for(int yy=Math.max(0,y-1);yy<=Math.min(H-1,y+1);yy++)
                        for(int xx=Math.max(0,x-1);xx<=Math.min(W-1,x+1);xx++){
                            int n=yy*W+xx;
                            if(marks[n]){marks[n]=false;queue[size++]=n;}
                        }
                }
                if(size>=16)largeCluster+=size;
                if(size>largest){
                    largest=size;x0=left*4;x1=right*4+3;y0=top*4;y1=bottom*4+3;
                }
            }
        }
        String summary(){
            return String.format(Locale.ROOT,"rgb=%.3f geom=%.3f broad=%.3f range=%d shore=%d sky=%d colorOnly=%.3f refine=%d back=%d max=%d@%d:%d-%d:%d",
                    pct(rgb,960*540),pct(geom,N),pct(largeCluster,N),range,shore,outline,pct(colorOnly,N),refined,regressed,largest,x0,y0,x1,y1);
        }
    }
    private static Frame deadline(List<Frame> frames){
        Frame hit=null;
        for(Frame f:frames)if(f.ms<1000&&f.zoom==frames.get(frames.size()-1).zoom)hit=f;
        if(hit==null)throw new IllegalStateException("No full lens before 1s");
        return hit;
    }
    private static String report(String name,List<Frame> frames){
        Frame prior=null,limit=deadline(frames),last=frames.get(frames.size()-1);
        double held=0,identical=0;boolean contiguous=true,exact=true;
        for(int i=frames.size()-2;i>=0;i--){
            Frame f=frames.get(i);if(f.zoom!=last.zoom)break;
            Diff d=new Diff(f,last);
            contiguous&=d.largeCluster==0&&d.geom<=N/1000&&d.rgb<=960*540/1000&&d.replaced<=N/1000;
            exact&=d.replaced==0&&d.geom==0&&d.rgb==0;
            if(contiguous)held=last.ms-f.ms;
            if(exact)identical=last.ms-f.ms;
        }
        System.out.printf(Locale.ROOT,"%s last=%.1f tier=%d pending=%s ready=%s observedPlateauMs=%.1f strictMs=%.1f qualified=%s%n",
                name,last.ms,last.tier,last.pending,last.ready,held,identical,held>=15000&&last.stableTier());
        for(Frame f:frames){
            System.out.printf(Locale.ROOT,"%.1f x%.2f L%d pending=%s terrain=%d coarse=%.2f water=%d unknown=%d planned=%d",
                    f.ms,f.zoom,f.tier,f.pending,f.terrain,pct(f.coarse,f.terrain),f.water,f.unknown,f.aim);
            if(f.zoom==last.zoom){
                Diff d=new Diff(f,last);
                if(prior!=null){
                    Diff step=new Diff(prior,f);
                    System.out.printf(Locale.ROOT," stepRgb=%.3f stepGeo=%.3f stepMax=%d",pct(step.rgb,960*540),pct(step.geom,N),step.largest);
                }
                System.out.print(" toLast "+d.summary());
                prior=f;
            }
            System.out.println();
        }
        Diff drift=new Diff(limit,last);
        return String.format(Locale.ROOT,"%s %.1fms to observed endpoint: %s radial=%s L2-/3/4/5/6/7+=%s%n",
                name,limit.ms,drift.summary(),java.util.Arrays.toString(drift.bands),java.util.Arrays.toString(drift.byLevel));
    }
    public static void main(String[] args)throws Exception{
        Path root=Path.of(args[0]);
        Frame fixed=null;
        List<String> summary=new ArrayList<>();
        for(String name:CASES){
            List<Frame> frames=load(root,name);
            summary.add(report(name,frames));
            if(args.length>1&&!args[1].isBlank()){
                List<Frame> ref=load(Path.of(args[1]),name);
                Frame endpoint=ref.get(ref.size()-1);
                summary.add(name+" vs other run's last observation:\n");
                for(Frame f:frames)if(f==deadline(frames)||f.target==3200||f.target==10000||f==frames.get(frames.size()-1)){
                    Diff d=new Diff(f,endpoint);
                    summary.add(String.format(Locale.ROOT,"  %.1fms vs %.1fms: %s radial=%s%n",f.ms,endpoint.ms,d.summary(),
                            java.util.Arrays.toString(d.bands)));
                }
            }
            if(name.equals(CASES[0]))fixed=frames.get(frames.size()-1);
            if(name.equals(CASES[2])){
                summary.add("warm deadline vs earlier held: "+new Diff(deadline(frames),fixed).summary()+"\n");
                summary.add("warm endpoint vs earlier held: "+new Diff(frames.get(frames.size()-1),fixed).summary()+"\n");
            }
        }
        for(String s:summary)System.out.print(s);
    }
}
