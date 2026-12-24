package com.igrium.worldexport.compat.flashback.mixin;

import com.igrium.worldexport.compat.flashback.FlashbackExportManager;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MixinMinecraftFlashback {

    @Inject(
            method = "runTick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/Minecraft;runAllTasks()V",
                    shift = At.Shift.AFTER
            )
    )
    private void worldexport$tickActiveFlashbackExport(boolean renderLevel, CallbackInfo ci) {
        FlashbackExportManager.tickActiveExport();
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void worldexport$suppressNormalTicksDuringExport(CallbackInfo ci) {
        if (FlashbackExportManager.shouldSuppressNormalTicks()) {
            ci.cancel();
        }
    }

    @Inject(method = "pauseGame", at = @At("HEAD"), cancellable = true)
    private void worldexport$preventPauseDuringExport(boolean pauseOnly, CallbackInfo ci) {
        if (FlashbackExportManager.isExportActive()) {
            ci.cancel();
        }
    }
}
