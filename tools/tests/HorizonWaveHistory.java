import java.nio.*;
import java.nio.file.*;
import java.util.*;
/** Replay first-hit LOD ownership after full magnification, with an invariant
 * range mask from one late reference. This is sampled, not pixel proof. */
public final class HorizonWaveHistory {
    static final int W=240,H=135,N=W*H;
    static ByteBuffer field(Path dir,String name)throws Exception {
        return ByteBuffer.wrap(Files.readAllBytes(dir.resolve(name+"-wide-field.bin")));
    }
    static void analyze(Path src,Path ref,String pose,StringBuilder out)throws Exception {
        String name="film-"+pose;
        ByteBuffer a=field(src,name),b=field(ref,pose.equals("return-64")?"film-oblique-64":name);
        if(b.capacity()<N*8||b.capacity()%(N*8)!=0)throw new IllegalArgumentException("Bad reference size");
        int[] dist=new int[N];
        for(int i=0;i<N;i++)dist[i]=b.getInt(b.capacity()-8*N+i*8+4);
        int[] sorted=Arrays.stream(dist).filter(d->d>0).sorted().toArray();
        if(sorted.length==0)throw new IllegalArgumentException("No valid reference");
        int lo=sorted[sorted.length/4],hi=sorted[3*sorted.length/4];
        var lines=Files.readAllLines(src.resolve(name+"-timeline.csv"));
        if((lines.size()-1)*N*8!=a.capacity())throw new IllegalArgumentException("Mismatched field");
        boolean full=false;
        for(int idx=1;idx<lines.size();idx++){
            String[] line=lines.get(idx).split(",");
            if(idx==1&&line[0].equals("950")){
                int lens=pose.endsWith("-16")?16:64;
                if(Double.parseDouble(line[3])!=lens)throw new IllegalArgumentException("Deadline before full lens");
                full=true;
            }
            full|=line[0].equals("-1");
            if(!full)continue;
            int[][] bins=new int[9][9];
            for(int i=0;i<N;i++){
                int pos=((idx-1)*N+i)*8,l=a.get(pos)&255,flag=a.get(pos+1)&255,d=a.getInt(pos+4);
                int range=dist[i]==0?-1:dist[i]<=lo?0:dist[i]<hi?1:2;
                for(int k=0;k<9;k++){
                    boolean use=k<3?k==range:k<6?range==0&&i%W/80==k-3:k==6?i/W<45:k==7?i/W<18:true;
                    if(!use)continue;
                    int[] t=bins[k];t[0]++;
                    if(l==254){t[6]++;continue;}
                    if(l==255&&dist[i]>0)t[7]++;
                    if(l!=255&&dist[i]==0)t[8]++;
                    if(l==0){t[1]++;if((flag&4)!=0)t[2]++;}
                    if(l<=1)t[3]++;
                    if(l>=4&&l<254)t[4]++;
                    if((d==0)!=(dist[i]==0)||Math.abs(d-dist[i])>Math.max(64,.02*Math.min(d,dist[i])))t[5]++;
                }
            }
            out.append(pose).append(',').append(line[0]).append(',').append(line[1]);
            for(int[] t:bins)for(int n:t)out.append(',').append(n);
            out.append('\n');
        }
    }
    public static void main(String[] args)throws Exception{
        StringBuilder out=new StringBuilder("pose,targetMs,displayUs");
        for(String band:"near,mid,far,nearL,nearM,nearR,bottom,foot,all".split(","))
            for(String metric:"n,raw,fresh,fine,coarse,range,unknown,skyOpen,skyFilled".split(","))out.append(',').append(band).append('_').append(metric);
        out.append('\n');
        for(String pose:"oblique-64,turn-64,return-64,fresh-16".split(","))
            analyze(Path.of(args[0]),Path.of(args[1]),pose,out);
        Files.writeString(Path.of(args[2]),out);
    }
}