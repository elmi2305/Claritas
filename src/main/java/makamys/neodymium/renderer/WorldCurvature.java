package makamys.neodymium.renderer;

import makamys.neodymium.config.Config;
import net.minecraft.src.AxisAlignedBB;

/** Shared scale and activation state for the native and distant terrain shaders. */
public final class WorldCurvature {
    /** Stylized Full World radius: keeps the low-altitude horizon visibly curved. */
    private static final float FULL_WORLD_RADIUS = 1_000_000f;
    private static final double RADIUS_TRANSITION_ALTITUDE = 300_000;

    private WorldCurvature() {}

    /** Returns the sphere radius at the camera, or zero when curvature cannot be used. */
    public static float radiusAtEye(double eyeY) {
        if (!Config.worldCurvature || Config.fixedFunction) return 0f;
        double altitude=Math.max(0.0,eyeY);
        // At play height the radius grows gently. From orbit, a surface
        // radius comparable to altitude puts the real horizon inside the map
        // near its center, so its square legal edges do not define the rim.
        double surface = FULL_WORLD_RADIUS + altitude
                + 4 * RADIUS_TRANSITION_ALTITUDE * (altitude / (altitude + RADIUS_TRANSITION_ALTITUDE));
        return (float)Math.max(1, eyeY + surface * (100.0 / Config.worldCurvatureStrength));
    }

    public static float surfaceRadius(float eyeRadius, double eyeY) {
        return eyeRadius > 0 ? Math.max(1, (float)(eyeRadius - eyeY)) : 0;
    }

    public static final class Position {
        public double x,y,z;
    }

    /** Conservative eye-relative bounds of the curved shader vertices of a flat box. */
    public static final class Bounds {
        public double minX, minY, minZ, maxX, maxY, maxZ;

        public void set(double x0, double y0, double z0, double x1, double y1, double z1,
                        float eyeRadius, float groundRadius) {
            double fx=Math.max(Math.abs(x0),Math.abs(x1)), fz=Math.max(Math.abs(z0),Math.abs(z1));
            double nx=Math.max(0,Math.max(x0,-x1)), nz=Math.max(0,Math.max(z0,-z1));
            double farSquared=fx*fx+fz*fz;
            double lowShell = Math.max(1, eyeRadius + y0), highShell = Math.max(1, eyeRadius + y1);
            double angleSquared=farSquared/((double)groundRadius*groundRadius);
            double lowScale,highScale;
            if (angleSquared<=.0001) {
                // Polynomial bounds for native sections close to the camera.
                lowScale=lowShell/groundRadius*(1-angleSquared/6);
                highScale=highShell/groundRadius;
                minY=y0-lowShell*angleSquared/2;
                maxY=y1;
            } else {
                double near=Math.sqrt(nx*nx+nz*nz), far=Math.sqrt(farSquared);
                double nearAngle=Math.min(near/groundRadius,Math.PI/2), farAngle=Math.min(far/groundRadius,Math.PI/2);
                // sin(angle)/distance is nonincreasing, including the
                // continuation below the hemisphere.
                lowScale=lowShell*Math.sin(farAngle)/far;
                highScale=highShell*(near>0?Math.sin(nearAngle)/near:1.0/groundRadius);
                minY=y0-lowShell*(1-Math.cos(farAngle))-Math.max(0,far-farAngle*groundRadius);
                maxY=y1-highShell*(1-Math.cos(nearAngle))-Math.max(0,near-nearAngle*groundRadius);
            }
            double margin = 0.002 + 2e-6 * (fx + fz + Math.max(Math.abs(y0), Math.abs(y1)));
            minX = Math.min(x0 * lowScale, x0 * highScale) - margin;
            maxX = Math.max(x1 * lowScale, x1 * highScale) + margin;
            minZ = Math.min(z0 * lowScale, z0 * highScale) - margin;
            maxZ = Math.max(z1 * lowScale, z1 * highScale) + margin;
            minY -= margin;
            maxY += margin;
            // The shader leaves a tiny disk about the eye unbent.
            if (nx*nx+nz*nz <= 1e-8) {
                minX = Math.min(minX, -1e-4); maxX = Math.max(maxX, 1e-4);
                minZ = Math.min(minZ, -1e-4); maxZ = Math.max(maxZ, 1e-4);
                minY = Math.min(minY, y0); maxY = Math.max(maxY, y1);
            }
        }
    }

    /** Apply the same camera-relative sphere bend used by the native and LOD vertex shaders. */
    public static void curveRelative(Position out,double x,double y,double z,float radiusAtEye,float surfaceRadius) {
        float sphereRadius=Math.max(1f,radiusAtEye+(float)y);
        double distance=Math.sqrt(x*x+z*z);
        if(radiusAtEye<=0||distance<=1.0e-4){out.x=x;out.y=y;out.z=z;return;}
        // Angle is shared by every height at this ground position. Height changes
        // only the shell radius, so vertical geometry follows the local normal.
        double angle=Math.min(distance/surfaceRadius,Math.PI*.5);
        // Continue below the hemisphere without folding the far map over itself.
        double pastHorizon=Math.max(0,distance-angle*surfaceRadius);
        double halfSine=Math.sin(angle*.5);
        double scale=sphereRadius*Math.sin(angle)/distance;
        out.x=x*scale;
        out.y=y-2*sphereRadius*halfSine*halfSine-pastHorizon;
        out.z=z*scale;
    }

    /** Bend entity bounds before frustum rejection so their tests match the rendered origin. */
    public static AxisAlignedBB curveBounds(AxisAlignedBB box,double eyeX,double eyeY,double eyeZ,Position center) {
        float radiusAtEye=radiusAtEye(eyeY);
        if(radiusAtEye<=0)return box;
        double halfX=(box.maxX-box.minX)*.5,halfY=(box.maxY-box.minY)*.5,halfZ=(box.maxZ-box.minZ)*.5;
        double extent=Math.sqrt(halfX*halfX+halfY*halfY+halfZ*halfZ)*1.05;
        curveRelative(center,(box.minX+box.maxX)*.5-eyeX,(box.minY+box.maxY)*.5-eyeY,
                (box.minZ+box.maxZ)*.5-eyeZ,radiusAtEye,surfaceRadius(radiusAtEye,eyeY));
        double x=eyeX+center.x,y=eyeY+center.y,z=eyeZ+center.z;
        return AxisAlignedBB.getAABBPool().getAABB(x-extent,y-extent,z-extent,x+extent,y+extent,z+extent);
    }
}
