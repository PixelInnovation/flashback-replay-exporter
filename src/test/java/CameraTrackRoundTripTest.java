import com.igrium.worldexport.IgriumsReplayExporter;
import com.igrium.worldexport.entity.CapturedEntity;
import com.igrium.worldexport.particle.ParticleTrack;
import com.igrium.worldexport.replay.CameraTrack;
import com.igrium.worldexport.replay.CompiledReplay;
import com.igrium.worldexport.replay.ReplayIO;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

public class CameraTrackRoundTripTest {

    @Test
    void roundTripsCameraEffectsAndParticlesInsideReplayZip(@TempDir Path tempDir) throws Exception {
        CompiledReplay original = new CompiledReplay();
        original.getMeta().setOrigin(new BlockPos(128, 64, -256));
        original.getMeta().getModlist().put("flashback", "0.50.0");

        CameraTrack track = new CameraTrack();
        track.setSource("flashback");
        track.setFps(24.0);
        track.setResolution(new int[]{1920, 1080});
        track.setStartTick(100);
        track.setEndTick(200);
        track.setTickStride(1);
        track.setReplayUuid("11111111-2222-3333-4444-555555555555");
        track.setReplayName("Epic Shot");
        track.setSceneName("Scene 1");
        track.setOrigin(new BlockPos(128, 64, -256));
        track.getFrames().add(new CameraTrack.CameraFrame(
                0, 0.0, 0.0, false,
                new double[]{1.5, 6.62, -2.25},
                new float[]{0.0f, 0.0f, 1.0f, 0.0f},
                70.0f, 6000L, 0.0f, 0.0f
        ));
        track.getFrames().add(new CameraTrack.CameraFrame(
                1, 0.3333, 0.3333, true,
                new double[]{1.75, 6.62, -2.0},
                new float[]{0.0f, 0.0f, 1.0f, 0.0f},
                55.0f, 11200L, 0.25f, 0.0f
        ));
        track.getMarkers().add(new CameraTrack.ReplayMarkerData(
                150, 150.0, "Beat Drop", new double[]{10.0, 5.0, -3.0}, new float[]{1.0f, 0.2f, 0.2f}
        ));
        original.setCameraTrack(track);

        CapturedEntity ent = new CapturedEntity();
        ent.markHurt(10);
        ent.markHurt(11);
        ent.markHurt(12);
        ent.markWhiteFlash(20, 0.8f);
        original.getEntities().put("Zombie", ent);

        ParticleTrack particles = new ParticleTrack();
        ParticleTrack.ParticleLifetime lt = new ParticleTrack.ParticleLifetime(
                ParticleTrack.ATLAS_BLOCKS, ParticleTrack.FLAG_TRANSLUCENT, 5);
        lt.addSample(1.0f, 2.0f, 3.0f, 0.1f, 0.25f, 0.0f, 0.0f, 0.25f, 0.25f, 0.8f, 0.6f, 0.4f, 1.0f);
        particles.getParticles().add(lt);
        original.setParticles(particles);

        Path zipPath = tempDir.resolve("test_shot.replay");
        try (var exec = Executors.newSingleThreadExecutor()) {
            ReplayIO.saveReplayZip(zipPath, original, exec).join();
            CompiledReplay loaded = ReplayIO.loadReplayZip(zipPath, exec).join();

            assertEquals(IgriumsReplayExporter.REPLAY_VERSION, loaded.getMeta().getVersion());
            assertEquals(new BlockPos(128, 64, -256), loaded.getMeta().getOrigin());
            assertNotNull(loaded.getCameraTrack());

            CameraTrack loadedTrack = loaded.getCameraTrack();
            assertEquals("flashback", loadedTrack.getSource());
            assertEquals(24.0, loadedTrack.getFps(), 1e-6);
            assertArrayEquals(new int[]{1920, 1080}, loadedTrack.getResolution());
            assertEquals(2, loadedTrack.getFrames().size());
            assertTrue(loadedTrack.getFrames().get(1).frozen());
            assertEquals(55.0f, loadedTrack.getFrames().get(1).fov(), 1e-5f);
            assertEquals(11200L, loadedTrack.getFrames().get(1).timeOfDay());
            assertEquals(1, loadedTrack.getMarkers().size());
            assertEquals("Beat Drop", loadedTrack.getMarkers().getFirst().name());

            CapturedEntity loadedEnt = loaded.getEntities().get("Zombie");
            assertNotNull(loadedEnt);
            assertEquals(1, loadedEnt.getHurtRanges().size());
            assertArrayEquals(new int[]{10, 12}, loadedEnt.getHurtRanges().getFirst());
            assertEquals(1, loadedEnt.getWhiteFlashRanges().size());
            assertArrayEquals(new int[]{20, 20}, loadedEnt.getWhiteFlashRanges().getFirst());

            assertNotNull(loaded.getParticles());
            assertEquals(1, loaded.getParticles().getParticles().size());
            assertEquals(ParticleTrack.ATLAS_BLOCKS, loaded.getParticles().getParticles().getFirst().getAtlas());
            assertEquals(5, loaded.getParticles().getParticles().getFirst().getStartTick());
        }
    }
}
