package nl.rijksoverheid.moz.nmc.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class StrikteUuidTest {

    private static final UUID VERWACHT = UUID.fromString("3f1a2b4c-5d6e-4f70-8a9b-0c1d2e3f4a5b");

    private final ObjectMapper mapper = mapper();

    @ParameterizedTest
    @ValueSource(
            strings = {
                "3f1a2b4c-5d6e-4f70-8a9b-0c1d2e3f4a5b",
                "3F1A2B4C-5D6E-4F70-8A9B-0C1D2E3F4A5B",
                "3f1a2B4C-5d6e-4F70-8a9b-0c1d2e3f4A5B"
            })
    void uuidVan36Tekens_inHoofdOfKleineLetters_wordtDezelfdeUuid(String tekst) throws JsonProcessingException {
        assertEquals(VERWACHT, mapper.readValue("\"" + tekst + "\"", UUID.class));
    }

    // Jackson leest de eerste twee zelf als UUID: 24 tekens base64 en 32 hexadecimale tekens zonder streepjes.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "\"AAAAAAAAAAAAAAAAAAAAAA==\"",
                "\"3f1a2b4c5d6e4f708a9b0c1d2e3f4a5b\"",
                "\"3f1a2b4c-5d6e-4f70-8a9b-0c1d2e3f4a5\"",
                "\"3f1a2b4c-5d6e-4f70-8a9b-0c1d2e3f4a5bb\"",
                "\"3f1a2b4c-5d6e-4f70-8a9b-0c1d2e3f4a5g\"",
                "\"3f1a2b4c5-d6e-4f70-8a9b-0c1d2e3f4a5b\"",
                "\" 3f1a2b4c-5d6e-4f70-8a9b-0c1d2e3f4a5b\"",
                "\"\"",
                "12345",
                "{}",
                "[]"
            })
    void andereVormDanEenUuidVan36Tekens_wordtGeweigerd(String json) {
        assertThrows(InvalidFormatException.class, () -> mapper.readValue(json, UUID.class));
    }

    // Een ontbrekende waarde is geen fout van de vorm; dat het veld verplicht is, bewaakt de validatie.
    @Test
    void jsonNull_blijftLeeg() throws JsonProcessingException {
        assertNull(mapper.readValue("null", UUID.class));
    }

    private static ObjectMapper mapper() {
        ObjectMapper mapper = new ObjectMapper();
        new StrikteUuid().customize(mapper);

        return mapper;
    }
}
