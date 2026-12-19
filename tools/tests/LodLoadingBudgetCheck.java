package makamys.neodymium.lod;

import makamys.neodymium.config.Config;
import makamys.neodymium.renderer.GpuMemoryLedger;

/** Debug acceleration must be explicit and restore ordinary budgets/worker counts on exit. */
public class LodLoadingBudgetCheck {
    public static void main(String[] args){
        Config.lodLoadingSpeed=1;Config.lodThreads=1;LodLoading.applyWorkers();
        if(LodGenerator.workerCount()!=1||LodLoading.frameBudget(4_500_000)!=4_500_000)throw new AssertionError("Balanced settings changed");
        if(LodLoading.boostZoom(2,16,0))throw new AssertionError("Balanced enabled zoom boost");
        for(int speed:new int[]{LodLoading.ZOOM_BURST,LodLoading.ZOOM_PRIORITY}){
            Config.lodLoadingSpeed=speed;
            if(!LodLoading.boostZoom(2,16,0)||LodLoading.boostZoom(2,8,0)||LodLoading.boostZoom(2,16,2049)
                    ||LodLoading.boostZoom(4,64,0)!=(speed==LodLoading.ZOOM_PRIORITY)
                    ||LodLoading.frameBudget(4_500_000)!=4_500_000)throw new AssertionError("Zoom loading policy");
            LodLoading.setTurbo(true);
            if(LodLoading.boostZoom(2,16,0))throw new AssertionError("Overlapping boosts");
            LodLoading.setTurbo(false);
        }
        Config.lodLoadingSpeed=0;long smooth=LodLoading.frameBudget(4_500_000);
        Config.lodLoadingSpeed=2;long fast=LodLoading.frameBudget(4_500_000);
        if(smooth!=2_250_000||fast!=9_000_000)throw new AssertionError("Loading choices do not control real frame admission");
        Config.lodGpuWork=2;
        if(LodGpuNoise.batchColumns()!=512||LodGenerator.workerCount()!=1)throw new AssertionError("High GPU should leave CPU workers unchanged");
        Config.lodGpuWork=0;
        LodLoading.setTurbo(true);
        if(LodGpuNoise.batchColumns()!=0||LodGpuNoise.available())throw new AssertionError("Speedup exceeded the CPU-only policy");
        LodLoading.setTurbo(false);
        Config.lodGpuWork=1;
        for(int count:new int[]{8,1,6,2,1}){
            Config.lodThreads=count;LodLoading.applyWorkers();
            if(LodGenerator.workerCount()!=count)throw new AssertionError("Worker setting not applied");
            LodLoading.setTurbo(true);LodLoading.setTurbo(true);
            if(LodGenerator.workerCount()<count||LodLoading.frameBudget(4_500_000)!=66_666_666||LodLoading.nativeBudget()!=20_000_000)throw new AssertionError("Turbo did not accelerate loading");
            if(LodGpuNoise.batchColumns()!=512)throw new AssertionError("Balanced GPU did not increase its batch size during speedup");
            LodLoading.setTurbo(false);
            if(LodGenerator.workerCount()!=count||LodLoading.frameBudget(4_500_000)!=fast||LodLoading.nativeBudget()!=750_000)throw new AssertionError("Turbo leaked into normal mode");
            if(LodGpuNoise.batchColumns()!=128)throw new AssertionError("Normal GPU batch size was not restored");
        }
        GpuMemoryLedger.configure(128);
        if(!GpuMemoryLedger.reserve(GpuMemoryLedger.Kind.LOD_COMPUTE,64L<<20))throw new AssertionError("Allocation refused before lower budget");
        GpuMemoryLedger.configure(64);
        if(GpuMemoryLedger.reserve(GpuMemoryLedger.Kind.LOD_COMPUTE,1)||GpuMemoryLedger.availableBytes()!=0)throw new AssertionError("Lower limit did not constrain new allocations");
        GpuMemoryLedger.change(GpuMemoryLedger.Kind.LOD_COMPUTE,-(64L<<20));GpuMemoryLedger.configure(128);
        if(GpuMemoryLedger.availableBytes()!=(128L<<20))throw new AssertionError("Budget did not recover after retirement");
        System.out.println("PASS: smooth/balanced/fast affect admission; repeated turbo and worker changes restore normal budgets; lowering terrain budget defers allocations until storage retires");
    }
}
