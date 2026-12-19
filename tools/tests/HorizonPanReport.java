import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;

/**
 * Consecutive frames of the disposable pitch-only route. RGB registration
 * is approximate (vertical translation, central 1280x720); the wide depth
 * comparison tolerates either bracketing 8px row. This is deliberately
 * conservative, not a subpixel measurement. The return endpoints need
 * NO image registration. Per-frame ownership loss in *-pan.csv is
 * independent of this estimate.
 */
public final class HorizonPanReport {
    private static final int W=1280,H=720,GW=240,GH=135,N=GW*GH;
    record Frame(int ms,int[] rgb,int[] levels,int[] depths) {}
    private static Frame frame(Path dir,String name,ByteBuffer field,int ms)throws Exception{
        BufferedImage image=ImageIO.read(dir.resolve(name+"-"+ms+".png").toFile());
        if(image.getWidth()!=W||image.getHeight()!=H)throw new IllegalArgumentException("Expected game crop");
        int[] levels=new int[N],depths=new int[N];
        for(int i=0;i<N;i++){
            levels[i]=field.get()&255;
            field.get();field.getShort();depths[i]=field.getInt();
        }
        return new Frame(ms,image.getRGB(0,0,W,H,null,0,W),levels,depths);
    }
    private static int diff(int a,int b){
        return Math.max(Math.abs((a&255)-(b&255)),Math.max(Math.abs((a>>8&255)-(b>>8&255)),Math.abs((a>>16&255)-(b>>16&255))));
    }
    private static int alignment(Frame a,Frame b){
        int best=Integer.MAX_VALUE,offset=0;
        for(int dy=-60;dy<=60;dy++){
            int loss=0;
            for(int y=64;y<H-64;y+=11)for(int x=6;x<W-6;x+=13)
                loss+=Math.min(40,diff(a.rgb[y*W+x],b.rgb[(y+dy)*W+x]));
            if(loss<best){best=loss;offset=dy;}
        }
        return offset;
    }
    private static boolean major(int l,int d,int next,int nd){
        if(l==255||next==255)return l!=next;
        return Math.abs(nd-d)>Math.max(64,.02*Math.min(nd,d));
    }
    private static void pair(StringBuilder csv,String name,Frame a,Frame b,boolean endpoint){
        boolean moving=a.ms>=8000&&b.ms<=12000||a.ms>=14000&&b.ms<=18000;
        int shift=endpoint||!moving?0:alignment(a,b);
        int changed=0,pixels=0,count=0,lost=0,coarser=0,moved=0,sky=0,down=0,up=0;
        for(int y=Math.max(0,-shift);y<Math.min(H,H-shift);y+=2)for(int x=0;x<W;x+=2){
            if(diff(a.rgb[y*W+x],b.rgb[(y+shift)*W+x])>=32)changed++;
            pixels++;
        }
        // Fields are bottom-up. For each new ray, recover the old row.
        for(int y=0;y<GH;y++){
            double sy=y+shift/8.0;
            int lo=(int)Math.floor(sy),hi=(int)Math.ceil(sy);
            if(lo<0||hi>=GH)continue;
            for(int x=0;x<GW;x++){
                int i=lo*GW+x,j=hi*GW+x,k=y*GW+x;
                int l=a.levels[i],r=a.levels[j],n=b.levels[k];
                if(l==254||r==254||n==254)continue;
                count++;
                if(n<254&&l<254&&r<254){
                    if(n>0&&l==0&&r==0)lost++;
                    if(n>Math.max(l,r))down++;
                    if(n<Math.min(l,r))up++;
                    if(n>=Math.max(l,r)+2)coarser++;
                }
                if(n==255&&l<254&&r<254)sky++;
                if(major(l,a.depths[i],n,b.depths[k])&&major(r,a.depths[j],n,b.depths[k]))moved++;
            }
        }
        csv.append(name).append(',').append(a.ms).append(',').append(b.ms).append(',').append(endpoint?1:0);
        for(int v:new int[]{shift,count,lost,down,up,coarser,moved,sky,pixels,changed})csv.append(',').append(v);
        csv.append('\n');
    }
    public static void main(String[] args)throws Exception{
        Path dir=Path.of(args[0]);
        StringBuilder out=new StringBuilder("pose,from,to,endpoint,shift,valid,rawLost,coarsened,refined,coarser2,major,sky,pixels,rgb32\n");
        for(String name:List.of("film-pan-64","film-pan-16")){
            ByteBuffer field=ByteBuffer.wrap(Files.readAllBytes(dir.resolve(name+"-wide-field.bin")));
            Frame last=null,start=null;
            List<String> rows=Files.readAllLines(dir.resolve(name+"-pan.csv"));
            if((rows.size()-1)*N*8!=field.remaining())throw new IllegalStateException("Field/frame mismatch");
            for(int i=1;i<rows.size();i++){
                int ms=Integer.parseInt(rows.get(i).split(",")[1]);
                Frame f=frame(dir,name,field,ms);
                if(ms==8000)start=f;
                if(ms>=6800&&last!=null)pair(out,name,last,f,false);
                if(ms>=18400)pair(out,name,Objects.requireNonNull(start),f,true);
                last=f;
            }
        }
        Files.writeString(Path.of(args[1]),out);
    }
}
