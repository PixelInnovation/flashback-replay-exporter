package com.igrium.worldexport.command;

import com.igrium.worldexport.IgriumsReplayExporter;
import com.igrium.worldexport.math.ChunkSectionBox;
import com.igrium.worldexport.replay.ReplayExportSettings;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;

public class WorldCaptureCommand {
    private static final SimpleCommandExceptionType NO_RECORDING = new SimpleCommandExceptionType(Component.translatable("command.worldcapture.save.norecording"));
    private static final DynamicCommandExceptionType SAVE_FAILED = new DynamicCommandExceptionType(
            arg -> Component.translatable("command.worldcapture.save.failed", arg));

    public static void register(CommandDispatcher<CommandSourceStack> commandDispatcher, CommandBuildContext commandRegistryAccess) {
        commandDispatcher.register(Commands.literal("worldcapture").then(
                Commands.literal("start").then(
                        Commands.argument("radius", IntegerArgumentType.integer()).executes(WorldCaptureCommand::start)
                )
        ).then(
                Commands.literal("save").executes(WorldCaptureCommand::save)
        ));
    }

    public static int start(CommandContext<CommandSourceStack> context) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            context.getSource().sendFailure(Component.literal("No active client world."));
            return 0;
        }
        int radius = IntegerArgumentType.getInteger(context, "radius");
        SectionPos center = SectionPos.of(context.getSource().getPosition());
        ChunkSectionBox bounds = ChunkSectionBox.fromRadius(center, radius);
        ReplayExportSettings settings = ReplayExportSettings.builder()
                .worldBounds(bounds)
                .build();

        IgriumsReplayExporter.getInstance().startRecording(level, settings);

        context.getSource().sendSuccess(() -> Component.literal("Capturing " + bounds.count() + " sections..."), false);
        return 1;
    }

    public static int save(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        if (IgriumsReplayExporter.getInstance().getActiveRecording() == null) {
            throw NO_RECORDING.create();
        }

        context.getSource().sendSuccess(() -> Component.literal("Saving recording..."), false);
        IgriumsReplayExporter.getInstance().saveRecording().thenRun(() -> {
            context.getSource().sendSuccess(() -> Component.literal("Saved recording. Check console for details."), false);
        });

        return 1;
    }
}
