package com.logistics.pipe.render.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.core.lib.pipe.PipeShape;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Pipe model resolver appearance variants")
class PipeModelResolverTest {
    @Test
    @DisplayName("powered gold pipe models resolve to powered gold textures")
    void poweredGoldPipe() {
        assertThat(PipeModelResolver.resolve("gold_transport_pipe_core_powered"))
                .containsExactly(new PipeModelResolver.Layer(PipeShape.CORE, "gold_pipe_core_powered", -1));
        assertThat(PipeModelResolver.resolve("gold_transport_pipe_arm_extended_powered"))
                .containsExactly(new PipeModelResolver.Layer(PipeShape.ARM_EXTENDED, "gold_pipe_arm_powered", -1));
    }

    @Test
    @DisplayName("weathered and oxidized copper models resolve to their weathering textures")
    void weatheredCopperPipe() {
        assertThat(PipeModelResolver.resolve("copper_transport_pipe_core_weathered"))
                .containsExactly(new PipeModelResolver.Layer(PipeShape.CORE, "copper_pipe_core_weathered", -1));
        assertThat(PipeModelResolver.resolve("copper_transport_pipe_arm_oxidized"))
                .containsExactly(new PipeModelResolver.Layer(PipeShape.ARM, "copper_pipe_arm_oxidized", -1));
    }

    @Test
    @DisplayName("logistics power overlay and item filter overlay layers are preserved")
    void overlayPipes() {
        List<PipeModelResolver.Layer> logisticsArm = PipeModelResolver.resolve("basic_logistics_pipe_arm");
        assertThat(logisticsArm).extracting(PipeModelResolver.Layer::textureBase)
                .containsExactly("logistics_pipe_arm", "logistics_pipe_arm_overlay");
        assertThat(logisticsArm.get(1).tintIndex()).isZero();

        List<PipeModelResolver.Layer> filterArm = PipeModelResolver.resolve("item_filter_pipe_arm_extended");
        assertThat(filterArm).extracting(PipeModelResolver.Layer::textureBase)
                .containsExactly("filter_pipe_arm", "filter_pipe_overlay");
        assertThat(filterArm.get(0).shape()).isEqualTo(PipeShape.ARM_EXTENDED);
        assertThat(filterArm.get(1).tintIndex()).isZero();
    }

    @Test
    @DisplayName("feature-face models keep feature geometry and textures")
    void featureFacePipe() {
        assertThat(PipeModelResolver.resolve("item_merger_pipe_feature_extended"))
                .containsExactly(new PipeModelResolver.Layer(PipeShape.ARM_EXTENDED, "merger_pipe_feature", -1));
    }
}
