package ec.usfq.smartinventory.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Carga los JSON Schema versionados de contracts/schemas y valida eventos contra ellos. */
public final class EventSchemas {

    public static final Path DIR = Path.of("contracts/schemas");

    private EventSchemas() {
    }

    public static Path file(String eventType, int version) {
        return DIR.resolve(eventType + ".v" + version + ".schema.json");
    }

    public static JsonSchema load(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7).getSchema(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Errores de validacion del evento contra el schema de su eventType/schemaVersion (vacio = conforme). */
    public static Set<ValidationMessage> validate(JsonNode event) {
        Path file = file(event.path("eventType").asText(), event.path("schemaVersion").asInt());
        if (!Files.exists(file)) {
            throw new AssertionError("No hay contrato para el evento: " + file);
        }
        return load(file).validate(event);
    }
}
