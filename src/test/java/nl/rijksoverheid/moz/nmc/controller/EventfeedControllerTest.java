package nl.rijksoverheid.moz.nmc.controller;

import static io.restassured.RestAssured.given;
import static nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures.DV_OIN;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.config.LogboekInstelling;
import nl.rijksoverheid.moz.nmc.domain.Bevestiging;
import nl.rijksoverheid.moz.nmc.domain.Cursor;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.helper.Problems;
import nl.rijksoverheid.moz.nmc.repository.BevestigingRepository;
import nl.rijksoverheid.moz.nmc.service.feed.Aanroeplimiet;
import nl.rijksoverheid.moz.nmc.service.feed.Cursorondertekening;
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOntbreektException;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@QuarkusTest
class EventfeedControllerTest {

    private static final String FEED = "/api/nmc/v1/notificaties/events";
    private static final String BEVESTIGING = FEED + "/bevestiging";

    @InjectMock
    Aanroeplimiet aanroeplimiet;

    @Inject
    BevestigingRepository bevestigingRepository;

    @InjectSpy
    LogboekContext logboekContext;

    @Inject
    Cursorondertekening cursorondertekening;

    /** Het logboek staat in dit testprofiel uit; de tests op de betrokkenen zetten het aan. */
    @InjectMock
    LogboekInstelling logboekInstelling;

    @InjectSpy
    Sleutelbeheer sleutelbeheer;

    @Inject
    HashHelper hashHelper;

    @BeforeEach
    void setUp() {
        when(aanroeplimiet.registreer(any())).thenReturn(true);
        TestDatabase.leeg();
    }

    @Test
    void events_metLimietEnCursor_leestVerder() {
        verzondenNotificatie();

        String cursor = given().queryParam("limiet", 2)
                .when()
                .get(FEED)
                .then()
                .statusCode(200)
                .body("events", hasSize(2))
                .extract()
                .path("cursor");
        given().queryParam("cursor", cursor)
                .when()
                .get(FEED)
                .then()
                .statusCode(200)
                .body("events", hasSize(1));
    }

    // Zonder events en zonder cursor is er nog geen positie om terug te geven.
    @Test
    void events_leegLogZonderCursor_geeftGeenCursor() {
        given().when()
                .get(FEED)
                .then()
                .statusCode(200)
                .body("events", hasSize(0))
                .body("cursor", nullValue());
    }

    @Test
    void events_ongeldigeCursor_geeft400ZonderTeZeggenWatEraanMankeert() {
        given().queryParam("cursor", "geen cursor !")
                .when()
                .get(FEED)
                .then()
                .statusCode(400)
                .body("detail", equalTo(EventfeedController.ONGELDIGE_CURSOR_DETAIL));
    }

    // Andere getallen onder de handtekening van een echte cursor: zo probeert iemand de grens van het log te
    // vinden. Onder en boven die grens volgt hetzelfde antwoord, niet 200 tegenover 410.
    @ParameterizedTest
    @ValueSource(strings = {"1:1:1", "1:9223372036854775806:1", "2:1:1"})
    void events_aangepasteCursor_geeft400(String delen) {
        verzondenNotificatie();
        String echt = given().when().get(FEED).then().statusCode(200).extract().path("cursor");
        String aangepast = base64(delen) + echt.substring(echt.indexOf('.'));

        given().queryParam("cursor", aangepast)
                .when()
                .get(FEED)
                .then()
                .statusCode(400)
                .body("detail", equalTo(EventfeedController.ONGELDIGE_CURSOR_DETAIL));
    }

    // Een cursor van vóór de ondertekening vervalt bij de uitrol: de Dienstverlener begint opnieuw.
    @Test
    void events_cursorZonderHandtekeningInDeOudeVorm_geeft410() {
        given().queryParam("cursor", base64("1:1:1"))
                .when()
                .get(FEED)
                .then()
                .statusCode(410)
                .body("type", equalTo(Problems.TYPE_CURSOR_VERVALLEN.toString()))
                .body("detail", equalTo(EventfeedController.CURSOR_VERVALLEN_DETAIL));
    }

    @Test
    void events_geeftEenOndertekendeCursorVoorDezeDienstverlener() {
        verzondenNotificatie();

        String cursor =
                given().when().get(FEED).then().statusCode(200).extract().path("cursor");

        assertEquals(cursor, cursorondertekening.codeer(cursorondertekening.decodeer(cursor, DV_OIN), DV_OIN));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void events_limietOnderEen_geeft400(int limiet) {
        given().queryParam("limiet", limiet).when().get(FEED).then().statusCode(400);
    }

    // Quarkus REST geeft zelf 404 bij een query-parameter die het niet kan omzetten.
    @ParameterizedTest
    @ValueSource(strings = {"abc", "1.5", "2147483648"})
    void events_limietGeenGeheelGetal_geeft400(String limiet) {
        given().queryParam("limiet", limiet)
                .when()
                .get(FEED)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("detail", equalTo("De parameter is geen geldig geheel getal"));
    }

    // %test: nmc.feed.max-pagina=10. Vier verzonden notificaties geven twaalf events.
    @Test
    void events_limietBovenHetMaximum_geeftHetMaximum() {
        for (int i = 0; i < 4; i++) {
            verzondenNotificatie();
        }

        given().queryParam("limiet", 999)
                .when()
                .get(FEED)
                .then()
                .statusCode(200)
                .body("events", hasSize(10));
    }

    @Test
    void events_cursorUitAnderEpoch_geeft410MetEigenType() {
        given().queryParam("cursor", gecodeerd(new Cursor(2, 1, 1)))
                .when()
                .get(FEED)
                .then()
                .statusCode(410)
                .body("type", equalTo(Problems.TYPE_CURSOR_VERVALLEN.toString()));
    }

    // Een ander epoch en een positie boven de jongste transactie geven hetzelfde antwoord, zonder het
    // epoch of de grens van het log te noemen.
    @ParameterizedTest
    @CsvSource({"2, 1", "1, 9223372036854775806"})
    void events_vervallenCursor_noemtDeRedenNiet(int epoch, long transactieId) {
        given().queryParam("cursor", gecodeerd(new Cursor(epoch, transactieId, 1)))
                .when()
                .get(FEED)
                .then()
                .statusCode(410)
                .body("detail", equalTo(EventfeedController.CURSOR_VERVALLEN_DETAIL));
    }

    @Test
    void events_aanroeplimietBereikt_geeft429MetEigenTypeEnRetryAfter() {
        when(aanroeplimiet.registreer(any())).thenReturn(false);
        when(aanroeplimiet.secondenTotVolgendVenster()).thenReturn(17);

        given().when()
                .get(FEED)
                .then()
                .statusCode(429)
                .header("Retry-After", "17")
                .body("type", equalTo(Problems.TYPE_AANROEPLIMIET_OVERSCHREDEN.toString()));
    }

    @Test
    void events_zetBetrokkeneOnbekendVoorHetLogboek() {
        given().when().get(FEED).then().statusCode(200);

        verify(logboekContext).setDataSubjectId("onbekend");
        verify(logboekContext).setDataSubjectType("ONBEKEND");
    }

    /** Twee notificaties aan hetzelfde bedrijf en een aan een burger: twee betrokkenen, elk één keer. */
    @Test
    void events_logboekAan_registreertElkeOntvangerEenKeerAlsBetrokkene() {
        when(logboekInstelling.aan()).thenReturn(true);
        neemCentraalAan("12345678");
        neemCentraalAan("12345678");
        neemDecentraalAan("burger@example.nl");
        clearInvocations(logboekContext);

        given().when().get(FEED).then().statusCode(200).body("events", hasSize(3));

        verify(logboekContext).addSubject(hashHelper.hashIdentifier("12345678"), "KVK");
        verify(logboekContext).addSubject(hashHelper.hashIdentifier("burger@example.nl"), "EMAIL");
        verify(logboekContext, times(2)).addSubject(any(), any());
    }

    /** De notificatie uit de fixture heeft geen sleutel, zoals een notificatie na de wistermijn. */
    @Test
    void events_ontvangerNietMeerTeAchterhalen_registreertOnbekendNaastDeAndere() {
        when(logboekInstelling.aan()).thenReturn(true);
        neemCentraalAan("12345678");
        verzondenNotificatie();
        clearInvocations(logboekContext);

        given().when().get(FEED).then().statusCode(200);

        verify(logboekContext).addSubject(hashHelper.hashIdentifier("12345678"), "KVK");
        verify(logboekContext).addSubject("onbekend", "ONBEKEND");
        verify(logboekContext, times(2)).addSubject(any(), any());
    }

    @Test
    void events_geenOntvangerTeAchterhalen_registreertAlleenOnbekend() {
        when(logboekInstelling.aan()).thenReturn(true);
        verzondenNotificatie();

        given().when().get(FEED).then().statusCode(200);

        verify(logboekContext).setDataSubjectId("onbekend");
        verify(logboekContext, never()).addSubject(any(), any());
    }

    /** De herhaling komt op een pod die de KEK-versie wel kent en registreert dan de juiste betrokkenen. */
    @Test
    void events_kekOntbreekt_geeft503ZonderBetrokkenen() {
        when(logboekInstelling.aan()).thenReturn(true);
        neemCentraalAan("12345678");
        doThrow(new KekOntbreektException("KEK-versie 2 is niet geconfigureerd"))
                .when(sleutelbeheer)
                .ontsleutelOntvanger(any(), any());
        clearInvocations(logboekContext);

        given().when().get(FEED).then().statusCode(503).contentType("application/problem+json");

        verify(logboekContext, never()).addSubject(any(), any());
    }

    /** Zonder logboek is er geen logregel waarvoor de ontvangers ontsleuteld moeten worden. */
    @Test
    void events_logboekUit_ontsleuteltGeenOntvangers() {
        neemCentraalAan("12345678");
        clearInvocations(logboekContext);

        given().when().get(FEED).then().statusCode(200).body("events", hasSize(1));

        verify(sleutelbeheer, never()).ontsleutelOntvanger(any(), any());
        verify(logboekContext, never()).addSubject(any(), any());
    }

    // Het lezen van de cursor en de bevestiging zetten elk de betrokkene.
    @Test
    void bevestiging_zetBetrokkeneOnbekendVoorHetLogboek() {
        verzondenNotificatie();
        String cursor =
                given().when().get(FEED).then().statusCode(200).extract().path("cursor");

        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \"" + cursor + "\"}")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(204);

        verify(logboekContext, times(2)).setDataSubjectId("onbekend");
        verify(logboekContext, times(2)).setDataSubjectType("ONBEKEND");
    }

    @Test
    void bevestiging_schrijftDeCursor() {
        verzondenNotificatie();
        String cursor =
                given().when().get(FEED).then().statusCode(200).extract().path("cursor");

        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \"" + cursor + "\"}")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(204);

        Bevestiging bevestiging = QuarkusTransaction.requiringNew()
                .call(() -> bevestigingRepository.findByIdOptional(NotificatieFixtures.DV_ID))
                .orElseThrow();
        assertEquals(cursor, gecodeerd(bevestiging.getCursor()));
    }

    @Test
    void bevestiging_aanroeplimietBereikt_geeft429MetRetryAfterEnSchrijftNiets() {
        when(aanroeplimiet.registreer(any())).thenReturn(false);
        when(aanroeplimiet.secondenTotVolgendVenster()).thenReturn(17);

        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \"" + gecodeerd(new Cursor(1, 1, 1)) + "\"}")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(429)
                .header("Retry-After", "17")
                .body("type", equalTo(Problems.TYPE_AANROEPLIMIET_OVERSCHREDEN.toString()));

        assertTrue(QuarkusTransaction.requiringNew()
                .call(() -> bevestigingRepository
                        .findByIdOptional(NotificatieFixtures.DV_ID)
                        .isEmpty()));
    }

    @Test
    void bevestiging_zonderOfMetOngeldigeCursor_geeft400_enVervallen_geeft410() {
        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \" \"}")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(400);
        given().contentType(ContentType.JSON).when().put(BEVESTIGING).then().statusCode(400);
        given().contentType(ContentType.JSON)
                .body("null")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(400);
        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \"geen cursor !\"}")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(400)
                .body("detail", equalTo(EventfeedController.ONGELDIGE_CURSOR_DETAIL));
        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \"" + gecodeerd(new Cursor(2, 1, 1)) + "\"}")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(410)
                .body("type", equalTo(Problems.TYPE_CURSOR_VERVALLEN.toString()))
                .body("detail", equalTo(EventfeedController.CURSOR_VERVALLEN_DETAIL));
    }

    @Test
    void bevestiging_aangepasteCursor_geeft400EnSchrijftNiets() {
        String echt = gecodeerd(new Cursor(1, 1, 1));
        String aangepast = base64("1:2:1") + echt.substring(echt.indexOf('.'));

        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \"" + aangepast + "\"}")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(400)
                .body("detail", equalTo(EventfeedController.ONGELDIGE_CURSOR_DETAIL));

        assertTrue(QuarkusTransaction.requiringNew()
                .call(() -> bevestigingRepository
                        .findByIdOptional(NotificatieFixtures.DV_ID)
                        .isEmpty()));
    }

    // Zonder de try om het ontleden werd dit een 500 in plaats van een 410.
    @Test
    void bevestiging_cursorZonderHandtekeningInDeOudeVorm_geeft410EnSchrijftNiets() {
        given().contentType(ContentType.JSON)
                .body("{\"cursor\": \"" + base64("1:1:1") + "\"}")
                .when()
                .put(BEVESTIGING)
                .then()
                .statusCode(410)
                .body("type", equalTo(Problems.TYPE_CURSOR_VERVALLEN.toString()));

        assertTrue(QuarkusTransaction.requiringNew()
                .call(() -> bevestigingRepository
                        .findByIdOptional(NotificatieFixtures.DV_ID)
                        .isEmpty()));
    }

    private String gecodeerd(Cursor cursor) {
        return cursorondertekening.codeer(cursor, DV_OIN);
    }

    private static String base64(String tekst) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(tekst.getBytes(StandardCharsets.UTF_8));
    }

    private static void neemCentraalAan(String kvkNummer) {
        given().contentType(ContentType.JSON)
                .body("""
                        {
                          "identificatieType": "KVK",
                          "identificatieNummer": "%s",
                          "berichtType": "Stuurgroep Agenda",
                          "berichtgegevens": { "naam": "Voorbeeld BV" }
                        }
                        """.formatted(kvkNummer))
                .when()
                .post("/api/nmc/v1/centraal/notificaties")
                .then()
                .statusCode(202);
    }

    private static void neemDecentraalAan(String emailAdres) {
        given().contentType(ContentType.JSON)
                .body("""
                        {
                          "emailAdres": "%s",
                          "berichtType": "Stuurgroep Agenda",
                          "berichtgegevens": { "naam": "Voorbeeld BV" }
                        }
                        """.formatted(emailAdres))
                .when()
                .post("/api/nmc/v1/decentraal/notificaties")
                .then()
                .statusCode(202);
    }

    private UUID verzondenNotificatie() {
        return NotificatieFixtures.verzondenNotificatie(
                        UUID.randomUUID(), OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1))
                .notifyId();
    }
}
