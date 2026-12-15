package com.logistics.neoforge.client.render;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Dynamic pipe texture contract")
class PipeTextureBasesContractTest {
    @Test
    @DisplayName("PipeTextureBases, dynamic_pipe.json, and stitched PNGs match exactly")
    void textureBasesMatchModelAndPngs() {
        JsonObject textures = readModel().getAsJsonObject("textures");
        Set<String> declared = textures.keySet().stream()
                .filter(key -> !key.equals("particle"))
                .collect(Collectors.toSet());
        Set<String> bases = Set.copyOf(PipeTextureBases.ALL);

        assertThat(bases).as("PipeTextureBases.ALL vs dynamic_pipe.json").isEqualTo(declared);
        for (String base : bases) {
            assertThat(textures.get(base).getAsString())
                    .as("dynamic_pipe.json texture reference %s", base)
                    .isEqualTo("logistics:block/pipe/" + base);
            assertThat(resource("/assets/logistics/textures/block/pipe/" + base + ".png"))
                    .as("stitched pipe texture %s", base)
                    .isNotNull();
        }
    }

    private static JsonObject readModel() {
        InputStream stream = resource("/assets/logistics/models/block/pipe/dynamic_pipe.json");
        assertThat(stream).as("dynamic pipe model resource").isNotNull();
        return JsonParser.parseReader(new InputStreamReader(stream)).getAsJsonObject();
    }

    private static InputStream resource(String path) {
        return PipeTextureBasesContractTest.class.getResourceAsStream(path);
    }
}
