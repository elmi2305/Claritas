import java.nio.*;
import java.nio.file.*;
import java.util.*;

/** Offline address-only diagnostic. No height, mesh, color, material or terrain
 * sample goes to the trial. Uses a later still-pending observation, NOT a
 * settled reference. A successful trial is not a live prediction result. */
public final class HorizonAddressSurvey {
    static final int N=240*135;
    record View(double cos,double sin,double fx,double fz,double px,double py) {
        View(double yaw,double pitch,double scale){
            this(Math.cos(Math.toRadians(pitch)),Math.sin(Math.toRadians(pitch)),
                 -Math.sin(Math.toRadians(yaw)),Math.cos(Math.toRadians(yaw)),scale*9/16,scale);
        }
    }
    record Key(int l,int x,int z){}
    static Key project(int i,int r,int l,View v){
        double a=(4*(i%240)+2.5-480)/(960*v.px),b=(4*(i/240)+2.5-270)/(540*v.py);
        double f=v.cos+b*v.sin;
        double x=v.fx*f-v.fz*a,z=v.fz*f+v.fx*a,m=r/Math.hypot(x,z);
        return new Key(l,(int)Math.floor(240.5+m*x)>>(l+4),(int)Math.floor(328.5+m*z)>>(l+4));
    }

    static void survey(Path dir,Path out,String name,double pitch,double yaw,int lens)throws Exception{
        View v=new View(yaw,pitch,.5657728972*lens);
        String prefix="film-"+name+"-";
        ByteBuffer b=ByteBuffer.wrap(Files.readAllBytes(dir.resolve(prefix+"field.bin")));
        b.position(b.limit()-8*N);
        Map<Key,Integer> scores=new HashMap<>();
        for(int i=0;i<N;i++){
            int level=b.get()&255;
            b.get();b.getShort();int r=b.getInt();
            if(level>=254||r<384)continue;
            Key k=project(i,r,level,v);
            scores.merge(k,1,Integer::sum);
        }
        var keys=new ArrayList<>(scores.keySet());
        keys.sort(Comparator.comparingDouble((Key k)->-scores.get(k)/(double)(1<<Math.min(k.l,4)))
                .thenComparingInt(Key::l).thenComparingInt(Key::x).thenComparingInt(Key::z));
        int slots=0,hits=0;
        int[] count=new int[12],admitted=new int[12];
        List<String> rows=new ArrayList<>();
        for(Key k:keys){
            int cost=1<<(2*Math.min(k.l,4));
            ++count[Math.min(11,k.l)];
            if(k.l>8||slots+cost>26000||rows.size()>=896)continue;
            ++admitted[k.l];slots+=cost;hits+=scores.get(k);
            rows.add(k.l+","+k.x+","+k.z);
        }
        System.out.println(name+" tiles="+rows.size()+" nominalSlots="+slots+" hits="+hits+
                " available="+Arrays.toString(count)+" planned="+Arrays.toString(admitted));
        Files.write(out.resolve("film-"+name+".csv"),rows);
    }
    public static void main(String[] args)throws Exception{
        Path in=Path.of(args[0]),out=Path.of(args[1]);double pitch=Double.parseDouble(args[2]);
        Files.createDirectories(out);
        survey(in,out,"oblique-64",pitch,-178.659808,64);
        survey(in,out,"turn-64",pitch,1.340192,64);
        survey(in,out,"fresh-16",pitch,-78.659808,16);
    }
}
