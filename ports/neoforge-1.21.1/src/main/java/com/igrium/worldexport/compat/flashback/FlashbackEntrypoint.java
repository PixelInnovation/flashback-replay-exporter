package com.igrium.worldexport.compat.flashback;

import com.igrium.worldexport.compat.flashback.gui.FlashbackExportWindow;
import com.igrium.worldexport.event.EntityCaptureEvents;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@SuppressWarnings("unused") // Loaded via reflection by IgriumsReplayExporter
public class FlashbackEntrypoint {
    private static final Logger LOGGER = LoggerFactory.getLogger("WorldExport/Flashback");

    public void init() {
        LOGGER.info("Initializing Flashback WorldExport integration (NeoForge)");

        // Filter out the local Replay Viewer camera entity and optionally honor Flashback's visibility filters.
        EntityCaptureEvents.BEFORE_CAPTURE_ENTITY.register((capture, entity, tick) -> {
            if (!Flashback.isInReplay()) {
                return true;
            }
            Minecraft mc = Minecraft.getInstance();
            if (entity == mc.player) {
                return false;
            }
            FlashbackReplayExporter active = FlashbackExportManager.getActiveExporter();
            if (active != null && active.getFlashbackSettings().isRespectFlashbackFilters()) {
                EditorState state = active.getEditorStateSnapshot();
                if (state == null) {
                    state = EditorStateManager.getCurrent();
                }
                if (state != null) {
                    if (entity instanceof Player) {
                        if (!state.replayVisuals.renderPlayers) return false;
                    } else {
                        if (!state.replayVisuals.renderEntities) return false;
                    }
                    if (state.isEntityHidden(entity)) {
                        return false;
                    }
                    String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
                    if (state.filteredEntities != null && state.filteredEntities.contains(typeId)) {
                        return false;
                    }
                }
            }
            return true;
        });

        // Register /flashbackexport command as a quick shortcut to open the Blender export dialog in a replay.
        NeoForge.EVENT_BUS.addListener(RegisterClientCommandsEvent.class, event -> {
            event.getDispatcher().register(Commands.literal("flashbackexport").executes(ctx -> {
                if (!Flashback.isInReplay()) {
                    ctx.getSource().sendSystemMessage(Component.literal("Open a Flashback replay first to export to Blender."));
                    return 0;
                }
                FlashbackExportWindow.open();
                return 1;
            }));
        });
    }
}
