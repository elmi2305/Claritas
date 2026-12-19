import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;

/**
 * Full-width, same-pose, first LOD hit on an 8px grid. Coordinates are
 * bottom-up. "Near" means closest terrain quartile in the fixed reference,
 * not the bottom of the screen. Keep current-one-block separate from
 * changes relative to a late observation (which is not guaranteed final).
 */
public final class HorizonWideReport {
    static final int W=240,H=135,N=W*H;
    record Frame(int[] level,boolean[] fresh,int[] range,int[] color,boolean[] water){
        static Frame read(Path dir,String name,List<String> time,int index)throws Exception{
            String prefix=name+"-";
            byte[] bytes=Files.readAllBytes(dir.resolve(prefix+"wide-field.bin"));
            if(bytes.length!=time.size()*N*8)throw new IllegalArgumentException("Inconsistent field");
            if(index<0)index=time.size()-1;
            int ms=Integer.parseInt(time.get(index).split(",")[0]);
            String suffix=ms<0?"full":""+ms;
            BufferedImage image=ImageIO.read(dir.resolve(prefix+suffix+"-wide.png").toFile());
            Frame f=new Frame(new int[N],new boolean[N],new int[N],new int[N],new boolean[N]);
            ByteBuffer b=ByteBuffer.wrap(bytes);b.position(N*8*index);
            for(int i=0;i<N;i++){
                f.level[i]=b.get()&255;int flags=b.get()&255;
                f.fresh[i]=(flags&4)!=0;f.water[i]=(flags&2)!=0;
                b.getShort();f.range[i]=b.getInt();
                f.color[i]=image.getRGB(8*(i%W)+4,1079-8*(i/W)-4);
            }
            return f;
        }
    }
    static final class Counts {
        int n,terrain,l0,fresh,fine,coarse,color,moved,shore,sky,unknown,jumps,maxRun;
        void add(Frame f,Frame r,int i,int run){
            int l=f.level[i],a=f.range[i],b=r.range[i],rc=r.level[i];
            n++;
            if(l==254||rc==254){unknown++;return;}
            if(l<254)terrain++;
            if(l==0)l0++;
            if(l==0&&f.fresh[i])fresh++;
            if(l<=1)fine++;
            if(l>=4&&l<254)coarse++;
            if(l==255^rc==255)sky++;
            int c=f.color[i],d=r.color[i];
            if(Math.max(Math.abs((c&255)-(d&255)),Math.max(Math.abs((c>>8&255)-(d>>8&255)),
                     Math.abs((c>>16&255)-(d>>16&255))))>=32)color++;
            if((l==255^rc==255)||Math.abs(a-b)>Math.max(64,.02*Math.min(a,b)))moved++;
            if(l<254&&rc<254&&f.water[i]!=r.water[i])shore++;
            if(run>0)jumps++;
            maxRun=Math.max(maxRun,run);
        }
        String fmt(){
            return String.format(Locale.ROOT,"%d,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%d,%d,%d,%d",
                n,100.*l0/n,100.*fresh/n,100.*fine/n,100.*coarse/n,100.*color/n,100.*moved/n,
                100.*shore/n,sky,unknown,jumps,maxRun);
        }
    }
    static List<String> times(Path dir,String name)throws Exception{
        var all=Files.readAllLines(dir.resolve(name+"-timeline.csv"));
        return all.subList(1,all.size());
    }
    static void compare(Path in,Path base,String name,StringBuilder out)throws Exception{
        String refName=name.equals("film-return-64")?"film-oblique-64":name;
        var times=times(in,name);
        Frame r=Frame.read(base,refName,times(base,refName),-1);
        int[] sorted=Arrays.stream(r.range).filter(x->x>0).sorted().toArray();
        int near=sorted[sorted.length/4],far=sorted[3*sorted.length/4];
        for(int index:new java.util.LinkedHashSet<>(List.of(5,7,11,15,17,times.size()-1))){
            if(index>=times.size())continue;
            Frame f=Frame.read(in,name,times,index);
            Counts[] a=new Counts[16];Arrays.setAll(a,k->new Counts());
            int[] consecutive=new int[W];
            for(int i=0;i<N;i++){
                int x=i%W,y=i/W,strip=x/80;
                boolean jump=x!=0&&f.level[i]<254&&f.level[i-1]<254&&Math.abs(f.level[i]-f.level[i-1])>=3;
                int run=consecutive[x]=jump?consecutive[x]+1:0;
                a[0].add(f,r,i,run);a[1+strip].add(f,r,i,run);
                if(r.range[i]>0&&r.range[i]<=near){a[4].add(f,r,i,run);a[5+strip].add(f,r,i,run);}
                if(y<45){a[8].add(f,r,i,run);a[9+strip].add(f,r,i,run);}
                if(r.range[i]>=far)a[12].add(f,r,i,run);
                if(x<20||x>=220)a[13].add(f,r,i,run);
                if(r.range[i]>near&&r.range[i]<far)a[14].add(f,r,i,run);
                if(y<18)a[15].add(f,r,i,run);
            }
            String[] tag=times.get(index).split(",");
            String[] title={"all","left","middle","right","near","nearL","nearM","nearR","bottom","bottomL","bottomM","bottomR","far","sides","midrange","foot"};
            for(int i=0;i<a.length;i++)out.append(name+","+tag[0]+","+tag[1]+","+near+","+far+","+title[i]+","+a[i].fmt()+"\n");
        }
    }
    public static void main(String[] args)throws Exception{
        var out=new StringBuilder("pose,target,displayUs,near,far,band,n,L0,freshL0,L01,L4plus,color32,range,water,sky,unknown,jumps,longest\n");
        for(String name:List.of("film-oblique-64","film-turn-64","film-return-64","film-fresh-16"))
            compare(Path.of(args[0]),Path.of(args[1]),name,out);
        Files.writeString(Path.of(args[2]),out);
    }
}
