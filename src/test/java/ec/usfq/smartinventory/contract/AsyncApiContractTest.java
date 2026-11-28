package ec.usfq.smartinventory.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import ec.usfq.smartinventory.config.RabbitConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Contrato de eventos: contracts/asyncapi.yaml debe coincidir con la topologia real (RabbitConfig) y cada mensaje
 * debe apuntar a un JSON Schema existente, valido y coherente con su nombre. Evita cambios silenciosos del contrato.
 */
class AsyncApiContractTest {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode asyncApi() throws Exception {
        return YAML.readTree(Path.of("contracts/asyncapi.yaml").toFile());
    }

    @Test
    void isAsyncApi3() throws Exception {
        assertEquals("3.0.0", asyncApi().path("asyncapi").asText());
    }

    @Test
    void routingKeysAndQueuesMatchRabbitConfig() throws Exception {
        Set<String> addresses = new HashSet<>();
        asyncApi().path("channels").forEach(c -> addresses.add(c.path("address").asText()));
        assertEquals(Set.of(RabbitConfig.STOCK_RESERVED, RabbitConfig.SUGGESTION_OPENED, RabbitConfig.SUGGESTION_APPROVED,
                RabbitConfig.DASHBOARD_Q, RabbitConfig.REPLENISHMENT_Q), addresses);
        asyncApi().path("channels").forEach(c -> {
            JsonNode ex = c.path("bindings").path("amqp").path("exchange");
            if (!ex.isMissingNode()) {
                assertEquals(RabbitConfig.EVENTS_EXCHANGE, ex.path("name").asText());
            }
        });
    }

    @Test
    void everyMessageReferencesAValidSchemaForItsEventType() throws Exception {
        var messages = asyncApi().path("components").path("messages");
        assertFalse(messages.isEmpty());
        for (Map.Entry<String, JsonNode> m : (Iterable<Map.Entry<String, JsonNode>>) messages::fields) {
            String name = m.getValue().path("name").asText();
            Path file = Path.of("contracts").resolve(m.getValue().path("payload").path("schema").path("$ref").asText())
                    .normalize();
            assertTrue(Files.exists(file), m.getKey() + ": no existe " + file);
            assertEquals(EventSchemas.file(name, 1).normalize(), file, "nombre de archivo != eventType.v1");

            JsonNode schema = JSON.readTree(file.toFile());
            var metaErrors = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7)
                    .getSchema(java.net.URI.create("http://json-schema.org/draft-07/schema#")).validate(schema);
            assertTrue(metaErrors.isEmpty(), file + " no es JSON Schema draft-07 valido: " + metaErrors);
            assertEquals(name, schema.path("properties").path("eventType").path("const").asText());
            for (String f : new String[] {"eventId", "eventType", "schemaVersion", "occurredAt", "correlationId",
                    "producer", "payload"}) {
                assertTrue(schema.path("required").toString().contains("\"" + f + "\""), file + " no exige " + f);
            }
        }
    }
}
