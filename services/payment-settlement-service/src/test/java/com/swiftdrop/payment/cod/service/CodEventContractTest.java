package com.swiftdrop.payment.cod.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.swiftdrop.payment.onlinepayment.service.CancellationEvent;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Payment parses the shared example events in contracts/examples and accepts them, and its event
 * records cover every field the schemas require. A contract change that Payment does not follow fails here.
 */
class CodEventContractTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void merchantCodExampleIsAcceptedByTheValidator() throws Exception {
        CodCollectedEvent event = json.readValue(example("delivery-operations/delivery.cod-collected.json"),
            CodCollectedEvent.class);

        assertThatCode(() -> CodCollectionService.validate(event)).doesNotThrowAnyException();
        assertThat(event.data().merchantId()).isNotNull();
    }

    @Test
    void customerCodExampleIsAcceptedOnlyAsACustomerCollection() throws Exception {
        CodCollectedEvent event = json.readValue(example("delivery-operations/customer-cod.collected.json"),
            CodCollectedEvent.class);

        assertThatCode(() -> CodCollectionService.validate(event, true)).doesNotThrowAnyException();
        // Never as a merchant collection: no merchant, different event type.
        assertThatThrownBy(() -> CodCollectionService.validate(event)).isInstanceOf(InvalidCodEvent.class);
        assertThat(event.data().collectedAmount()).isEqualByComparingTo(event.data().expectedAmount());
    }

    @Test
    void codEventRecordCoversEveryFieldBothSchemasRequire() throws Exception {
        Set<String> recordFields = new HashSet<>();
        Arrays.stream(CodCollectedEvent.Data.class.getRecordComponents()).forEach(c -> recordFields.add(c.getName()));

        for (String schema : new String[] {"cod-collected.schema.json", "customer-cod-collected.schema.json"}) {
            JsonNode data = json.readTree(Files.readString(
                contracts().resolve("events/delivery-operations").resolve(schema)))
                .path("allOf").get(1).path("properties").path("data");
            data.path("required").forEach(field ->
                assertThat(recordFields).as(schema).contains(field.asString()));
        }
    }

    @Test
    void onlineCancellationExampleParsesWithItsRefundTarget() throws Exception {
        CancellationEvent event = CancellationEvent.parse(example("parcel-pricing/parcel.cancelled.json"), json);

        assertThat(event.method()).isEqualTo("ONLINE");
        assertThat(event.paymentId()).isNotNull();
        assertThat(event.target()).isEqualByComparingTo(new BigDecimal("700.00"));
    }

    @Test
    void codCancellationParsesWithNothingToRefund() throws Exception {
        String cod = example("parcel-pricing/parcel.cancelled.json")
            .replace("\"ONLINE\"", "\"COD\"")
            .replace("\"paymentId\": \"c2b7a9e1-5d4f-4e3a-8b2c-1a0f9e8d7c6b\",", "")
            .replace("\"refundAmount\": 700.00", "\"refundAmount\": 0.00");

        CancellationEvent event = CancellationEvent.parse(cod, json);

        assertThat(event.method()).isEqualTo("COD");
        assertThat(event.paymentId()).isNull();
        assertThat(event.target()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void codCancellationThatClaimsARefundIsRejected() throws Exception {
        String invalid = example("parcel-pricing/parcel.cancelled.json")
            .replace("\"ONLINE\"", "\"COD\"")
            .replace("\"paymentId\": \"c2b7a9e1-5d4f-4e3a-8b2c-1a0f9e8d7c6b\",", "");

        assertThatThrownBy(() -> CancellationEvent.parse(invalid, json)).isInstanceOf(IllegalArgumentException.class);
    }

    private static String example(String name) throws Exception {
        return Files.readString(contracts().resolve("examples").resolve(name));
    }

    /** The repository's contracts folder, found from the module directory Maven runs tests in. */
    private static Path contracts() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("contracts").resolve("events"))) {
            dir = dir.getParent();
        }
        assertThat(dir).as("contracts/events folder above the module").isNotNull();
        return dir.resolve("contracts");
    }
}
