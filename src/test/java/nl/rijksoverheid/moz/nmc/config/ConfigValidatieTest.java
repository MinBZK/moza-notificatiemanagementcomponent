package nl.rijksoverheid.moz.nmc.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import nl.rijksoverheid.moz.nmc.testhelper.TestConfig;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("unit")
class ConfigValidatieTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Duration WEEK = Duration.ofDays(7);
    private static final long NOTIFY_CONNECT_MS = 2_000;
    private static final long NOTIFY_READ_MS = 10_000;
    private static final URI CHS_URL = URI.create("https://chs.example.nl");
    private static final URI CHS_LINK = URI.create("https://mijnoverheidzakelijk.example.nl/contactgegevens");

    @Test
    void geldigeConfiguratie_start() {
        assertDoesNotThrow(
                () -> validatie(TestConfig.LEASE.minusSeconds(1), TestConfig.verzendbudget(10, 5, 5), WEEK, WEEK));
    }

    @Test
    void timeoutNietKorterDanLease_weigertOpTeStarten() {
        IllegalStateException fout = assertThrows(
                IllegalStateException.class,
                () -> validatie(TestConfig.LEASE, TestConfig.verzendbudget(10, 5, 5), WEEK, WEEK));

        assertTrue(fout.getMessage().contains("nmc.webhook.timeout"), fout.getMessage());
    }

    // De adapter breekt een aanroep af na connect + read, dus die som is de grens; twee keer de
    // read-time-out (120 s) mag dan wel boven de lease liggen.
    @Test
    void notifyGroteReadTimeoutSomNetKorterDanLease_start() {
        assertDoesNotThrow(() -> validatie(2_000, TestConfig.LEASE.toMillis() - 2_001));
    }

    @Test
    void notifyGroteReadTimeoutSomNietKorterDanLease_weigertOpTeStarten() {
        IllegalStateException fout =
                assertThrows(IllegalStateException.class, () -> validatie(2_000, TestConfig.LEASE.toMillis() - 2_000));

        assertTrue(fout.getMessage().contains("quarkus.rest-client.notify.read-timeout"), fout.getMessage());
        assertTrue(fout.getMessage().contains("nmc.taak.lease"), fout.getMessage());
        assertTrue(fout.getMessage().contains("zijn 2000 ms + 118000 ms"), fout.getMessage());
    }

    @Test
    void notifyGroteConnectTimeoutSomNetKorterDanLease_start() {
        assertDoesNotThrow(() -> validatie(TestConfig.LEASE.toMillis() - 10_001, 10_000));
    }

    @Test
    void notifyGroteConnectTimeoutSomNietKorterDanLease_weigertOpTeStarten() {
        IllegalStateException fout = assertThrows(
                IllegalStateException.class, () -> validatie(TestConfig.LEASE.toMillis() - 10_000, 10_000));

        assertTrue(fout.getMessage().contains("zijn 110000 ms + 10000 ms"), fout.getMessage());
    }

    @Test
    void reserveringenSamenMeerDanHetBudget_weigertOpTeStarten() {
        IllegalStateException fout = assertThrows(
                IllegalStateException.class, () -> validatie(TIMEOUT, TestConfig.verzendbudget(10, 6, 5), WEEK, WEEK));

        assertTrue(fout.getMessage().contains("nmc.verzendbudget.tokens-per-minuut"), fout.getMessage());
    }

    @Test
    void bewaartermijnKorterDanWistermijn_weigertOpTeStarten() {
        IllegalStateException fout = assertThrows(
                IllegalStateException.class,
                () -> validatie(TIMEOUT, TestConfig.verzendbudget(10, 5, 5), Duration.ofDays(8), WEEK));

        assertTrue(fout.getMessage().contains("nmc.afleverbewijs.bewaartermijn"), fout.getMessage());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://manager.example.nl/.well-known/jwks.json",
                "http://localhost:8443/jwks.json",
                "http://127.0.0.1:8443/jwks.json"
            })
    void fscIngeschakeldMetAlleWaarden_start(String jwksUrl) {
        assertDoesNotThrow(() -> validatie(TestConfig.fsc(URI.create(jwksUrl))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"jwks-url", "uitgever", "inway-adres", "groep", "dienst"})
    void fscIngeschakeldZonderVerplichteWaarde_weigertOpTeStarten(String ontbrekend) {
        FscConfig fsc = TestConfig.fsc(URI.create("https://manager.example.nl/.well-known/jwks.json"));

        switch (ontbrekend) {
            case "jwks-url" -> when(fsc.jwksUrl()).thenReturn(Optional.empty());
            case "uitgever" -> when(fsc.uitgever()).thenReturn(Optional.empty());
            case "inway-adres" -> when(fsc.inwayAdres()).thenReturn(Optional.empty());
            case "groep" -> when(fsc.groep()).thenReturn(Optional.empty());
            default -> when(fsc.dienst()).thenReturn(Optional.empty());
        }

        IllegalStateException fout = assertThrows(IllegalStateException.class, () -> validatie(fsc));

        assertTrue(fout.getMessage().contains("nmc.fsc." + ontbrekend), fout.getMessage());
    }

    // Een JWKS zonder TLS van een andere machine is onderweg te vervangen.
    @ParameterizedTest
    @ValueSource(strings = {"http://manager.example.nl/.well-known/jwks.json", "http://localhost.example.nl/jwks.json"})
    void fscJwksZonderTlsVanEenAndereMachine_weigertOpTeStarten(String jwksUrl) {
        IllegalStateException fout =
                assertThrows(IllegalStateException.class, () -> validatie(TestConfig.fsc(URI.create(jwksUrl))));

        assertTrue(fout.getMessage().contains("nmc.fsc.jwks-url"), fout.getMessage());
    }

    @Test
    void chsZonderUrl_startZonderTokenEnLink() {
        assertDoesNotThrow(() -> validatie(TestConfig.chs(null, null, null)));
    }

    @Test
    void chsMetUrlTokenEnLink_start() {
        assertDoesNotThrow(() -> validatie(TestConfig.chs(CHS_URL, "token", CHS_LINK)));
    }

    @Test
    void chsMetUrlZonderToken_weigertOpTeStarten() {
        IllegalStateException fout =
                assertThrows(IllegalStateException.class, () -> validatie(TestConfig.chs(CHS_URL, null, CHS_LINK)));

        assertTrue(fout.getMessage().contains("nmc.chs.bearer-token"), fout.getMessage());
    }

    @Test
    void chsMetUrlZonderLink_weigertOpTeStarten() {
        IllegalStateException fout =
                assertThrows(IllegalStateException.class, () -> validatie(TestConfig.chs(CHS_URL, "token", null)));

        assertTrue(fout.getMessage().contains("nmc.chs.link"), fout.getMessage());
    }

    // Het token en de identificatie van de ontvanger gaan naar dit adres.
    @Test
    void chsUrlZonderHttps_weigertOpTeStarten() {
        IllegalStateException fout = assertThrows(
                IllegalStateException.class,
                () -> validatie(TestConfig.chs(URI.create("http://chs.example.nl"), "token", CHS_LINK)));

        assertEquals("nmc.chs.url moet https zijn, is http://chs.example.nl", fout.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8089", "http://127.0.0.1:8089"})
    void chsUrlZonderHttpsOpDeEigenMachine_start(String url) {
        assertDoesNotThrow(() -> validatie(TestConfig.chs(URI.create(url), "token", CHS_LINK)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"contactgegevens", "/contactgegevens", "//mijnoverheidzakelijk.example.nl/contactgegevens"})
    void chsLinkZonderSchema_weigertOpTeStarten(String link) {
        IllegalStateException fout = assertThrows(
                IllegalStateException.class, () -> validatie(TestConfig.chs(CHS_URL, "token", URI.create(link))));

        assertEquals("nmc.chs.link moet een volledig adres zijn, is " + link, fout.getMessage());
    }

    private static ConfigValidatie validatie(
            Duration timeout, VerzendbudgetConfig verzendbudget, Duration wistermijn, Duration bewaartermijn) {
        return new ConfigValidatie(
                TestConfig.taak(),
                TestConfig.webhook(timeout),
                verzendbudget,
                TestConfig.wissen(wistermijn),
                TestConfig.afleverbewijs(bewaartermijn),
                TestConfig.fscUit(),
                TestConfig.notifyClient(NOTIFY_CONNECT_MS, NOTIFY_READ_MS),
                TestConfig.chsUit());
    }

    private static ConfigValidatie validatie(long notifyConnectMs, long notifyReadMs) {
        return new ConfigValidatie(
                TestConfig.taak(),
                TestConfig.webhook(TIMEOUT),
                TestConfig.verzendbudget(10, 5, 5),
                TestConfig.wissen(WEEK),
                TestConfig.afleverbewijs(WEEK),
                TestConfig.fscUit(),
                TestConfig.notifyClient(notifyConnectMs, notifyReadMs),
                TestConfig.chsUit());
    }

    private static ConfigValidatie validatie(FscConfig fsc) {
        return new ConfigValidatie(
                TestConfig.taak(),
                TestConfig.webhook(TIMEOUT),
                TestConfig.verzendbudget(10, 5, 5),
                TestConfig.wissen(WEEK),
                TestConfig.afleverbewijs(WEEK),
                fsc,
                TestConfig.notifyClient(NOTIFY_CONNECT_MS, NOTIFY_READ_MS),
                TestConfig.chsUit());
    }

    private static ConfigValidatie validatie(ChsConfig chs) {
        return new ConfigValidatie(
                TestConfig.taak(),
                TestConfig.webhook(TIMEOUT),
                TestConfig.verzendbudget(10, 5, 5),
                TestConfig.wissen(WEEK),
                TestConfig.afleverbewijs(WEEK),
                TestConfig.fscUit(),
                TestConfig.notifyClient(NOTIFY_CONNECT_MS, NOTIFY_READ_MS),
                chs);
    }
}
