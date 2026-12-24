package com.igrium.worldexport.compat.flashback.mixin;

import com.igrium.worldexport.compat.flashback.gui.FlashbackExportWindow;
import com.igrium.worldexport.compat.flashback.gui.FlashbackProgressWindow;
import com.moulberry.flashback.editor.ui.ReplayUI;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ReplayUI.class, remap = false)
public class MixinReplayUI {

    @Inject(
            method = "drawOverlayInternal",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/moulberry/flashback/editor/ui/windows/StartExportWindow;render()V",
                    shift = At.Shift.AFTER
            )
    )
    private static void worldexport$renderBlenderExportWindows(CallbackInfo ci) {
        FlashbackExportWindow.render();
        FlashbackProgressWindow.render();
    }
}
