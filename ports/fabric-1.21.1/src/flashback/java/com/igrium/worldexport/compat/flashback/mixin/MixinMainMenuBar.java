package com.igrium.worldexport.compat.flashback.mixin;

import com.igrium.worldexport.compat.flashback.FlashbackExportManager;
import com.igrium.worldexport.compat.flashback.gui.FlashbackExportWindow;
import com.moulberry.flashback.editor.ui.windows.MainMenuBar;
import imgui.moulberry90.ImGui;
import net.minecraft.client.resources.language.I18n;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = MainMenuBar.class, remap = false)
public class MixinMainMenuBar {

    @Inject(
            method = "renderInner",
            at = @At(value = "INVOKE", target = "Limgui/moulberry90/ImGui;separator()V", ordinal = 0)
    )
    private static void worldexport$addBlenderExportMenuItem(CallbackInfo ci) {
        if (ImGui.menuItem(I18n.get("worldexport.flashback.menu_export") + "##ExportBlenderReplay")
                && !FlashbackExportManager.isExportActive()) {
            FlashbackExportWindow.open();
        }
    }
}
