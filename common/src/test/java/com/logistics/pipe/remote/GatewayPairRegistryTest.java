package com.logistics.pipe.remote;

import static org.assertj.core.api.Assertions.assertThat;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pairing rules: one hub and one edge per id, in different dimensions.
 *
 * <p>Every case here is a way a pair could go wrong in a way players would notice as items arriving
 * in the wrong base, or as an item shuttling between two gateways forever.
 */
@DisplayName("Gateway pairing")
class GatewayPairRegistryTest {

    private static final ResourceLocation OVERWORLD = ResourceLocation.parse("minecraft:overworld");
    private static final ResourceLocation NETHER = ResourceLocation.parse("minecraft:the_nether");
    private static final ResourceLocation END = ResourceLocation.parse("minecraft:the_end");

    private static final GatewayPos HUB = new GatewayPos(OVERWORLD, new BlockPos(0, 64, 0));
    private static final GatewayPos EDGE = new GatewayPos(NETHER, new BlockPos(0, 64, 0));

    private GatewayPairRegistry registry;

    @BeforeEach
    void setUp() {
        registry = GatewayPairRegistry.get();
        registry.clear();
    }

    private void register(GatewayRole role, GatewayPos where, String pairId) {
        registry.register(new GatewayPairRegistry.Endpoint(role, where, pairId));
    }

    @Test
    @DisplayName("a hub and an edge in different dimensions with one id are linked both ways")
    void registersAndLinksBothDirections() {
        register(GatewayRole.HUB, HUB, "p1");
        register(GatewayRole.EDGE, EDGE, "p1");

        assertThat(registry.counterpartOf(HUB, GatewayRole.HUB)).isNotNull();
        assertThat(registry.counterpartOf(HUB, GatewayRole.HUB).where()).isEqualTo(EDGE);
        assertThat(registry.counterpartOf(EDGE, GatewayRole.EDGE)).isNotNull();
        assertThat(registry.counterpartOf(EDGE, GatewayRole.EDGE).where()).isEqualTo(HUB);
    }

    @Test
    @DisplayName("two hubs with one id are refused, and the first keeps working")
    void duplicateHubIsRejected() {
        GatewayPos otherHub = new GatewayPos(END, new BlockPos(5, 64, 5));

        assertThat(registry
                .register(new GatewayPairRegistry.Endpoint(GatewayRole.HUB, HUB, "p1")))
                .isTrue();
        assertThat(registry
                .register(new GatewayPairRegistry.Endpoint(GatewayRole.HUB, otherHub, "p1")))
                .isFalse();

        assertThat(registry.endpointsOf("p1")).hasSize(1);
        assertThat(registry.endpoint(otherHub)).isNull();
    }

    @Test
    @DisplayName("two edges with one id are refused for the same reason")
    void duplicateEdgeIsRejected() {
        GatewayPos otherEdge = new GatewayPos(END, new BlockPos(5, 64, 5));
        register(GatewayRole.HUB, HUB, "p1");

        assertThat(registry
                .register(new GatewayPairRegistry.Endpoint(GatewayRole.EDGE, EDGE, "p1")))
                .isTrue();
        assertThat(registry
                .register(new GatewayPairRegistry.Endpoint(GatewayRole.EDGE, otherEdge, "p1")))
                .isFalse();
    }

    @Test
    @DisplayName("two gateways in one dimension are not linked -- they would share a network and cycle")
    void sameDimensionPairIsNotLinked() {
        GatewayPos hub = new GatewayPos(OVERWORLD, new BlockPos(0, 64, 0));
        GatewayPos edge = new GatewayPos(OVERWORLD, new BlockPos(40, 64, 0));
        register(GatewayRole.HUB, hub, "p1");
        register(GatewayRole.EDGE, edge, "p1");

        assertThat(registry.safeCounterpart(hub, GatewayRole.HUB)).isNull();
        assertThat(registry.safeCounterpart(edge, GatewayRole.EDGE)).isNull();
        assertThat(registry.counterpartOf(hub, GatewayRole.HUB)).isNull();
    }

    @Test
    @DisplayName("an incomplete pair links to nothing, so neither end transfers")
    void incompletePairDoesNotLink() {
        register(GatewayRole.HUB, HUB, "p1");

        assertThat(registry.counterpartOf(HUB, GatewayRole.HUB)).isNull();
        assertThat(registry.endpointsOf("p1")).hasSize(1);
    }

    @Test
    @DisplayName("an empty pair id links to nothing")
    void emptyPairIdIsNeverLinked() {
        assertThat(registry
                .register(new GatewayPairRegistry.Endpoint(GatewayRole.HUB, HUB, "")))
                .isFalse();
        assertThat(registry.counterpartOf(HUB, GatewayRole.HUB)).isNull();
    }

    @Test
    @DisplayName("different pair ids never see each other, so pairs cannot cross-deliver")
    void distinctPairsStayIsolated() {
        GatewayPos otherEdge = new GatewayPos(END, new BlockPos(1, 64, 1));
        register(GatewayRole.HUB, HUB, "p1");
        register(GatewayRole.EDGE, EDGE, "p1");
        register(GatewayRole.EDGE, otherEdge, "p2");

        assertThat(registry.counterpartOf(HUB, GatewayRole.HUB).where()).isEqualTo(EDGE);
        assertThat(registry.endpointsOf("p2")).hasSize(1);
    }

    @Test
    @DisplayName("removing one end unlinks the other")
    void removalUnlinksTheSurvivor() {
        register(GatewayRole.HUB, HUB, "p1");
        register(GatewayRole.EDGE, EDGE, "p1");

        registry.remove(EDGE);

        assertThat(registry.counterpartOf(HUB, GatewayRole.HUB)).isNull();
        assertThat(registry.endpoint(HUB)).isNotNull();
    }

    @Test
    @DisplayName("re-registering the same gateway twice is idempotent")
    void reRegisterIsIdempotent() {
        register(GatewayRole.HUB, HUB, "p1");
        register(GatewayRole.HUB, HUB, "p1");
        register(GatewayRole.EDGE, EDGE, "p1");

        assertThat(registry.size()).isEqualTo(2);
        assertThat(registry.counterpartOf(HUB, GatewayRole.HUB)).isNotNull();
    }

    @Test
    @DisplayName("moving a gateway to another pair frees its old slot instead of leaving a ghost")
    void changingPairReleasesOldSlot() {
        GatewayPos hub2 = new GatewayPos(OVERWORLD, new BlockPos(9, 64, 9));
        register(GatewayRole.HUB, HUB, "p1");

        // Same position, new id: the p1 slot must not survive holding a stale endpoint.
        register(GatewayRole.HUB, HUB, "p2");
        register(GatewayRole.HUB, hub2, "p1");
        register(GatewayRole.EDGE, EDGE, "p1");

        assertThat(registry.endpoint(HUB).pairId()).isEqualTo("p2");
        assertThat(registry.counterpartOf(hub2, GatewayRole.HUB)).isNotNull();
    }

    @Test
    @DisplayName("linkForTesting lifts only the same-dimension guard, nothing else")
    void linkForTestingLiftsOnlyTheDimensionGuard() {
        GatewayPos hub = new GatewayPos(OVERWORLD, new BlockPos(0, 64, 0));
        GatewayPos edge = new GatewayPos(OVERWORLD, new BlockPos(20, 64, 0));
        register(GatewayRole.HUB, hub, "p1");
        register(GatewayRole.EDGE, edge, "p1");

        assertThat(registry.counterpartOf(hub, GatewayRole.HUB)).isNull();

        registry.linkForTesting(hub);
        registry.linkForTesting(edge);

        assertThat(registry.counterpartOf(hub, GatewayRole.HUB)).isNotNull();
        assertThat(registry.counterpartOf(edge, GatewayRole.EDGE)).isNotNull();

        // Still refuses a missing partner.
        registry.remove(edge);
        assertThat(registry.counterpartOf(hub, GatewayRole.HUB)).isNull();
    }

    @Test
    @DisplayName("a coordinate round-trips through its serialized form, dimension included")
    void gatewayPosRoundTrips() {
        assertThat(GatewayPos.tryParse(HUB.serialize())).isEqualTo(HUB);
        assertThat(HUB.serialize()).isEqualTo("minecraft:overworld/0,64,0");
        assertThat(GatewayPos.tryParse("nonsense")).isNull();
        assertThat(GatewayPos.tryParse("minecraft:overworld/1,2")).isNull();
        assertThat(GatewayPos.tryParse("")).isNull();
        assertThat(GatewayPos.tryParse(null)).isNull();
    }

    @Test
    @DisplayName("the same coordinates in two dimensions are different gateways")
    void sameCoordinatesDifferentDimensionsAreDistinct() {
        GatewayPos inOverworld = new GatewayPos(OVERWORLD, new BlockPos(3, 4, 5));
        GatewayPos inNether = new GatewayPos(NETHER, new BlockPos(3, 4, 5));

        assertThat(inOverworld).isNotEqualTo(inNether);
        register(GatewayRole.HUB, inOverworld, "p1");
        assertThat(registry.endpoint(inNether)).isNull();
    }
}
