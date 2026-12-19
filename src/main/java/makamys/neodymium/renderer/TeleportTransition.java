package makamys.neodymium.renderer;

import makamys.neodymium.lod.LodManager;
import net.minecraft.src.EntityClientPlayerMP;
import net.minecraft.src.MathHelper;
import net.minecraft.src.Minecraft;
import net.minecraft.src.WorldClient;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL20.*;

/** Client-side presentation of a discontinuous server position change. */
public final class TeleportTransition {
    private static final long MAX_COVER_NANOS = 15_000_000_000L;
    private static WorldClient world;
    private static long startedAt, readySince, fadeStart;
    private static int framesCovered;

    private TeleportTransition() {}

    public static void begin(Minecraft mc, EntityClientPlayerMP player) {
        // BTW unloads each entity still listed in a departing chunk by calling
        // WorldClient.removeEntity (setDead, even for the local player). The
        // position packet precedes those unloads, but an entity tick need not.
        int cx=MathHelper.floor_double(player.posX/16),cz=MathHelper.floor_double(player.posZ/16);
        if(player.addedToChunk && (cx!=player.chunkCoordX||cz!=player.chunkCoordZ)){
            mc.theWorld.getChunkFromChunkCoords(player.chunkCoordX,player.chunkCoordZ).removeEntity(player);
            player.addedToChunk=false; // The next entity tick attaches the new chunk.
        }
        // setPositionAndRotation updates prevPos but the world renderer also
        // reads lastTickPos. Snap both histories on the actual position packet.
        player.lastTickPosX = player.posX;
        player.lastTickPosY = player.posY;
        player.lastTickPosZ = player.posZ;
        world = mc.theWorld;
        startedAt = System.nanoTime();
        readySince = fadeStart = 0;
        framesCovered = 0;
    }

    public static boolean active() {
        return world != null && world == Minecraft.getMinecraft().theWorld;
    }

    public static void reset() {
        world = null;
        startedAt = readySince = fadeStart = 0;
    }

    public static boolean skipDepartedChunk(int x, int z) {
        if (!active() || fadeStart != 0) return false;
        EntityClientPlayerMP player = Minecraft.getMinecraft().thePlayer;
        return player != null && Math.max(Math.abs(x - MathHelper.floor_double(player.posX / 16)),
                Math.abs(z - MathHelper.floor_double(player.posZ / 16))) > 64;
    }

    public static void draw(Minecraft mc) {
        if (world == null) return;
        if (world != mc.theWorld || mc.thePlayer == null) {
            world = null;
            return;
        }
        long now = System.nanoTime();
        if (fadeStart == 0) {
            int cx = MathHelper.floor_double(mc.thePlayer.posX / 16);
            int cz = MathHelper.floor_double(mc.thePlayer.posZ / 16);
            if ((!world.getChunkFromChunkCoords(cx, cz).isEmpty() && LodManager.landingFrameReady())
                    || LodManager.orbitalLandingDrawn(mc)) {
                if (readySince == 0) readySince = now;
                if (now - readySince >= 250_000_000L && framesCovered >= 2) fadeStart = now;
            } else if (startedAt != 0 && now - startedAt >= MAX_COVER_NANOS && framesCovered >= 2) {
                fadeStart = now;
            } else {
                readySince = 0;
            }
        }
        float opacity = fadeStart == 0 ? 1 : 1 - (now - fadeStart) / 350_000_000f;
        if (opacity <= 0) {
            world = null;
            return;
        }
        ++framesCovered;
        drawCover(opacity);
    }

    private static void drawCover(float opacity) {
        glPushAttrib(GL_ENABLE_BIT | GL_COLOR_BUFFER_BIT | GL_CURRENT_BIT | GL_TRANSFORM_BIT | GL_TEXTURE_BIT);
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        int program = glGetInteger(GL_CURRENT_PROGRAM);
        glUseProgram(0);
        glDisable(GL_SCISSOR_TEST);
        glColorMask(true,true,true,true);
        if (opacity >= 1) {
            glClearColor(.16f,.18f,.22f,1);
            glClear(GL_COLOR_BUFFER_BIT);
        } else {
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_ALPHA_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_LIGHTING);
            glDisable(GL_FOG);
            glActiveTexture(GL_TEXTURE1); glDisable(GL_TEXTURE_2D);
            glActiveTexture(GL_TEXTURE0); glDisable(GL_TEXTURE_2D);
            glEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
            glMatrixMode(GL_PROJECTION); glPushMatrix(); glLoadIdentity();
            glMatrixMode(GL_MODELVIEW); glPushMatrix(); glLoadIdentity();
            glColor4f(.16f,.18f,.22f,opacity);
            glBegin(GL_QUADS);
            glVertex2f(-1,-1); glVertex2f(1,-1); glVertex2f(1,1); glVertex2f(-1,1);
            glEnd();
            glPopMatrix();
            glMatrixMode(GL_PROJECTION); glPopMatrix();
        }
        glPopAttrib();
        glActiveTexture(activeTexture);
        glUseProgram(program);
    }
}
