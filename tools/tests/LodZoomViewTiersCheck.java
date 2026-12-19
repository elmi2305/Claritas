package makamys.neodymium.lod;

import java.nio.FloatBuffer;

/** Distinct zoom directions start useful detail sooner and return to their previous tier. */
public final class LodZoomViewTiersCheck {
    private static void face(LodView view, double degrees, double zoom) {
        double yaw = Math.toRadians(degrees);
        FloatBuffer model = FloatBuffer.allocate(16), projection = FloatBuffer.allocate(16);
        model.put(0, (float) Math.cos(yaw)).put(8, (float) Math.sin(yaw));
        model.put(2, (float) -Math.sin(yaw)).put(10, (float) Math.cos(yaw));
        model.put(5, 1).put(15, 1);
        projection.put(0, (float) (.8 * zoom)).put(5, (float) (1.42 * zoom));
        view.update(model, projection, 1920, 1080, zoom);
    }

    private static void expect(LodZoomViewTiers tiers, LodView view, int previous, int next) {
        if (!tiers.update(view, previous) || tiers.resumedTier() != next) {
            throw new AssertionError("Expected a direction change to tier " + next);
        }
    }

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
        LodView view = new LodView();
        LodZoomViewTiers tiers = new LodZoomViewTiers();
        face(view, 0, 16);
        if (tiers.update(view, 2)) throw new AssertionError("Initial view must start normally");
        face(view, 1, 16);
        if (tiers.update(view, 16)) throw new AssertionError("Small pan restarted useful detail");
        face(view, 30, 16);
        expect(tiers, view, 16, 2);
        face(view, 90, 16);
        expect(tiers, view, 4, 2);
        face(view, 180, 16);
        expect(tiers, view, 2, 2);
        face(view, 30, 16);
        expect(tiers, view, 2, 4);
        face(view, 0, 16);
        expect(tiers, view, 8, 16);
        tiers.clear();
        for (int step = 0; step <= 600; ++step) {
            face(view, step * .05, 256);
            if (tiers.update(view, 256)) throw new AssertionError("Continuous pan lost its tier at step " + step);
        }
        face(view, 90, 256);
        expect(tiers, view, 256, 2);
        face(view, 30, 256);
        expect(tiers, view, 2, 256);
        tiers.clear();
        face(view, 0, 256);
        tiers.update(view, 2);
        face(view, .25, 256);
        expect(tiers, view, 32, 2);
        face(view, 30, 16);
        expect(tiers, view, 2, 2);
        System.out.println("PASS: pan does not reset, unseen turns restart, cached turns resume, and the lens scales through 256×");
    }
}
