import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;

/** Compare actual first-surface LOD ownership with fixed masks derived from
 * one same-pose late observation. Neither data nor masks go to the renderer. */
public final class HorizonNearReport {
    static final int W=240,H=135,N=W*H;
    static final String[] CASES={"film-oblique-64","film-turn-64","film-return-64","film-fresh-16"};
    static final class Frame {
        final int target;
        final double ms,zoom;
        final int[] level=new int[N],range=new int[N],flags=new int[N],rgb=new int[960*540];
        Frame(Path root,String scene,String line,ByteBuffer buf)throws Exception{
            String[] s=line.split(",");
            target=Integer.parseInt(s[0]);ms=Long.parseLong(s[1])/1000d;zoom=Double.parseDouble(s[3]);
            String suffix=target==-1?"full":s[0];
            BufferedImage im=ImageIO.read(root.resolve(scene+"-"+suffix+".png").toFile());
            if(im.getWidth()!=1280||im.getHeight()!=720)throw new IllegalArgumentException("Not a 1280x720 game crop");
            im.getRGB(160,90,960,540,rgb,0,960);
            for(int p=0;p<N;p++){
                int i=p%W+(H-1-p/W)*W;
                level[i]=buf.get()&255;flags[i]=buf.get()&255;
                buf.getShort();range[i]=buf.getInt();
            }
        }
    }
    static List<Frame> read(Path root,String name)throws Exception{
        List<String> lines=Files.readAllLines(root.resolve(name+"-timeline.csv"));
        ByteBuffer field=ByteBuffer.wrap(Files.readAllBytes(root.resolve(name+"-field.bin")));
        if(field.remaining()!=N*(lines.size()-1)*8)throw new IllegalArgumentException("field length");
        List<Frame> out=new ArrayList<>();
        for(int i=1;i<lines.size();i++)out.add(new Frame(root,name,lines.get(i),field));
        return out;
    }
    static boolean color(int a,int b){
        for(int k=0;k<24;k+=8)if(Math.abs(((a>>k)&255)-((b>>k)&255))>=32)return true;
        return false;
    }
    static boolean blue(int c){return(c&255)>2*((c>>16)&255)&&(c&255)>1.5*((c>>8)&255);}
    static double fraction(int n,int m){return 100d*n/Math.max(1,m);}
    static void report(String name,List<Frame> series,Frame ref){
        if(ref.zoom!=series.get(series.size()-1).zoom)throw new IllegalArgumentException("Unequal lenses");
        int[] sorted=Arrays.stream(ref.range).filter(d->d>0).sorted().toArray();
        if(sorted.length==0)throw new IllegalArgumentException("No valid terrain");
        int near=sorted[sorted.length/4],far=sorted[sorted.length*3/4];
        System.out.printf(Locale.ROOT,"%s ref=%.1f near<=%d far>=%d%n",name,ref.ms,near,far);
        int[] hist=new int[6];
        for(int mask=0;mask<4;mask++){
            String region=new String[]{"near","bottom","far","scene"}[mask];
            double t50=-1,t90=-1,hold50=-1,hold90=-1;
            double fresh50=-1,fresh90=-1,steady50=-1,steady90=-1;
            String deadline="MISSING";
            for(Frame f:series){
                if(f.zoom!=ref.zoom)continue;
                Arrays.fill(hist,0);
                int count=0,l0=0,l1=0,broad=0,proof=0,marked=0,valid=0,changed=0,geometry=0;
                for(int i=0;i<N;i++){
                    if(mask==0&&(ref.range[i]<=0||ref.range[i]>near)
                        ||mask==1&&i/W<90||mask==2&&ref.range[i]<far)continue;
                    ++count;
                    if(f.level[i]<254){
                        ++valid;++hist[Math.min(5,f.level[i])];
                        if(f.level[i]==0)++l0;
                        if(f.level[i]<=1)++l1;
                        if(f.level[i]>=5)++broad;
                        if((f.flags[i]&8)!=0)++marked;
                        if((f.flags[i]&4)!=0&&f.level[i]==0)++proof;
                    }
                    int p=4*(i%W)+4*(i/W)*960;
                    int middle=p+962;
                    int depth=Math.min(f.range[i],ref.range[i]);
                    if((f.level[i]==255)!=(ref.level[i]==255)
                            ||depth>0&&(Math.abs(f.range[i]-ref.range[i])>Math.max(64,.02*depth)
                            ||((f.flags[i]^ref.flags[i])&2)!=0&&blue(f.rgb[middle])!=blue(ref.rgb[middle])))++geometry;
                    if(f.ms<1000||f.target==3200){
                        for(int y=0;y<4;y++)for(int x=0;x<4;x++){
                            int j=p+x+960*y;if(color(f.rgb[j],ref.rgb[j]))++changed;
                        }
                    }
                }
                if(l0*2>=count){if(t50<0)t50=f.ms;if(hold50<0)hold50=f.ms;}else hold50=-1;
                if(l0*10>=count*9){if(t90<0)t90=f.ms;if(hold90<0)hold90=f.ms;}else hold90=-1;
                if(marked>0&&proof*2>=count){if(fresh50<0)fresh50=f.ms;if(steady50<0)steady50=f.ms;}else steady50=-1;
                if(marked>0&&proof*10>=count*9){if(fresh90<0)fresh90=f.ms;if(steady90<0)steady90=f.ms;}else steady90=-1;
                if(f.ms<1000||f.target==3200){
                    String row=String.format(Locale.ROOT,"t=%.1f n=%d terrain=%d L0=%.2f currentL0=%.2f L01=%.2f coarse=%.2f rgb=%.2f geom=%.2f bins=%s",
                        f.ms,count,valid,fraction(l0,count),marked==0?-1:fraction(proof,count),fraction(l1,count),
                        fraction(broad,count),fraction(changed,16*count),fraction(geometry,count),Arrays.toString(hist));
                    if(f.ms<1000)deadline=row;
                    else System.out.printf(Locale.ROOT,"  %s later %s%n",region,row);
                }
            }
            System.out.printf(Locale.ROOT,"  %s deadline %s first50=%.1f first90=%.1f held50=%.1f held90=%.1f"
                    +" current50=%.1f current90=%.1f sustained50=%.1f sustained90=%.1f%n",
                    region,deadline,t50,t90,hold50,hold90,fresh50,fresh90,steady50,steady90);
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length<1||args.length>2)throw new IllegalArgumentException("Use run [same-pose-reference-run]");
        Path source=Path.of(args[0]),other=args.length==1?source:Path.of(args[1]);
        for(String name:CASES){
            List<Frame> series=read(source,name),reference=source.equals(other)?series:read(other,name);
            report(name,series,reference.get(reference.size()-1));
        }
    }
}
