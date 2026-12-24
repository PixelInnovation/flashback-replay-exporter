package com.igrium.worldexport.compat.flashback;

import com.moulberry.flashback.FreezeSlowdownFormula;
import com.moulberry.flashback.keyframe.change.KeyframeChangeTickrate;
import com.moulberry.flashback.keyframe.handler.TickrateKeyframeCapture;
import com.moulberry.flashback.state.EditorState;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;

/**
 * Reproduces Flashback's exact {@code ExportJob.calculateTicks} schedule (including speed ramps,
 * timelapses, and freeze-frame slowdowns) using {@link BigDecimal} {@link MathContext#DECIMAL128}.
 */
public final class FlashbackTickScheduler {

    public record TickFrame(double serverTick, double clientTick, boolean frozen) {
    }

    private FlashbackTickScheduler() {
    }

    public static List<TickFrame> calculateFrames(
            EditorState editorState,
            int startTick,
            int endTick,
            double fps,
            boolean respectSpeedAndFreeze
    ) {
        int count = Math.max(1, endTick - startTick);
        double safeFps = Math.max(1.0, fps);

        if (!respectSpeedAndFreeze || editorState == null) {
            return calculateConstantFrames(count, safeFps);
        }

        List<TickFrame> frames = new ArrayList<>();
        frames.add(new TickFrame(0.0, 0.0, false));

        BigDecimal lastResidual = BigDecimal.ZERO;
        BigDecimal residual = BigDecimal.ZERO;
        BigDecimal fpsReciprocal = BigDecimal.ONE.divide(BigDecimal.valueOf(safeFps), MathContext.DECIMAL128);
        int currentTick = 0;

        TickrateKeyframeCapture capture = new TickrateKeyframeCapture();
        int startFrozen = -1;

        while (currentTick <= count) {
            BigDecimal remainingFrame = BigDecimal.ONE;

            while (remainingFrame.compareTo(BigDecimal.ZERO) > 0) {
                capture.tickrate = 20.0f;
                capture.frozen = false;
                capture.frozenDelay = 0;
                editorState.applyKeyframes(capture, startTick + currentTick + residual.floatValue());

                capture.tickrate = Math.max(KeyframeChangeTickrate.MIN_TICKRATE, capture.tickrate);

                BigDecimal ticksThisFrame = BigDecimal.valueOf(capture.tickrate)
                        .multiply(fpsReciprocal)
                        .multiply(remainingFrame);
                if (ticksThisFrame.compareTo(BigDecimal.ONE) > 0) {
                    residual = residual.add(BigDecimal.ONE);
                    BigDecimal lastRemaining = remainingFrame;
                    remainingFrame = remainingFrame
                            .multiply(BigDecimal.ONE.subtract(BigDecimal.ONE.divide(ticksThisFrame, MathContext.DECIMAL128)))
                            .round(MathContext.DECIMAL128);
                    if (remainingFrame.compareTo(lastRemaining) >= 0) {
                        break;
                    }
                } else {
                    residual = residual.add(ticksThisFrame);
                    break;
                }
            }

            int roundedResidual = residual.intValue();
            residual = residual.subtract(BigDecimal.valueOf(roundedResidual));
            currentTick += roundedResidual;

            if (currentTick >= count) {
                break;
            }

            double currentTickDouble = currentTick + residual.doubleValue();
            if (roundedResidual > 0 && currentTickDouble % 1.0 == 0.0) {
                residual = BigDecimal.ZERO;
            }

            if (roundedResidual < 0 || (roundedResidual == 0 && residual.compareTo(lastResidual) <= 0)) {
                // Guard against degenerate zero-advance speed values
                currentTick += 1;
                residual = BigDecimal.ZERO;
                currentTickDouble = currentTick;
            }
            lastResidual = residual;

            if (!capture.frozen) {
                startFrozen = -1;
                frames.add(new TickFrame(currentTickDouble, currentTickDouble, false));
            } else {
                if (startFrozen < 0) {
                    startFrozen = currentTick;
                }

                if (capture.frozenDelay <= 0) {
                    frames.add(new TickFrame(currentTickDouble, Math.min(currentTickDouble, startFrozen), true));
                    continue;
                }

                double deltaFromStart = currentTickDouble - startFrozen;
                double freezeClientTicks = capture.frozenDelay <= 5 ? 0.999 : 1.999;
                double freezeDerivative = capture.frozenDelay <= 5 ? 1.0 : 0.5;
                if (deltaFromStart > capture.frozenDelay) {
                    frames.add(new TickFrame(currentTickDouble, Math.min(currentTickDouble, startFrozen + freezeClientTicks), true));
                } else if (capture.frozenDelay == 1) {
                    frames.add(new TickFrame(currentTickDouble, Math.min(currentTickDouble, startFrozen + freezeClientTicks), false));
                } else {
                    double freezePowerBase = FreezeSlowdownFormula.getFreezePowerBase(capture.frozenDelay, freezeDerivative);
                    double clientTicks = freezeClientTicks * FreezeSlowdownFormula.calculateFreezeClientTick(deltaFromStart, capture.frozenDelay, freezePowerBase);
                    frames.add(new TickFrame(currentTickDouble, Math.min(currentTickDouble, startFrozen + clientTicks), false));
                }
            }
        }

        return frames;
    }

    private static List<TickFrame> calculateConstantFrames(int tickCount, double fps) {
        List<TickFrame> frames = new ArrayList<>();
        double step = 20.0 / fps;
        int totalFrames = Math.max(1, (int) Math.floor(tickCount * fps / 20.0));
        for (int i = 0; i <= totalFrames; i++) {
            double t = Math.min(tickCount, i * step);
            frames.add(new TickFrame(t, t, false));
        }
        return frames;
    }
}
