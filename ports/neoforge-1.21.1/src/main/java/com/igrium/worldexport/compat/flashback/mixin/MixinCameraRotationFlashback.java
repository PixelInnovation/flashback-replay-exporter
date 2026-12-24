package com.igrium.worldexport.compat.flashback.mixin;

import com.igrium.worldexport.compat.flashback.FlashbackExportManager;
import com.igrium.worldexport.compat.flashback.FlashbackReplayExporter;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.visuals.CameraRotation;
import com.moulberry.flashback.visuals.FastNoiseLite;
import com.moulberry.flashback.visuals.ReplayVisuals;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ensures Flashback's camera roll and procedural FastNoiseLite camera shake evaluate
 * identically to Flashback's native video export during our Blender export session.
 */
@Mixin(value = CameraRotation.class, remap = false)
public class MixinCameraRotationFlashback {

    @Shadow
    @Final
    private static FastNoiseLite fastNoiseLite;

    @Shadow
    private static float shakeTimeY;

    @Shadow
    private static float shakeTimeX;

    @Shadow
    private static float lastShakeReplayTick;

    @Unique
    private static int worldexport$lastSessionId = -1;

    @Inject(method = "modifyViewQuaternion", at = @At("HEAD"), cancellable = true)
    private static void worldexport$applyRollAndShakeDuringExport(
            Quaternionf quaternionf,
            CallbackInfoReturnable<Quaternionf> cir
    ) {
        FlashbackReplayExporter exporter = FlashbackExportManager.getActiveExporter();
        if (exporter == null || !exporter.isCapturingCamera()) {
            return;
        }

        EditorState editorState = exporter.getEditorStateSnapshot();
        if (editorState == null) {
            editorState = EditorStateManager.getCurrent();
        }
        if (editorState == null) {
            return;
        }

        ReplayVisuals visuals = editorState.replayVisuals;
        Quaternionf result = new Quaternionf(quaternionf);

        if (visuals.overrideRoll) {
            result = result.rotateZ((float) Math.toRadians(visuals.overrideRollAmount));
        }

        ReplayServer replayServer = Flashback.getReplayServer();
        if (replayServer != null && visuals.overrideCameraShake) {
            int sessionId = exporter.getSessionId();
            if (sessionId != worldexport$lastSessionId) {
                worldexport$lastSessionId = sessionId;
                lastShakeReplayTick = 0.0f;
                shakeTimeY = 0.0f;
                shakeTimeX = 0.0f;
            }

            float tick = (float) exporter.getCurrentTickDouble();
            float speedFactor = 20.0f / Math.max(0.001f, replayServer.getDesiredTickRate(false));

            if (tick < lastShakeReplayTick) {
                lastShakeReplayTick = tick;
                shakeTimeY = 0.0f;
                shakeTimeX = 0.0f;
            } else if (tick > lastShakeReplayTick) {
                shakeTimeY += (tick - lastShakeReplayTick) * speedFactor * visuals.cameraShakeYFrequency * 2.0f;
                shakeTimeX += (tick - lastShakeReplayTick) * speedFactor * visuals.cameraShakeXFrequency * 2.0f;
                lastShakeReplayTick = tick;
            }

            float yRot = fastNoiseLite.GetNoise(shakeTimeX, -10000) * 2.0f * (float) Math.PI;
            float xRot = fastNoiseLite.GetNoise(-10000, shakeTimeY) * 2.0f * (float) Math.PI;
            result = result.rotateYXZ(
                    yRot * visuals.cameraShakeXAmplitude / 360.0f,
                    xRot * visuals.cameraShakeYAmplitude / 360.0f,
                    0.0f
            );
        }

        cir.setReturnValue(result);
    }
}
