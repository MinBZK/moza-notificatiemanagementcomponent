package nl.rijksoverheid.moz.nmc.client.chs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.chs.generated.api.ContactherstellenApi;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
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

    @ParameterizedTest
    @ValueSource(
            strings = {"application/problem+json", "application/problem+json;charset=UTF-8", "Application/Problem+JSON"
            })
    void start_404MetProbleem_gooitProfielNietGevonden(String contentType) {
        when(chsApi.contactherstelStarten(verzoek)).thenThrow(fout(404, contentType));

        assertThrows(ChsProfielNietGevondenException.class, () -> adapter.start(verzoek));
    }

    // Een 404 van een verkeerd adres of een proxy zegt niets over het profiel van de ontvanger.
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"text/html", "application/json", "text/problem+json", "application/*", "*/*", "garbage"})
    void start_404ZonderProbleem_gooitChsException(String contentType) {
        WebApplicationException fout = fout(404, contentType);
        when(chsApi.contactherstelStarten(verzoek)).thenThrow(fout);

        ChsException e = assertThrows(ChsException.class, () -> adapter.start(verzoek));

        assertSame(fout, e.getCause());
        assertEquals("De CHS gaf status 404 terug", e.getMessage());
    }

    @Test
    void start_antwoordZonderContactherstelId_gooitChsException() {
        when(chsApi.contactherstelStarten(verzoek)).thenReturn(new StartContactherstelResponse().alLopend(false));

        ChsException e = assertThrows(ChsException.class, () -> adapter.start(verzoek));

        assertEquals("De CHS gaf een antwoord zonder contactherstelId of alLopend terug", e.getMessage());
    }

    // Zonder alLopend weet de dienstverlener niet of het contactherstel nieuw is.
    @Test
    void start_antwoordZonderAlLopend_gooitChsException() {
        when(chsApi.contactherstelStarten(verzoek))
                .thenReturn(new StartContactherstelResponse().contactherstelId(UUID.randomUUID()));

        ChsException e = assertThrows(ChsException.class, () -> adapter.start(verzoek));

        assertEquals("De CHS gaf een antwoord zonder contactherstelId of alLopend terug", e.getMessage());
    }

    @Test
    void start_leegAntwoord_gooitChsException() {
        when(chsApi.contactherstelStarten(verzoek)).thenReturn(null);

        ChsException e = assertThrows(ChsException.class, () -> adapter.start(verzoek));

        assertEquals("De CHS gaf een antwoord zonder contactherstelId of alLopend terug", e.getMessage());
    }

    // 400 en 401 liggen aan het verzoek of het token van het NMC, 409 kent het contract niet bij starten.
    // Ook met een problem+json-body: alleen bij een 404 betekent die "geen profiel".
    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 409, 500, 503})
    void start_andereFoutstatus_gooitChsException(int status) {
        WebApplicationException fout = fout(status, "application/problem+json");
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

    private static WebApplicationException fout(int status, String contentType) {
        Response.ResponseBuilder response = Response.status(status);

        if (contentType != null) {
            response.header("Content-Type", contentType);
        }

        return new WebApplicationException(response.build());
    }
}
