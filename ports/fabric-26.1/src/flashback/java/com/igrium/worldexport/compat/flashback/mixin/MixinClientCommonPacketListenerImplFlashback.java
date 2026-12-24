package com.igrium.worldexport.compat.flashback.mixin;

import com.igrium.worldexport.compat.flashback.FlashbackExportManager;
import com.moulberry.flashback.packet.FinishedServerTick;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs at priority 900 (before Flashback's default 1000) so our exporter receives
 * {@link FinishedServerTick#INSTANCE} whenever a Blender export is active, while
 * leaving Flashback's own video exporter untouched.
 */
@Mixin(value = ClientCommonPacketListenerImpl.class, priority = 900)
public class MixinClientCommonPacketListenerImplFlashback {

    @Inject(
            method = "handleCustomPayload(Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void worldexport$handleFinishedServerTick(ClientboundCustomPayloadPacket packet, CallbackInfo ci) {
        if (packet.payload() == FinishedServerTick.INSTANCE && FlashbackExportManager.isExportActive()) {
            FlashbackExportManager.onFinishedServerTick();
            ci.cancel();
        }
    }
}
