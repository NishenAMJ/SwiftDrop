package com.swiftdrop.delivery.courier.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.swiftdrop.delivery.courier.domain.Courier;
import com.swiftdrop.delivery.courier.domain.DeliveryAssignment;
import com.swiftdrop.delivery.courier.domain.ProofOfDelivery;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The COD events written to the outbox must match the shared schemas in contracts/events, which is
 * what Payment & Settlement parses. Reads the real schema files so a change on either side fails here.
 */
class CodEventContractTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final OutboxEventRepository outbox = mock(OutboxEventRepository.class);
    private final DeliveryEventRecorder recorder = new DeliveryEventRecorder(outbox, json);

    @Test
    void merchantCashCollectionMatchesTheCodCollectedContract() throws Exception {
        UUID merchant = UUID.randomUUID();
        OutboxEvent event = record(merchant);

        assertThat(event.getExchange()).isEqualTo("swiftdrop.delivery-operations");
        assertThat(event.getRoutingKey()).isEqualTo("delivery.cod-collected");
        JsonNode envelope = json.readTree(event.getPayload());
        assertEnvelope(envelope, "delivery.cod-collected");
        assertDataMatches(envelope.path("data"), "delivery-operations/cod-collected.schema.json");
        assertThat(envelope.path("data").path("merchantId").asString()).isEqualTo(merchant.toString());
    }

    @Test
    void customerCashCollectionMatchesTheCustomerCodContract() throws Exception {
        OutboxEvent event = record(null);

        assertThat(event.getRoutingKey()).isEqualTo("customer-cod.collected");
        JsonNode envelope = json.readTree(event.getPayload());
        assertEnvelope(envelope, "customer-cod.collected");
        assertDataMatches(envelope.path("data"), "delivery-operations/customer-cod-collected.schema.json");
        assertThat(envelope.path("data").has("merchantId")).isFalse();
        assertThat(envelope.path("data").path("currency").asString()).isEqualTo("LKR");
    }

    @Test
    void codEventsAreTheOnesThePublisherRefusesToDrop() {
        assertThat(OutboxPublisher.MUST_BE_ROUTED)
                .containsExactlyInAnyOrder("delivery.cod-collected", "customer-cod.collected");
    }

    private OutboxEvent record(UUID merchantId) {
        Courier courier = mock(Courier.class);
        when(courier.getId()).thenReturn(UUID.randomUUID());
        DeliveryAssignment assignment = mock(DeliveryAssignment.class);
        when(assignment.getParcelId()).thenReturn(UUID.randomUUID());
        when(assignment.getParcelReference()).thenReturn("SWD-2026-000123");
        when(assignment.getPricingSnapshotId()).thenReturn("SNP-1A2B3C4D5E6F7A8B");
        when(assignment.getMerchantId()).thenReturn(merchantId);
        when(assignment.getCourier()).thenReturn(courier);
        when(assignment.getCodAmount()).thenReturn(new BigDecimal("2500.00"));
        when(assignment.getCurrency()).thenReturn("LKR");
        ProofOfDelivery proof = mock(ProofOfDelivery.class);
        when(proof.getId()).thenReturn(UUID.randomUUID());
        when(proof.getCollectedAmount()).thenReturn(new BigDecimal("2500.00"));

        recorder.cashCollected(assignment, proof, Instant.parse("2026-11-21T11:42:10Z"));

        ArgumentCaptor<OutboxEvent> saved = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outbox).save(saved.capture());
        return saved.getValue();
    }

    private static void assertEnvelope(JsonNode envelope, String eventType) {
        assertThat(envelope.path("eventType").asString()).isEqualTo(eventType);
        assertThat(envelope.path("version").asInt()).isEqualTo(1);
        assertThat(envelope.path("producer").asString()).isEqualTo("delivery-operations-service");
        assertThat(UUID.fromString(envelope.path("eventId").asString())).isNotNull();
        assertThat(Instant.parse(envelope.path("occurredAt").asString())).isNotNull();
    }

    /** Every required field present, and no field the schema does not allow (additionalProperties: false). */
    private void assertDataMatches(JsonNode data, String schemaFile) throws Exception {
        JsonNode schema = json.readTree(Files.readString(contracts().resolve("events").resolve(schemaFile)));
        JsonNode dataSchema = schema.path("allOf").get(1).path("properties").path("data");

        Set<String> present = new HashSet<>(data.propertyNames());
        Set<String> required = new HashSet<>();
        dataSchema.path("required").forEach(field -> required.add(field.asString()));
        Set<String> allowed = new HashSet<>(dataSchema.path("properties").propertyNames());

        assertThat(present).as("required fields of " + schemaFile).containsAll(required);
        assertThat(allowed).as("fields allowed by " + schemaFile).containsAll(present);
        assertThat(data.path("trackingNumber").asString()).matches("^SWD-[0-9]{4}-[0-9]{6,}$");
        assertThat(data.path("paymentMethod").asString()).isEqualTo("COD");
        assertThat(data.path("expectedAmount").decimalValue()).isEqualByComparingTo("2500.00");
        assertThat(data.path("collectedAmount").decimalValue()).isEqualByComparingTo("2500.00");
    }

    /** The repository's contracts folder, found from the module directory Maven runs tests in. */
    static Path contracts() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("contracts").resolve("events"))) {
            dir = dir.getParent();
        }
        assertThat(dir).as("contracts/events folder above the module").isNotNull();
        return dir.resolve("contracts");
    }
}
