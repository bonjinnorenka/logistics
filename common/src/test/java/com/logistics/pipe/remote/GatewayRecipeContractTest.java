package com.logistics.pipe.remote;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.logistics.test.RecipeJson;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins the shipped recipes and the resource files that make the gateways usable in survival.
 *
 * <p>These are contracts, not decoration: a recipe pointing at an unregistered id, a model naming a
 * texture that does not exist, or a translation key with no entry fails silently in game — the block
 * renders as a missing texture or the screen shows a raw key. Reading the files is the only way to
 * catch that without a client.
 */
@DisplayName("Gateway recipes and resources")
class GatewayRecipeContractTest {

    private static JsonObject loadJson(String path) throws IOException {
        try (InputStream stream = GatewayRecipeContractTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(stream).as("resource on the test classpath: %s", path).isNotNull();
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }

    @Test
    @DisplayName("the hub gateway is crafted from logistics pipes, diamonds and ender pearls")
    void hubRecipeUsesTheRemoteParts() throws IOException {
        JsonObject recipe = loadJson("data/logistics/recipe/pipe/hub_gateway.json");

        assertThat(recipe.get("type").getAsString()).isEqualTo("minecraft:crafting_shaped");
        List<String> pattern =
                recipe.getAsJsonArray("pattern").asList().stream().map(e -> e.getAsString()).toList();
        assertThat(pattern).containsExactly("DED", "VCV", "DED");

        JsonObject key = recipe.getAsJsonObject("key");
        assertThat(RecipeJson.ingredient(key.get("D"))).isEqualTo("minecraft:diamond");
        assertThat(RecipeJson.ingredient(key.get("E"))).isEqualTo("minecraft:ender_pearl");
        assertThat(RecipeJson.ingredient(key.get("V"))).isEqualTo("logistics:pipe/provider_logistics_pipe");
        assertThat(RecipeJson.ingredient(key.get("C"))).isEqualTo("logistics:pipe/crafting_logistics_pipe");

        assertThat(recipe.getAsJsonObject("result").get("id").getAsString())
                .isEqualTo("logistics:pipe/hub_gateway");
    }

    @Test
    @DisplayName("the edge gateway uses gold gears, diamonds, pearls and a requester pipe")
    void edgeRecipeIsTheCheaperEnd() throws IOException {
        JsonObject recipe = loadJson("data/logistics/recipe/pipe/edge_gateway.json");

        assertThat(recipe.get("type").getAsString()).isEqualTo("minecraft:crafting_shaped");
        List<String> pattern =
                recipe.getAsJsonArray("pattern").asList().stream().map(e -> e.getAsString()).toList();
        assertThat(pattern).containsExactly("GEG", "DQD", "GEG");

        JsonObject key = recipe.getAsJsonObject("key");
        assertThat(RecipeJson.ingredient(key.get("G"))).isEqualTo("#c:gears/gold");
        assertThat(RecipeJson.ingredient(key.get("E"))).isEqualTo("minecraft:ender_pearl");
        assertThat(RecipeJson.ingredient(key.get("D"))).isEqualTo("minecraft:diamond");
        assertThat(RecipeJson.ingredient(key.get("Q"))).isEqualTo("logistics:pipe/requester_logistics_pipe");

        assertThat(recipe.getAsJsonObject("result").get("id").getAsString())
                .isEqualTo("logistics:pipe/edge_gateway");
    }

    @Test
    @DisplayName("both gateways have a block model, a blockstate, an item model and a drop")
    void everyModelPointsAtAnExistingTexture() throws IOException {
        for (String name : List.of("hub_gateway", "edge_gateway")) {
            JsonObject blockModel = loadJson("assets/logistics/models/block/pipe/" + name + ".json");
            assertThat(blockModel.getAsJsonObject("textures").get("all").getAsString())
                    .as("%s block model texture", name)
                    .isEqualTo("logistics:block/pipe/" + name);

            JsonObject blockstate = loadJson("assets/logistics/blockstates/pipe/" + name + ".json");
            assertThat(blockstate.getAsJsonObject("variants").getAsJsonObject("").get("model").getAsString())
                    .isEqualTo("logistics:block/pipe/" + name);

            JsonObject itemModel = loadJson("assets/logistics/models/item/pipe/" + name + ".json");
            assertThat(itemModel.get("parent").getAsString()).isEqualTo("logistics:block/pipe/" + name);

            JsonObject loot = loadJson("data/logistics/loot_table/blocks/pipe/" + name + ".json");
            String dropped = loot.getAsJsonArray("pools")
                    .get(0)
                    .getAsJsonObject()
                    .getAsJsonArray("entries")
                    .get(0)
                    .getAsJsonObject()
                    .get("name")
                    .getAsString();
            assertThat(dropped).as("%s drops itself", name).isEqualTo("logistics:pipe/" + name);
        }
    }

    @Test
    @DisplayName("every gateway screen key exists in English and Japanese")
    void screenKeysAreTranslatedInBothLanguages() throws IOException {
        JsonObject english = loadJson("assets/logistics/lang/en_us.json");
        JsonObject japanese = loadJson("assets/logistics/lang/ja_jp.json");

        List<String> required = List.of(
                "screen.logistics.hub_gateway",
                "screen.logistics.edge_gateway",
                "gui.logistics.gateway.pair_id",
                "gui.logistics.gateway.partner.none",
                "gui.logistics.gateway.state.linked",
                "gui.logistics.gateway.state.unlinked",
                "gui.logistics.gateway.tab.order",
                "gui.logistics.gateway.tab.restock",
                "gui.logistics.gateway.tab.collect",
                "gui.logistics.gateway.orders",
                "gui.logistics.gateway.order",
                "gui.logistics.gateway.collect",
                "gui.logistics.gateway.restock.add",
                "gui.logistics.gateway.reason.no_pair",
                "gui.logistics.gateway.reason.order_in_flight",
                "gui.logistics.gateway.reason.order_still_active",
                "gui.logistics.gateway.result.order_placed");

        for (String key : required) {
            assertThat(english.has(key)).as("en_us has %s", key).isTrue();
            assertThat(japanese.has(key)).as("ja_jp has %s", key).isTrue();
        }

        // The order state labels are generated from the enum, so a missing one would show as a key.
        for (RemoteOrder.State state : RemoteOrder.State.values()) {
            String key = "gui.logistics.gateway.order." + state.name().toLowerCase(java.util.Locale.ROOT);
            assertThat(english.has(key)).as("en_us has %s", key).isTrue();
            assertThat(japanese.has(key)).as("ja_jp has %s", key).isTrue();
        }

        // Same for the restock statuses the edge displays per row.
        for (RemoteRestocker.OrderStatus state : RemoteRestocker.OrderStatus.values()) {
            String key = "gui.logistics.gateway.restock." + state.name().toLowerCase(java.util.Locale.ROOT);
            assertThat(english.has(key)).as("en_us has %s", key).isTrue();
            assertThat(japanese.has(key)).as("ja_jp has %s", key).isTrue();
        }
    }
}
