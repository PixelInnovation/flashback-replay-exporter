package com.igrium.worldexport.compat.flashback.mixin;

import com.igrium.worldexport.compat.flashback.FlashbackExportManager;
import com.moulberry.flashback.playback.ReplayServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.locks.LockSupport;

@Mixin(value = ReplayServer.class, remap = false)
public class MixinReplayServerFlashback {

    @Inject(method = "waitForTasks", at = @At("HEAD"), cancellable = true)
    private void worldexport$fastTickDuringExport(CallbackInfo ci) {
        if (FlashbackExportManager.needsFastServerTicks()) {
            LockSupport.parkNanos("waiting for worldexport tasks", 100_000L);
            ci.cancel();
        }
    }
}
