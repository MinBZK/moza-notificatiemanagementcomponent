package nl.rijksoverheid.moz.nmc.client.notifynl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.rest.client.reactive.QuarkusRestClientBuilder;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.net.URI;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.GetMessageDataApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.testhelper.TestConfig;
import org.junit.jupiter.api.Test;

// Over echte HTTP, omdat pas daar blijkt of de body van een foutrespons nog te lezen is.
@QuarkusTest
class NotifyNLFoutmeldingIntegratieTest {

    @TestHTTPResource("/test/notifynl")
    URI basis;

    @Inject
    NotifyNLJwtFactory notifyNLJwtFactory;

    @Inject
    NotifyNLAuthorizationHolder notifyNLAuthorizationHolder;

    @Test
    void verstuurEmail_foutVanNotifyNL_noemtErrorEnMessage() {
        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter("auth").verstuurEmail("burger@example.nl", "template", Map.of()));

        assertTrue(e.getMessage().contains("AuthError: Invalid token: API key not found"), e.getMessage());
    }

    @Test
    void verstuurEmail_andereBody_logtAlleenTypeEnServer() {
        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter("gateway").verstuurEmail("burger@example.nl", "template", Map.of()));

        assertTrue(e.getMessage().contains("text/html"), e.getMessage());
        assertTrue(e.getMessage().contains("server nginx"), e.getMessage());
        assertFalse(e.getMessage().contains("burger@example.nl"), e.getMessage());
    }

    // De grens van de adapter (500 ms) is korter dan de 3 s van het endpoint; zonder grens komt de 403
    // van het endpoint terug.
    @Test
    void verstuurEmail_antwoordNaDeGrens_geldtAlsNietBereikbaar() {
        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter(URI.create(basis + "/traag"), 30_000, 400)
                        .verstuurEmail("burger@example.nl", "template", Map.of()));

        assertEquals(Optional.empty(), e.status());
        assertTrue(e.getMessage().contains("niet bereikbaar"), e.getMessage());
    }

    // De read-time-out van de client (300 ms) gaat af vóór de grens van de adapter (2,5 s) en vóór de
    // 3 s van het endpoint.
    @Test
    void verstuurEmail_readTimeoutVanDeClient_geldtAlsNietBereikbaar() {
        NotifyNLVerzendAdapter adapter = adapter(URI.create(basis + "/traag"), 300, 2_400);

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class, () -> adapter.verstuurEmail("burger@example.nl", "template", Map.of()));

        assertEquals(Optional.empty(), e.status());
        assertTrue(e.getMessage().contains("niet bereikbaar"), e.getMessage());
        assertFalse(String.valueOf(e.getCause().getMessage()).contains("antwoordde niet binnen"), "niet de grens");
    }

    // Op poort 1 luistert niets.
    @Test
    void verstuurEmail_geenVerbinding_geldtAlsNietBereikbaar() {
        NotifyNLVerzendAdapter adapter = adapter(URI.create("http://localhost:1"), 30_000, 30_000);

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class, () -> adapter.verstuurEmail("burger@example.nl", "template", Map.of()));

        assertEquals(Optional.empty(), e.status());
        assertTrue(e.getMessage().contains("niet bereikbaar"), e.getMessage());
    }

    // Ruim boven de duur van een gewoon antwoord, zodat een trage runner geen time-out geeft waar de
    // test een fout van NotifyNL verwacht.
    private NotifyNLVerzendAdapter adapter(String fout) {
        return adapter(URI.create(basis + "/" + fout), 30_000, 30_000);
    }

    private NotifyNLVerzendAdapter adapter(URI adres, long readTimeoutMs, long grensNaVerbindenMs) {
        SendAMessageApi client = QuarkusRestClientBuilder.newBuilder()
                .baseUri(adres)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .build(SendAMessageApi.class);

        GetMessageDataApi navraag = QuarkusRestClientBuilder.newBuilder()
                .baseUri(adres)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .build(GetMessageDataApi.class);

        return new NotifyNLVerzendAdapter(
                client,
                navraag,
                notifyNLJwtFactory,
                notifyNLAuthorizationHolder,
                Optional.of(
                        "niet-voor-productie-00000000-0000-0000-0000-000000000000-11111111-1111-1111-1111-111111111111"),
                TestConfig.notifyClient(100, grensNaVerbindenMs));
    }
}
