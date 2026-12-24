package com.igrium.worldexport;

import com.igrium.worldexport.command.ProfileDiffsCommand;
import com.igrium.worldexport.command.WorldCaptureCommand;
import com.igrium.worldexport.event.ClientBlockUpdatedEvent;
import com.igrium.worldexport.mesh.ExportModels;
import com.igrium.worldexport.replay.ReplayCapture;
import com.igrium.worldexport.replay.ReplayCompiler;
import com.igrium.worldexport.replay.ReplayExportSettings;
import com.igrium.worldexport.replay.ReplayIO;
import lombok.Getter;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;

@Mod(value = IgriumsReplayExporter.MOD_ID, dist = Dist.CLIENT)
public class IgriumsReplayExporter {
    public static final String MOD_ID = "worldexport";

    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    /**
     * The version tag to be included in replay files written by this version of the mod
     */
    public static final String REPLAY_VERSION = "2.4";

    @Getter
    private static IgriumsReplayExporter instance;

    @Getter
    private volatile ReplayCapture activeRecording;

    public IgriumsReplayExporter(IEventBus modEventBus) {
        instance = this;

        modEventBus.addListener(net.neoforged.neoforge.client.event.ModelEvent.RegisterAdditional.class,
                ExportModels::onRegisterAdditionalModels);

        ClientBlockUpdatedEvent.EVENT.register(ReplayCapture::globalClientBlockUpdated);

        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event ->
                ReplayCapture.globalEndClientTick(Minecraft.getInstance()));

        NeoForge.EVENT_BUS.addListener(ChunkEvent.Load.class, event -> {
            if (event.getLevel() instanceof ClientLevel clientLevel && event.getChunk() instanceof LevelChunk levelChunk) {
                ReplayCapture.globalClientChunkLoad(clientLevel, levelChunk);
            }
        });

        NeoForge.EVENT_BUS.addListener(LevelEvent.Load.class, event -> {
            if (event.getLevel() instanceof ClientLevel clientLevel) {
                ReplayCapture.globalClientWorldChange(Minecraft.getInstance(), clientLevel);
            }
        });

        NeoForge.EVENT_BUS.addListener(RegisterClientCommandsEvent.class, event -> {
            WorldCaptureCommand.register(event.getDispatcher(), event.getBuildContext());
            ProfileDiffsCommand.register(event.getDispatcher(), event.getBuildContext());
        });

        if (ModList.get().isLoaded("flashback")) {
            try {
                Class<?> clazz = Class.forName("com.igrium.worldexport.compat.flashback.FlashbackEntrypoint");
                Object entrypoint = clazz.getDeclaredConstructor().newInstance();
                clazz.getMethod("init").invoke(entrypoint);
            } catch (Exception e) {
                LOGGER.error("Unable to load compatibility entrypoint for 'flashback'", e);
            }
        }
    }

    public ReplayCapture startRecording(ClientLevel world, ReplayExportSettings settings) {
        activeRecording = new ReplayCapture(world, settings);
        activeRecording.beginCapture();
        return activeRecording;
    }

    public CompletableFuture<?> saveRecording() {
        if (activeRecording == null) {
            throw new IllegalStateException("Not recording");
        }

        activeRecording.finish();
        ReplayCompiler compiler = new ReplayCompiler(activeRecording);
        return compiler.compile().thenCompose(r -> {
            activeRecording = null;
            return ReplayIO.saveReplayZip(
                    FMLPaths.GAMEDIR.get().resolve("ReplayTest.zip"), r, Util.ioPool());
        }).exceptionally(e -> {
            LOGGER.error("Error saving replay: ", e);
            return null;
        });
    }
}
