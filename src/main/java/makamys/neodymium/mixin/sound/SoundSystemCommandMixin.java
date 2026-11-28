package makamys.neodymium.mixin.sound;

import java.util.Collections;
import java.util.Map;
import makamys.neodymium.sound.SoundCommandBridge;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
import paulscode.sound.*;

/** Keep frame-thread calls outside the library monitor; retain its original command processor. */
@Mixin(value=SoundSystem.class,remap=false)
public abstract class SoundSystemCommandMixin implements SoundCommandBridge.Access {
    @Unique private static final boolean claritas$asyncCommands=Boolean.getBoolean("neodymium.asyncSoundCommands");
    @Shadow protected java.util.List<CommandObject> commandQueue;
    @Shadow protected CommandThread commandThread;
    @Shadow protected Library soundLibrary;
    @Unique private volatile SoundCommandBridge<CommandObject> claritas$commands;
    @Unique private volatile long claritas$snapshotFailures;
    @Unique private SoundCommandBridge<CommandObject> claritas$commands(){
        SoundCommandBridge<CommandObject> bridge=claritas$commands;
        if(bridge==null)synchronized(this){
            bridge=claritas$commands;if(bridge==null)claritas$commands=bridge=new SoundCommandBridge<>();
        }
        return bridge;
    }
    @Inject(method="CommandQueue",at=@At("HEAD"),cancellable=true)
    private void claritas$enqueue(CommandObject command,CallbackInfoReturnable<Boolean> ci){
        if(!claritas$asyncCommands||commandQueue==null)return;
        if(command==null){
            synchronized(SoundSystemConfig.THREAD_SYNC){claritas$commands().drainTo(commandQueue::add,4096);}
            return;
        }
        // Preserve reentrant commands issued by the original processor itself.
        if(Thread.currentThread()==commandThread||Thread.holdsLock(SoundSystemConfig.THREAD_SYNC))return;
        String source=null;Boolean prediction=null;
        switch(command.Command){
            case CommandObject.PLAY,CommandObject.QUICK_PLAY,CommandObject.FEED_RAW_AUDIO_DATA -> prediction=true;
            case CommandObject.STOP,CommandObject.PAUSE,CommandObject.REMOVE_SOURCE,CommandObject.CULL -> prediction=false;
            case CommandObject.NEW_SOURCE,CommandObject.RAW_DATA_STREAM,CommandObject.REWIND,CommandObject.ACTIVATE,CommandObject.FLUSH -> {}
            default -> {claritas$commands().offer(command,null,null);ci.setReturnValue(true);return;}
        }
        if(command.stringArgs!=null&&command.stringArgs.length>0)source=command.stringArgs[0];
        claritas$commands().offer(command,source,prediction);ci.setReturnValue(true);
    }
    @Inject(method="CommandQueue",at=@At("RETURN"))
    private void claritas$publish(CommandObject command,CallbackInfoReturnable<Boolean> ci){
        if(!claritas$asyncCommands||command!=null||claritas$commands==null)return;
        try{
            synchronized(SoundSystemConfig.THREAD_SYNC){
                Map<String,Source> sources=soundLibrary==null?Collections.emptyMap():soundLibrary.getSources();
                if(sources==null)sources=Collections.emptyMap();
                Map<String,Source> current=sources;
                claritas$commands.refresh(current.keySet(),name->{Source source=current.get(name);return source!=null&&source.playing();});
            }
        }catch(RuntimeException error){if(claritas$snapshotFailures++==0)error.printStackTrace();}
        if(claritas$commands.hasPending()&&commandThread!=null)commandThread.interrupt();
    }
    @Inject(method="playing(Ljava/lang/String;)Z",at=@At("HEAD"),cancellable=true)
    private void claritas$playing(String source,CallbackInfoReturnable<Boolean> ci){
        if(claritas$asyncCommands&&Thread.currentThread()!=commandThread&&!Thread.holdsLock(SoundSystemConfig.THREAD_SYNC))ci.setReturnValue(claritas$commands().playing(source));
    }
    @Inject(method="playing()Z",at=@At("HEAD"),cancellable=true)
    private void claritas$anyPlaying(CallbackInfoReturnable<Boolean> ci){
        if(claritas$asyncCommands&&Thread.currentThread()!=commandThread&&!Thread.holdsLock(SoundSystemConfig.THREAD_SYNC))ci.setReturnValue(claritas$commands().playing());
    }
    @Inject(method="cleanup",at=@At("RETURN"))
    private void claritas$cleanup(CallbackInfo ci){if(claritas$commands!=null)claritas$commands.clear();}
    public Map<String,Object> claritas$soundCommands(){
        Map<String,Object> out=claritas$commands==null?new java.util.LinkedHashMap<>():claritas$commands.statistics();
        out.put("enabled",claritas$asyncCommands);out.putIfAbsent("policy","legacy");out.put("snapshotFailures",claritas$snapshotFailures);return out;
    }
}
