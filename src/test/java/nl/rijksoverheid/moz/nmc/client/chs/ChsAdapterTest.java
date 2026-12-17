package nl.rijksoverheid.moz.nmc.client.chs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.chs.generated.api.ContactherstellenApi;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class ChsAdapterTest {

    private final StartContactherstelRequest verzoek = new StartContactherstelRequest().identificatieNummer("12345678");

    private ContactherstellenApi chsApi;
    private ChsAdapter adapter;

    @BeforeEach
    void setUp() {
        chsApi = mock(ContactherstellenApi.class);
        adapter = new ChsAdapter(chsApi);
    }

    @Test
    void start_succes_geeftHetAntwoordVanDeChsTerug() {
        StartContactherstelResponse antwoord = new StartContactherstelResponse()
                .contactherstelId(UUID.randomUUID())
                .alLopend(true);
        when(chsApi.contactherstelStarten(verzoek)).thenReturn(antwoord);

        assertSame(antwoord, adapter.start(verzoek));
    }

    @Test
    void start_404_gooitProfielNietGevonden() {
        when(chsApi.contactherstelStarten(verzoek)).thenThrow(new WebApplicationException(404));

        assertThrows(ChsProfielNietGevondenException.class, () -> adapter.start(verzoek));
    }

    // 400 en 401 liggen aan het verzoek of het token van het NMC, 409 kent het contract niet bij starten.
    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 409, 500, 503})
    void start_andereFoutstatus_gooitChsException(int status) {
        WebApplicationException fout = new WebApplicationException(status);
        when(chsApi.contactherstelStarten(verzoek)).thenThrow(fout);

        ChsException e = assertThrows(ChsException.class, () -> adapter.start(verzoek));

        assertSame(fout, e.getCause());
        assertEquals("De CHS gaf status " + status + " terug", e.getMessage());
    }

    @Test
    void start_verbindingsfout_gooitChsException() {
        ProcessingException fout = new ProcessingException("verbinding geweigerd");
        when(chsApi.contactherstelStarten(verzoek)).thenThrow(fout);

        ChsException e = assertThrows(ChsException.class, () -> adapter.start(verzoek));

        assertSame(fout, e.getCause());
        assertEquals("De CHS was niet bereikbaar", e.getMessage());
    }
}
