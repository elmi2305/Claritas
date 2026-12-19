import java.nio.*;
import java.nio.file.*;
import java.util.*;

/**
 * Negative screen only. A sampled obstruction is never an occlusion proof!
 * Ask how many planned tiles waiting for their first mesh could possibly fit
 * behind the current front made of fresh one-block terrain. No game hooks.
 * This deliberately overcredits all current dry L0 samples as opaque, even
 * foliage. An accepted rectangle would still need a full resolution proof,
 * authoritative geometry provenance, stable generation + native ownership.
 */
public final class HorizonRidgeOpportunity {
    static final int W=240,H=135,N=W*H;
    // Fixed RC7 Y175 validation fixture ONLY; nominal eye and measured
    // vertical projection scale. Repeat the negative test with other poses
    // rather than treating static capture calibration as a culling oracle.
    static final double EYE=175.12,GROUND=1_000_000+EYE+1_200_000*EYE/(EYE+300_000);
    record Tile(int level,int x,int z,long plan,long complete,long uploaded){}
    record Rect(int x0,int y0,int x1,int y1,double nearest){}
    record View(double cos,double sin,double fx,double fz,double px,double py) {
        View(double yaw,double pitch,double scale){
            this(Math.cos(Math.toRadians(pitch)),Math.sin(Math.toRadians(pitch)),
                 -Math.sin(Math.toRadians(yaw)),Math.cos(Math.toRadians(yaw)),scale*9/16,scale);
        }
        Rect box(Tile t){
            double size=16<<t.level;
            // Full possible terrain range, not a guessed maximum from an
            // over-simplified parent. Match the curved world's shell bounds.
            double x0=t.x*size-240.5-1,x1=x0+size+2,z0=t.z*size-328.5-1,z1=z0+size+2;
            double near=Math.hypot(Math.max(0,Math.max(x0,-x1)),Math.max(0,Math.max(z0,-z1)));
            double far=Math.hypot(Math.max(Math.abs(x0),Math.abs(x1)),Math.max(Math.abs(z0),Math.abs(z1)));
            if(near<1||far>1_000_000)return null;
            double low=GROUND-1,high=GROUND+321,lo=low*Math.sin(far/GROUND)/far,hi=high*Math.sin(near/GROUND)/near;
            double y0=low*Math.cos(far/GROUND)-GROUND-EYE-1,y1=high*Math.cos(near/GROUND)-GROUND-EYE+1;
            x0=Math.min(x0*lo,x0*hi)-1;x1=Math.max(x1*lo,x1*hi)+1;
            z0=Math.min(z0*lo,z0*hi)-1;z1=Math.max(z1*lo,z1*hi)+1;
            double a=1e9,b=1e9,c=-1e9,d=-1e9;
            for(int k=0;k<8;k++){
                double x=(k&1)==0?x0:x1,y=(k&2)==0?y0:y1,z=(k&4)==0?z0:z1;
                double h=fx*x+fz*z,q=cos*h-sin*y;
                if(q<1)return null;
                double u=(-fz*x+fx*z)*px/q,v=(h*sin+y*cos)*py/q;
                a=Math.min(a,u);b=Math.min(b,v);c=Math.max(c,u);d=Math.max(d,v);
            }
            if(a>=.5||b>=.5||c<=-.5||d<=-.5)return null;
            return new Rect(Math.max(0,(int)Math.floor((a+.5)*W)),Math.max(0,(int)Math.floor((b+.5)*H)),
                Math.min(W,(int)Math.ceil((c+.5)*W)),Math.min(H,(int)Math.ceil((d+.5)*H)),near);
        }
    }
    static boolean passes(Rect r,int[] field){
        for(int y=r.y0;y<r.y1;y++)for(int x=r.x0;x<r.x1;x++){
            int d=field[y*W+x];
            if(d==0||d+2>=r.nearest)return false;
        }
        return true;
    }
    static void replay(Path root,String scene,double pitch,int offset)throws Exception{
        String key=scene+"-";
        List<Tile> jobs=new ArrayList<>();
        for(String line:Files.readAllLines(root.resolve(key+"tiles.csv"))){
            if(line.startsWith("rank,"))continue;
            long[] v=Arrays.stream(line.split(",")).mapToLong(Long::parseLong).toArray();
            jobs.add(new Tile((int)v[1],(int)v[2],(int)v[3],v[5],v[10],v[14]));
        }
        List<String> timeline=Files.readAllLines(root.resolve(key+"timeline.csv"));
        List<String> depth=Files.readAllLines(root.resolve(key+"depth.csv"));
        ByteBuffer fields=ByteBuffer.wrap(Files.readAllBytes(root.resolve(key+"field.bin")));
        if(fields.remaining()!=N*8*(timeline.size()-1)||depth.size()!=timeline.size())throw new IllegalStateException("capture length");
        int[] front=new int[N];
        int tested=0,hits=0,full=0,partial=0,open=0,subOpen=0,never=0,subNever=0;
        int firstLens=0;
        System.out.println(scene+" tiles="+jobs.size());
        for(int i=1;i<timeline.size();i++){
            String[] row=timeline.get(i).split(",");
            int target=Integer.parseInt(row[0]);
            if(target==-1)++firstLens;
            if(target>950 || Long.parseLong(row[1])>=1_000_000)break;
            long now=Long.parseLong(depth.get(i).split(",")[0]);
            int occ=0;
            for(int n=0;n<N;n++){
                int level=fields.get()&255,bits=fields.get()&255;
                fields.getShort();int range=fields.getInt();
                if(level<254&&(bits&8)==0)throw new IllegalArgumentException("requires RC7 freshness metadata");
                front[n]=level==0&&(bits&14)==12?range:0;
                if(front[n]!=0)++occ;
            }
            View view=new View(-128.659808+offset,pitch,.5657728972*Double.parseDouble(row[3]));
            int in=0,candidates=0,late=0,mesh=0,parts=0,covered=0;
            for(Tile t:jobs){
                if(t.plan>now)continue;
                Rect r=view.box(t);
                if(r==null)continue;
                ++in;
                boolean p=passes(r,front);
                if(p)++candidates;
                if(t.uploaded!=0&&t.uploaded<=now)continue;
                ++late;
                if(p)++mesh;
                boolean incomplete=t.complete==0||t.complete>now;
                if(incomplete){++open;if(p)++never;}
                // Credit a possible deferral even for the projected source
                // cell alone. The real renderer uses an all-or-nothing mesh;
                // many such cells would still be dependencies of visible work.
                int k=Math.min(t.level,4),g=1<<k;
                for(int dz=0;dz<g;dz++)for(int dx=0;dx<g;dx++){
                    Rect sub=view.box(new Tile(t.level-k,t.x*g+dx,t.z*g+dz,0,0,0));
                    if(sub==null)continue;
                    ++parts;
                    boolean hidden=passes(sub,front);
                    if(hidden)++covered;
                    if(incomplete){++subOpen;if(hidden)++subNever;}
                }
            }
            tested+=late;hits+=mesh;full+=parts;partial+=covered;
            if(target==950)System.out.printf(Locale.ROOT,"deadline front=%d projected=%d possible=%d preUpload=%d/%d cells=%d/%d%n",
                occ,in,candidates,mesh,late,covered,parts);
        }
        if(firstLens!=1)throw new IllegalStateException("No pre-second full lens");
        System.out.printf(Locale.ROOT,"before1s tileChecks=%d/%d cellChecks=%d/%d incompleteTiles=%d/%d incompleteCells=%d/%d%n",
                hits,tested,partial,full,never,open,subNever,subOpen);
    }
    static void selfTest(){
        int[] field=new int[N];
        Rect r=new Rect(100,40,130,110,1000);
        Arrays.fill(field,900);
        if(!passes(r,field))throw new AssertionError("continuous nearer depth");
        for(int v:new int[]{0,998,999,1000,1001}){
            field[W*100+101]=v;
            if(passes(r,field))throw new AssertionError("gap / too close / behind");
        }
    }
    public static void main(String[] args)throws Exception{
        selfTest();
        if(args.length!=2)throw new IllegalArgumentException("Use RC7 image folder and pitch (0.25 or 2.25)");
        Path root=Path.of(args[0]);double pitch=Double.parseDouble(args[1]);
        if(pitch!=.25&&pitch!=2.25)throw new IllegalArgumentException("only the documented Y175 camera");
        replay(root,"film-oblique-64",pitch,-50);
        replay(root,"film-turn-64",pitch,130);
        replay(root,"film-return-64",pitch,-50);
        replay(root,"film-fresh-16",pitch,50);
    }
}
