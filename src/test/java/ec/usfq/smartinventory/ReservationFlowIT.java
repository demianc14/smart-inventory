package ec.usfq.smartinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.usfq.smartinventory.application.ApiException;
import ec.usfq.smartinventory.application.ReplenishmentService;
import ec.usfq.smartinventory.contract.EventSchemas;
import ec.usfq.smartinventory.messaging.ReplenishmentConsumer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import ec.usfq.smartinventory.application.ReservationService;
import ec.usfq.smartinventory.domain.InsufficientStockException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Integracion con PostgreSQL real (Testcontainers). Se ejecuta con `mvn verify` (failsafe).
 * El broker se desactiva: aqui se prueba commit/rollback, outbox, idempotencia y concurrencia.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {"app.outbox.enabled=false", "spring.rabbitmq.listener.simple.auto-startup=false"})
class ReservationFlowIT {

    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", pg::getJdbcUrl);
        r.add("spring.datasource.username", pg::getUsername);
        r.add("spring.datasource.password", pg::getPassword);
    }

    @Autowired ReservationService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReplenishmentConsumer replenishmentConsumer;
    @Autowired ReplenishmentService replenishmentService;
    @Autowired ObjectMapper mapper;
    @Autowired MockMvc mvc;

    private static ReservationService.Command cmd(String sku, String key, int qty) {
        return new ReservationService.Command("test-client", key, sku, "BOD-T", qty, "PEDIDO-1", "req-" + key);
    }

    private void seed(String sku, int physical) {
        jdbc.update("insert into batch (sku, location, lot_code, expires_on, physical) values (?, 'BOD-T', 'L1', current_date + 30, ?)",
                sku, physical);
    }

    private int reserved(String sku) {
        return jdbc.queryForObject("select coalesce(sum(reserved),0) from batch where sku = ?", Integer.class, sku);
    }

    @Test
    void reservationWritesOutboxInTheSameTransaction() {
        seed("IT-OUTBOX", 10);
        var result = service.reserve(cmd("IT-OUTBOX", "key-outbox-1", 4));
        assertEquals(4, reserved("IT-OUTBOX"));
        int events = jdbc.queryForObject(
                "select count(*) from outbox where routing_key = 'inventory.stock-reserved' and payload->'payload'->>'reservationId' = ?",
                Integer.class, result.reservationId().toString());
        assertEquals(1, events);
    }

    @Test
    void rejectedReservationRollsBackEverything() {
        seed("IT-ROLLBACK", 5);
        int outboxBefore = jdbc.queryForObject("select count(*) from outbox", Integer.class);
        assertThrows(InsufficientStockException.class, () -> service.reserve(cmd("IT-ROLLBACK", "key-rb-0001", 6)));
        assertEquals(0, reserved("IT-ROLLBACK"));
        assertEquals(outboxBefore, jdbc.queryForObject("select count(*) from outbox", Integer.class));
        // la clave de idempotencia tambien se revirtio: el cliente puede reintentar con una cantidad valida
        assertEquals(3, service.reserve(cmd("IT-ROLLBACK", "key-rb-0001", 3)).quantity());
    }

    @Test
    void sameIdempotencyKeyDoesNotDuplicateReservation() {
        seed("IT-IDEM", 10);
        var first = service.reserve(cmd("IT-IDEM", "key-idem-001", 5));
        var second = service.reserve(cmd("IT-IDEM", "key-idem-001", 5));
        assertEquals(first.reservationId(), second.reservationId());
        assertTrue(second.replay());
        assertEquals(5, reserved("IT-IDEM"));
        var ex = assertThrows(ApiException.class, () -> service.reserve(cmd("IT-IDEM", "key-idem-001", 6)));
        assertEquals(422, ex.status());
    }

    @Test
    void concurrentReservationsNeverOversell() throws Exception {
        seed("IT-CONC", 100);
        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        AtomicInteger ok = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final String key = "key-conc-" + String.format("%03d", i);
            Callable<Object> task = () -> {
                try {
                    service.reserve(cmd("IT-CONC", key, 3));
                    ok.incrementAndGet();
                } catch (InsufficientStockException expected) {
                    // esperado cuando el stock se agota
                }
                return null;
            };
            futures.add(pool.submit(task));
        }
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();
        assertEquals(33, ok.get(), "100 unidades / 3 por reserva = 33 reservas exitosas");
        assertEquals(99, reserved("IT-CONC"));
    }

    private JsonNode lastOutboxEvent(String routingKey, String sku) throws Exception {
        String json = jdbc.queryForObject("""
                select payload::text from outbox where routing_key = ? and payload->'payload'->>'sku' = ?
                order by occurred_at desc limit 1""", String.class, routingKey, sku);
        return mapper.readTree(json);
    }

    private static void assertConforms(JsonNode event) {
        var errors = EventSchemas.validate(event);
        assertTrue(errors.isEmpty(), event.path("eventType").asText() + " no cumple su schema: " + errors);
    }

    /**
     * Contrato de eventos con datos reales: los eventos que el codigo escribe en la Outbox cumplen
     * contracts/schemas; entregar dos veces el mismo evento al consumidor no duplica la sugerencia (US-03).
     */
    @Test
    void producedEventsConformToContractsAndRedeliveryDoesNotDuplicateSuggestion() throws Exception {
        String sku = "IT-EVT";
        seed(sku, 25);
        jdbc.update("insert into reorder_config (sku, reorder_point, target_level, supplier) values (?, 20, 100, 'PROV-IT')", sku);
        service.reserve(cmd(sku, "key-evt-0001", 10));

        JsonNode reserved = lastOutboxEvent("inventory.stock-reserved", sku);
        assertConforms(reserved);

        Message msg = new Message(mapper.writeValueAsBytes(reserved), new MessageProperties());
        replenishmentConsumer.onMessage(msg);
        replenishmentConsumer.onMessage(msg);   // re-entrega (al-menos-una-vez)
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from replenishment_suggestion where sku = ? and status = 'OPEN'", Integer.class, sku));

        JsonNode opened = lastOutboxEvent("replenishment.suggestion-opened", sku);
        assertConforms(opened);
        assertEquals(reserved.path("correlationId").asText(), opened.path("correlationId").asText(),
                "el correlationId se propaga del evento origen al derivado");

        UUID suggestionId = UUID.fromString(opened.path("payload").path("suggestionId").asText());
        replenishmentService.approve(suggestionId, "it-purchasing", "req-approve-it");
        assertConforms(lastOutboxEvent("replenishment.suggestion-approved", sku));
    }

    /** Regresion DAST Z-01: errores del cliente no se reportan como 500; Z-02..Z-04: cabeceras de seguridad. */
    @Test
    void clientErrorsAreNot500AndCarrySecurityHeaders() throws Exception {
        String problem = "application/problem+json";
        mvc.perform(get("/no-existe").header("X-Api-Key", "dev-ops-key"))
                .andExpect(status().isNotFound()).andExpect(content().contentTypeCompatibleWith(problem))
                .andExpect(jsonPath("$.requestId").exists());
        mvc.perform(delete("/api/v1/inventory").header("X-Api-Key", "dev-ops-key"))
                .andExpect(status().isMethodNotAllowed()).andExpect(header().exists("Allow"));
        mvc.perform(post("/api/v1/reservations").header("X-Api-Key", "dev-fulfillment-key")
                        .header("Idempotency-Key", "key-415-test").contentType("text/plain").content("x"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(get("/api/v1/inventory"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Cross-Origin-Resource-Policy", "same-origin"));
    }
}
