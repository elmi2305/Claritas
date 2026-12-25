package makamys.neodymium.lod;

/** A single zoom tier controls the ring for every heading. */
public final class LodZoomViewTiersCheck {
    public static void main(String[] args) {
        for(double optical:new double[]{1,1.05,2,3,4.75,16,256})
            for(int tier=2;tier<=256;tier*=2)
                if(LodZoomViewTiers.refinement(optical,LodZoomViewTiers.target(optical,false),tier)!=Math.max(1,optical/tier))
                    throw new AssertionError("Ordinary zoom detail changed");
        for(double optical:new double[]{2,4,16,32,256}){
            double target=LodZoomViewTiers.target(optical,true);
            if(target!=optical/2||LodZoomViewTiers.refinement(optical,target,256)!=2)
                throw new AssertionError("Experimental terrain target did not grow with the lens");
        }
        if(LodZoomViewTiers.target(1,true)!=1)throw new AssertionError("Unzoomed detail was reduced");
        System.out.println("PASS: global zoom tiers and half-detail lens through 256x");
    }
}
