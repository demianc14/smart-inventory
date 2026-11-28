package ec.usfq.smartinventory.messaging;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Sobre comun de todos los eventos (ver contracts/schemas/*.v1.schema.json y contracts/asyncapi.yaml). */
public record EventEnvelope(UUID eventId, String eventType, int schemaVersion, Instant occurredAt,
                            String correlationId, String producer, Map<String, Object> payload) {
}
