package makamys.neodymium.lod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import net.minecraft.src.Gui;
import net.minecraft.src.Minecraft;
import net.minecraft.src.ScaledResolution;
import org.lwjgl.opengl.GLSync;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.GL_BGRA;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL21.*;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL32.*;

/** Read the completed world before the HUD. Frustum membership alone includes
 * hidden mountains, masked native chunks and fully covered fallback parents. */
final class LodDetailLegend {
    static final int[] COLORS={
        0xff2020, 0x23ff38, 0x2040ff, 0xff42bd, 0xfff000, 0x00ffff,
        0x9d24ff, 0xff8100, 0x006357, 0xf9fbff, 0x940035, 0xa2ff00,
        0x37206d, 0xffb99a, 0x008bff, 0x623200, 0x72ffb6, 0x660096,
        0xffcb55, 0x003d85, 0xff92ed, 0x446000, 0xc1acff
    };
    private static final byte[] LEVEL=new byte[65536];
    static {
        java.util.Arrays.fill(LEVEL,(byte)-1);
        for(int i=0;i<COLORS.length;i++)LEVEL[COLORS[i]&65535]=(byte)i;
    }
    private int buffer,bytes,submitted,shown;
    private GLSync fence;
    private long nextRead;

    static int levels(ByteBuffer pixels,int candidates){
        pixels.order(ByteOrder.LITTLE_ENDIAN);
        int found=0;
        for(int i=0;i<pixels.limit() && found!=candidates;i+=4){
            int rgb=pixels.getInt(i)&0xffffff;
            int level=LEVEL[rgb&65535];
            if(level>=0 && rgb==COLORS[level])found|=candidates&(1<<level);
        }
        return found;
    }

    private void sample(Minecraft mc,List<LodTile> tiles){
        long now=System.nanoTime();
        if(fence==null && now<nextRead)return;
        if(fence!=null && glClientWaitSync(fence,0,0)==GL_TIMEOUT_EXPIRED)return;
        int previous=glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING);
        if(buffer==0)buffer=glGenBuffers();
        glBindBuffer(GL_PIXEL_PACK_BUFFER,buffer);
        try{
            if(fence!=null){
                glDeleteSync(fence);
                fence=null;
                ByteBuffer pixels=glMapBufferRange(GL_PIXEL_PACK_BUFFER,0,bytes,GL_MAP_READ_BIT,null);
                if(pixels!=null){
                    try{shown=levels(pixels,submitted);}
                    finally{glUnmapBuffer(GL_PIXEL_PACK_BUFFER);}
                }
            }
            if(now<nextRead)return;
            nextRead=now+100_000_000L;
            submitted=0;
            for(LodTile tile:tiles)submitted|=1<<tile.level;
            shown&=submitted;
            if(submitted==0)return;
            int size=mc.displayWidth*mc.displayHeight*4;
            if(size!=bytes){
                bytes=size;
                glBufferData(GL_PIXEL_PACK_BUFFER,bytes,GL_STREAM_READ);
            }
            glReadPixels(0,0,mc.displayWidth,mc.displayHeight,GL_BGRA,GL_UNSIGNED_BYTE,0L);
            fence=glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE,0);
        }finally{glBindBuffer(GL_PIXEL_PACK_BUFFER,previous);}
    }

    void draw(Minecraft mc,List<LodTile> tiles){
        sample(mc,tiles);
        if(shown==0)return;
        ScaledResolution size=new ScaledResolution(mc.gameSettings,mc.displayWidth,mc.displayHeight);
        glPushAttrib(GL_ALL_ATTRIB_BITS);
        glMatrixMode(GL_PROJECTION);glPushMatrix();glLoadIdentity();
        glOrtho(0,size.getScaledWidth_double(),size.getScaledHeight_double(),0,-1,1);
        glMatrixMode(GL_MODELVIEW);glPushMatrix();glLoadIdentity();
        try{
            glDisable(GL_DEPTH_TEST);glDisable(GL_LIGHTING);glDisable(GL_FOG);
            glEnable(GL_TEXTURE_2D);
            int x=5,y=5;
            for(int level=0;level<COLORS.length;++level)if((shown&(1<<level))!=0){
                if(y+12>size.getScaledHeight()){x+=72;y=5;}
                int rgb=COLORS[level];
                String label=(1<<level)+"x";
                Gui.drawRect(x,y,x+18+mc.fontRenderer.getStringWidth(label),y+12,0xda10141c);
                Gui.drawRect(x+2,y+2,x+10,y+10,0xffeeeeee);
                Gui.drawRect(x+3,y+3,x+9,y+9,0xff000000|rgb);
                // Keep dark swatches exact and lighten the corresponding text.
                int ink=(rgb&255)+(rgb>>8&255)+(rgb>>16)<300?((rgb&0xfefefe)>>1)+0x7f7f7f:rgb;
                mc.fontRenderer.drawStringWithShadow(label,x+13,y+2,ink);
                y+=12;
            }
        }finally{
            glMatrixMode(GL_MODELVIEW);glPopMatrix();
            glMatrixMode(GL_PROJECTION);glPopMatrix();
            glPopAttrib();
        }
    }

    void destroy(){
        if(fence!=null)glDeleteSync(fence);
        if(buffer!=0)glDeleteBuffers(buffer);
    }
}
