package makamys.neodymium.mixin.sound;

import java.util.Map;
import makamys.neodymium.sound.SoundCommandBridge;
import net.minecraft.src.SoundManager;
import org.spongepowered.asm.mixin.*;
import paulscode.sound.SoundSystem;

@Mixin(SoundManager.class)
public abstract class SoundManagerCommandAccessMixin implements SoundCommandBridge.Access {
    @Shadow private SoundSystem sndSystem;
    public Map<String,Object> claritas$soundCommands(){
        return sndSystem instanceof SoundCommandBridge.Access access?access.claritas$soundCommands():Map.of("enabled",false,"policy","uninitialized");
    }
}
