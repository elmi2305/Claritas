import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/** Summarize the matched disposable profile only. CPU time is taken from
 * per-thread counters, not inferred from sparse job wall-clock latency. */
public final class HorizonAimReport {
    private static final String[] CASES={"primary-64","oblique-64","fresh-16","return-64"};
    private record Row(Map<String,Long> values){
        long get(String name){return values.get(name);}
    }
    private static List<Row> read(Path path)throws Exception{
        List<String> data=Files.readAllLines(path);
        String[] keys=data.get(0).split(",");
        List<Row> rows=new ArrayList<>();
        for(String line:data.subList(1,data.size())){
            String[] fields=line.split(",");
            if(fields.length!=keys.length)throw new IllegalArgumentException("Truncated trace: "+path);
            Map<String,Long> values=new HashMap<>();
            for(int i=0;i<keys.length;i++)values.put(keys[i],Long.parseLong(fields[i]));
            rows.add(new Row(values));
        }
        return rows;
    }
    private static void delays(List<Row> rows,String pairs){
        for(String pair:pairs.split(" ")){
            String[] keys=pair.split("-");
            long[] us=rows.stream().filter(r->r.get(keys[1])>0&&r.get(keys[0])>=r.get(keys[1]))
                    .mapToLong(r->r.get(keys[0])-r.get(keys[1])).sorted().toArray();
            if(us.length==0)continue;
            System.out.printf(Locale.ROOT," %s=%.2f/%.2f(%d)",pair,us[(us.length-1)/2]/1e3,us[(int)Math.ceil(.95*us.length)-1]/1e3,us.length);
        }
        System.out.println();
    }
    private static void cpu(Row start,Row end){
        long elapsed=end.get("time")-start.get("time");
        if(elapsed<=0)return;
        System.out.printf(Locale.ROOT," CPU %.0f..%.0fms (logical cores):",start.get("time")/1e3,end.get("time")/1e3);
        for(String role:List.of("render","density","mesh","io","server")){
            long delta=end.get(role)-start.get(role);
            if(delta>=0)System.out.printf(Locale.ROOT," %s=%.2f",role,(double)delta/elapsed);
        }
        System.out.println(" densityThreads="+end.get("densityCount")+" meshThreads="+end.get("meshCount"));
    }
    private static void summarize(Path root,String name)throws Exception{
        String prefix="profile-"+name+"-";
        long press=Long.parseLong(Files.readString(root.resolve(prefix+"press.txt")).trim());
        List<Row> tiles=read(root.resolve(prefix+"tiles.csv")),jobs=read(root.resolve(prefix+"jobs.csv"));
        List<Row> cpu=read(root.resolve(prefix+"cpu.csv"));
        System.out.printf(Locale.ROOT,"%s press=%.2fms tiles=%d sampleRows=%d diskHits=%d%n",name,press/1e3,tiles.size(),jobs.size(),
                jobs.stream().filter(r->r.get("saved")!=0).count());
        if(cpu.size()>=3){
            Row mid=cpu.stream().filter(r->r.get("time")>=press).findFirst().orElseThrow();
            Row end=cpu.stream().filter(r->r.get("time")>=press+950000).findFirst().orElseThrow();
            cpu(cpu.get(1),mid);cpu(mid,end);
        }
        System.out.println(" p50/p95 ms (count), missing/reversed stage pairs excluded:");
        delays(jobs,"io-issue read-io dispatch-read worker-dispatch gpu-worker callback-gpu finish-callback produced-finish applied-produced done-applied done-issue");
        // Never treat an already resident mesh (uploaded at plan creation)
        // as a fresh upload, or a later refresh as its first build.
        List<Row> cold=tiles.stream().filter(r->r.get("uploaded")!=r.get("plan")).collect(Collectors.toList());
        delays(cold,"first-plan complete-plan scheduled-complete buildStart-scheduled buildEnd-buildStart uploaded-buildEnd published-uploaded");
        for(Row f:read(root.resolve(prefix+"depth.csv"))){
            long terrain=f.get("total")-f.get("empty"),coarse=terrain-f.get("unknown");
            for(int i=0;i<5;i++)coarse-=f.get("L"+i);
            System.out.printf(Locale.ROOT," depth %.1fms: coarse>=32 blocks %d/%d (%.2f%%), planned=%d, unknown=%d, read+attribute=%.2fms%n",
                    (f.get("time")-press)/1e3,coarse,terrain,100d*coarse/Math.max(1,terrain),f.get("aimed"),f.get("unknown"),f.get("elapsed")/1e3);
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=1)throw new IllegalArgumentException("Expected a HorizonAimProfile run directory");
        for(String name:CASES)summarize(Path.of(args[0]),name);
    }
}
