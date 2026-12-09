package nl.rijksoverheid.moz.nmc.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.quarkus.jackson.ObjectMapperCustomizer;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Laat de REST-laag een UUID alleen lezen uit de vorm van 36 tekens, met hoofd- of kleine letters. Jackson
 * leest zelf ook 24 tekens base64 als UUID; dan neemt het NMC een referentieId aan die de Dienstverlener
 * niet als UUID bedoelde en geeft het een andere waarde terug dan hij stuurde.
 */
@Singleton
public class StrikteUuid implements ObjectMapperCustomizer {

    private static final Pattern VORM =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    @Override
    public void customize(ObjectMapper objectMapper) {
        objectMapper.registerModule(new SimpleModule().addDeserializer(UUID.class, new Deserializer()));
    }

    private static final class Deserializer extends StdScalarDeserializer<UUID> {

        Deserializer() {
            super(UUID.class);
        }

        @Override
        public UUID deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            // Leeg bij een object of een lijst; een getal komt als tekst en valt op de vorm af.
            String tekst = parser.getValueAsString();

            if (tekst == null || !VORM.matcher(tekst).matches()) {
                throw context.weirdStringException(String.valueOf(tekst), UUID.class, "geen UUID van 36 tekens");
            }

            return UUID.fromString(tekst);
        }
    }
}
