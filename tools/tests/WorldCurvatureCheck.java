package makamys.neodymium.renderer;

import makamys.neodymium.config.Config;
import java.util.Random;

/** Native terrain, distant terrain and saved entities share concentric height shells. */
public final class WorldCurvatureCheck {
    public static void main(String[] args) {
        Config.worldCurvature = true;
        for (double eye : new double[]{64, 400, 20_000_000, 30_000_000}) {
            for (int strength : new int[]{25, 100, 400}) {
                Config.worldCurvatureStrength = strength;
                float cameraRadius = WorldCurvature.radiusAtEye(eye);
                float groundRadius = WorldCurvature.surfaceRadius(cameraRadius, eye);
                double angle = 0.4;
                double distance = groundRadius * angle;
                WorldCurvature.Position base = new WorldCurvature.Position();
                WorldCurvature.Position roof = new WorldCurvature.Position();
                WorldCurvature.curveRelative(base, distance, -eye, 0, cameraRadius, groundRadius);
                WorldCurvature.curveRelative(roof, distance, 256 - eye, 0, cameraRadius, groundRadius);
                assertNear(Math.hypot(base.x, base.y + cameraRadius), groundRadius);
                assertNear(roof.x - base.x, 256 * Math.sin(angle));
                assertNear(roof.y - base.y, 256 * Math.cos(angle));
                WorldCurvature.curveRelative(roof, groundRadius * Math.PI, -eye, 0, cameraRadius, groundRadius);
                if (roof.x <= 0 || roof.y >= -cameraRadius) throw new AssertionError("far terrain folded over the globe");
                checkBounds(eye,cameraRadius,groundRadius);
            }
        }
        Config.worldCurvature = false;
        assertNear(WorldCurvature.radiusAtEye(20_000_000), 0);
        System.out.println("Spherical terrain shell and height orientation passed");
    }

    private static void checkBounds(double eye,float cameraRadius,float groundRadius) {
        Random random=new Random(42);
        WorldCurvature.Bounds box=new WorldCurvature.Bounds();
        WorldCurvature.Position point=new WorldCurvature.Position();
        for(int tile=0;tile<200;tile++) {
            boolean nearby=tile%3==0;
            double spread=nearby?groundRadius*.01:60_000_000;
            int size=16<<random.nextInt(nearby?5:21);
            double x0=(random.nextDouble()-.5)*spread, z0=(random.nextDouble()-.5)*spread;
            double y0=-eye-random.nextDouble()*size, y1=320-eye;
            box.set(x0,y0,z0,x0+size,y1,z0+size,cameraRadius,groundRadius);
            for(int i=0;i<200;i++) {
                WorldCurvature.curveRelative(point,x0+random.nextDouble()*size,y0+random.nextDouble()*(y1-y0),
                        z0+random.nextDouble()*size,cameraRadius,groundRadius);
                if(point.x<box.minX||point.x>box.maxX||point.y<box.minY||point.y>box.maxY||point.z<box.minZ||point.z>box.maxZ)
                    throw new AssertionError("curved vertex escaped its culling bounds");
            }
        }
    }

    private static void assertNear(double actual, double expected) {
        if (Math.abs(actual - expected) > 0.001) {
            throw new AssertionError(actual + " != " + expected);
        }
    }
}
