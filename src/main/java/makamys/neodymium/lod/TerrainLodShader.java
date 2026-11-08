package makamys.neodymium.lod;

import net.minecraft.src.*;
import makamys.neodymium.config.Config;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.FloatBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.util.vector.Matrix4f;

/** Compatibility vertex inputs/lightmaps, with fog covering the circular LOD edge.
 * Driver fog may be axial: an extra horizontal fade hides the edge even at wide
 * FOV without removing geometry or changing fog at the native chunk boundary. */
public final class TerrainLodShader implements AutoCloseable {
    private int program, previous, mode, radial, fog, radius, textured, offset, background, eyeToWorld;
    private boolean initialized;
    private boolean backdrop;
    private final FloatBuffer viewData=BufferUtils.createFloatBuffer(16), rotation=BufferUtils.createFloatBuffer(9);
    private final Matrix4f inverseView=new Matrix4f();

    boolean active() { return program != 0; }
    boolean backdrop() { return backdrop; }

    public boolean begin(float distance) {
        backdrop=false;
        if (!initialized) {
            initialized = true;
            if (!GLContext.getCapabilities().OpenGL21) return false;
            int vertex = compile(GL20.GL_VERTEX_SHADER, "terrain.vert");
            int fragment = compile(GL20.GL_FRAGMENT_SHADER, "terrain.frag");
            program = GL20.glCreateProgram();
            GL20.glAttachShader(program, vertex); GL20.glAttachShader(program, fragment);
            GL20.glLinkProgram(program);
            GL20.glDeleteShader(vertex); GL20.glDeleteShader(fragment);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0)
                throw new IllegalStateException("LOD shader link failed: " + GL20.glGetProgramInfoLog(program, 4096));
            mode = uniform("fogMode"); radial = uniform("radialFog"); fog = uniform("fogEnabled");
            radius = uniform("radius"); textured = uniform("textured"); offset = uniform("pageOffset");
            background = uniform("background");
            eyeToWorld = uniform("eyeToWorld");
            previous = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM); GL20.glUseProgram(program);
            GL20.glUniform1i(uniform("atlas"), 0); GL20.glUniform1i(uniform("lightmap"), 1);
            GL20.glUseProgram(previous);
        }
        if (program == 0) return false;
        previous = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM); GL20.glUseProgram(program);
        GL20.glUniform1i(mode, GL11.glGetInteger(GL11.GL_FOG_MODE));
        GL20.glUniform1i(radial, GLContext.getCapabilities().GL_NV_fog_distance && GL11.glGetInteger(34138) == 34139 ? 1 : 0);
        GL20.glUniform1i(fog, GL11.glIsEnabled(GL11.GL_FOG) ? 1 : 0);
        GL20.glUniform1f(radius, distance);
        // Vanilla's lower sky is a different color from terrain fog. Blend a
        // matching backdrop below the horizon; depth testing keeps it behind all
        // existing native terrain, and it never writes depth or omits LOD work.
        if (GL11.glIsEnabled(GL11.GL_FOG)) {
            // Compute this once, instead of a built-in inverse modelview that
            // would become dirty for every translated terrain page.
            viewData.clear(); GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, viewData);
            inverseView.load(viewData); Matrix4f.invert(inverseView,inverseView);
            rotation.clear();
            rotation.put(inverseView.m00).put(inverseView.m01).put(inverseView.m02);
            rotation.put(inverseView.m10).put(inverseView.m11).put(inverseView.m12);
            rotation.put(inverseView.m20).put(inverseView.m21).put(inverseView.m22).flip();
            GL20.glUniformMatrix3(eyeToWorld,false,rotation);
            GL20.glUniform1i(background, 1);
            GL11.glPushAttrib(GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
            GL11.glDisable(GL11.GL_ALPHA_TEST); GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND); GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_DEPTH_TEST); GL11.glDepthFunc(GL11.GL_LEQUAL); GL11.glDepthMask(false);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glVertex2f(-1,-1); GL11.glVertex2f(1,-1); GL11.glVertex2f(1,1); GL11.glVertex2f(-1,1);
            GL11.glEnd(); GL11.glPopAttrib();
            backdrop=true;
        }
        GL20.glUniform1i(background, 0);
        return true;
    }
    void mode(boolean useTexture) { GL20.glUniform1i(textured, useTexture ? 1 : 0); }
    void origin(double x, double z) { GL20.glUniform2f(offset, (float)x, (float)z); }
    public void end() { GL20.glUseProgram(previous); }
    private int uniform(String name) { return GL20.glGetUniformLocation(program, name); }
    private static int compile(int type, String name) {
        String source;
        try (InputStream input = TerrainLodShader.class.getResourceAsStream("/assets/neodymium/terrainlod/" + name)) {
            if (input == null) throw new IllegalStateException("Missing LOD shader " + name);
            source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) { throw new IllegalStateException("Cannot read LOD shader " + name, e); }
        int shader = GL20.glCreateShader(type); GL20.glShaderSource(shader, source); GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
            String error = GL20.glGetShaderInfoLog(shader, 4096); GL20.glDeleteShader(shader);
            throw new IllegalStateException("LOD shader " + name + " failed: " + error);
        }
        return shader;
    }
    public void close() { if (program != 0) { GL20.glDeleteProgram(program); program = 0; } }
}
