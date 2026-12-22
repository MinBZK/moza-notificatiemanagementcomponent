package nl.rijksoverheid.moz.nmc.controller;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.client.chs.generated.api.ContactherstellenApi;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

@QuarkusTest
class ContactherstelControllerTest {

    private static final String PAD = "/api/nmc/v1/contactherstellen";
    private static final String PAD_MET_ID = PAD + "/{contactherstelId}";
    private static final UUID CONTACTHERSTEL_ID = UUID.fromString("3f0e7a52-6f0b-4d0e-9d8c-1c2b3a4d5e6f");

    @InjectSpy
    LogboekContext logboekContext;

    @InjectMock
    @RestClient
    ContactherstellenApi chsApi;

    @Inject
    HashHelper hashHelper;

    @Inject
    DvProvider dvProvider;

    @Inject
    EntityManager entityManager;

    // Een notificatie van de dienstverlener uit de migratie, die bij uitgeschakelde FSC elke aanroep doet.
    private final UUID notificatieId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        QuarkusTransaction.requiringNew()
                .run(() -> NotificatieFixtures.voegNotificatieToe(
                        entityManager, notificatieId, NotificatieStatus.VERZONDEN, null));
        when(chsApi.contactherstelStarten(any()))
                .thenReturn(new StartContactherstelResponse()
                        .contactherstelId(CONTACTHERSTEL_ID)
                        .alLopend(false));
    }

    @AfterEach
    void ruimOp() {
        QuarkusTransaction.requiringNew()
                .run(() -> NotificatieFixtures.verwijderNotificatie(entityManager, notificatieId));
    }

    @ParameterizedTest
    @CsvSource({"niet-bezorgbaar, kennisgeving", "bezorgstatus-onbekend, attendering"})
    void contactherstelStarten_geldigeAanvraag_zetDoorNaarDeChsEnGeeftHaarAntwoord(
            String notificatieStatus, String berichtsoort) {
        Map<String, Object> aanvraag = geldigeStartAanvraag();
        aanvraag.put("notificatieStatus", notificatieStatus);
        aanvraag.put("berichtsoort", berichtsoort);

        given().contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post(PAD)
                .then()
                .statusCode(202)
                .contentType(ContentType.JSON)
                .header("API-Version", equalTo("0.3.0"))
                .body("contactherstelId", equalTo(CONTACTHERSTEL_ID.toString()))
                .body("alLopend", equalTo(false));

        StartContactherstelRequest verzoek = verzoekAanDeChs();
        assertEquals("KVK", verzoek.getIdentificatieType().value());
        assertEquals("12345678", verzoek.getIdentificatieNummer());
        assertEquals("ontvanger@example.nl", verzoek.getEmailAdres());
        assertEquals(aanvraag.get("notificatieId"), verzoek.getNotificatieId().toString());
        assertEquals(berichtsoort, verzoek.getBerichtsoort().value());
        assertEquals(notificatieStatus, verzoek.getNotificatieStatus().value());
    }

    // De dienstverlener van de aanroep is bij uitgeschakelde FSC-controle die uit de migratie.
    @Test
    void contactherstelStarten_geldigeAanvraag_geeftDeDienstverlenerAlsOrganisatieMee() {
        given().contentType(ContentType.JSON)
                .body(geldigeStartAanvraag())
                .when()
                .post(PAD)
                .then()
                .statusCode(202);

        StartContactherstelRequest verzoek = verzoekAanDeChs();
        assertEquals("00000000000000000000", verzoek.getOrganisatie().getOin());
        assertEquals("Geconfigureerde dienstverlener", verzoek.getOrganisatie().getNaam());
        assertEquals(
                URI.create("https://mijnoverheidzakelijk.example.nl/contactgegevens"),
                verzoek.getOrganisatie().getLink());
    }

    @Test
    void contactherstelStarten_alLopend_geeftHetLopendeContactherstelTerug() {
        when(chsApi.contactherstelStarten(any()))
                .thenReturn(new StartContactherstelResponse()
                        .contactherstelId(CONTACTHERSTEL_ID)
                        .alLopend(true));

        given().contentType(ContentType.JSON)
                .body(geldigeStartAanvraag())
                .when()
                .post(PAD)
                .then()
                .statusCode(202)
                .body("contactherstelId", equalTo(CONTACTHERSTEL_ID.toString()))
                .body("alLopend", equalTo(true));
    }

    @Test
    void contactherstelStarten_geldigeAanvraag_zetGehashteOntvangerAlsBetrokkene() {
        given().contentType(ContentType.JSON)
                .body(geldigeStartAanvraag())
                .when()
                .post(PAD)
                .then()
                .statusCode(202);

        verify(logboekContext).setDataSubjectId(hashHelper.hashIdentifier("12345678"));
        verify(logboekContext, never()).setDataSubjectId("12345678");
        verify(logboekContext).setDataSubjectType("KVK");
    }

    // Een notificatie van een andere dienstverlener geeft hetzelfde antwoord; dat toetsen
    // ContactherstelServiceTest en NotificatieRepositoryTest.
    @Test
    void contactherstelStarten_onbekendeNotificatie_geeft400ZonderDeChsAanTeRoepen() {
        Map<String, Object> aanvraag = geldigeStartAanvraag();
        aanvraag.put("notificatieId", UUID.randomUUID().toString());

        given().contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post(PAD)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("title", equalTo("Contactherstel niet gestart"))
                .body("detail", equalTo("Het notificatieId is onbekend"));

        verifyNoInteractions(chsApi);
    }

    @Test
    void contactherstelStarten_chsVindtGeenProfiel_geeft400() {
        when(chsApi.contactherstelStarten(any()))
                .thenThrow(new WebApplicationException(Response.status(404)
                        .header("Content-Type", "application/problem+json")
                        .build()));

        given().contentType(ContentType.JSON)
                .body(geldigeStartAanvraag())
                .when()
                .post(PAD)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("title", equalTo("Contactherstel niet gestart"))
                .body("detail", equalTo("De Contactherstelservice heeft de aanvraag afgewezen"));
    }

    // Een 400 of 401 van de CHS ligt aan het NMC, niet aan de dienstverlener.
    @ParameterizedTest
    @ValueSource(ints = {400, 401, 500})
    void contactherstelStarten_chsGeeftFoutstatus_geeft503(int status) {
        when(chsApi.contactherstelStarten(any())).thenThrow(new WebApplicationException(status));

        startGeeft503();
    }

    @Test
    void contactherstelStarten_chsNietBereikbaar_geeft503() {
        when(chsApi.contactherstelStarten(any())).thenThrow(new ProcessingException("verbinding geweigerd"));

        startGeeft503();
    }

    @Test
    void contactherstelStarten_ongeldigeAanvraag_zetGeenBetrokkeneEnRoeptDeChsNietAan() {
        Map<String, Object> aanvraag = geldigeStartAanvraag();
        aanvraag.put("emailAdres", "geen-adres");

        given().contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post(PAD)
                .then()
                .statusCode(400);

        verify(logboekContext, never()).setDataSubjectId(anyString());
        verifyNoInteractions(chsApi);
    }

    @Test
    void contactherstelStarten_ontbrekendVerplichtVeld_geeft400() {
        Map<String, Object> aanvraag = geldigeStartAanvraag();
        aanvraag.remove("notificatieId");

        given().contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post(PAD)
                .then()
                .statusCode(400);

        verifyNoInteractions(chsApi);
    }

    @Test
    void contactherstelStarten_ongeldigEmailAdres_geeft400MetViolation() {
        Map<String, Object> aanvraag = geldigeStartAanvraag();
        aanvraag.put("emailAdres", "geen-adres");

        given().contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post(PAD)
                .then()
                .statusCode(400)
                .contentType("application/problem+json")
                .body("violations.field", hasItem("emailAdres"));
    }

    @Test
    void contactherstelStarten_notificatieStatusBuitenDeEnum_geeft400() {
        Map<String, Object> aanvraag = geldigeStartAanvraag();
        aanvraag.put("notificatieStatus", "bezorgd");

        given().contentType(ContentType.JSON)
                .body(aanvraag)
                .when()
                .post(PAD)
                .then()
                .statusCode(400);

        verifyNoInteractions(chsApi);
    }

    @Test
    void contactherstelOpvragen_geeft501() {
        given().when()
                .get(PAD_MET_ID, UUID.randomUUID())
                .then()
                .statusCode(501)
                .contentType("application/problem+json")
                .body("detail", equalTo("Contactherstel opvragen is nog niet geïmplementeerd"));

        verify(logboekContext).setDataSubjectId(dvProvider.huidigeDvId().toString());
        verify(logboekContext).setDataSubjectType("DIENSTVERLENER");
    }

    @ParameterizedTest
    @ValueSource(strings = {"afgerond", "ingetrokken"})
    void contactherstelBijwerken_geldigeStatus_geeft501(String status) {
        given().contentType(ContentType.JSON)
                .body(Map.of("status", status))
                .when()
                .patch(PAD_MET_ID, UUID.randomUUID())
                .then()
                .statusCode(501)
                .contentType("application/problem+json")
                .body("detail", equalTo("Contactherstel afronden of intrekken is nog niet geïmplementeerd"));

        verify(logboekContext).setDataSubjectId(dvProvider.huidigeDvId().toString());
        verify(logboekContext).setDataSubjectType("DIENSTVERLENER");
        verifyNoInteractions(chsApi);
    }

    @Test
    void contactherstelBijwerken_statusBuitenDeEnum_geeft400() {
        given().contentType(ContentType.JSON)
                .body(Map.of("status", "gestart"))
                .when()
                .patch(PAD_MET_ID, UUID.randomUUID())
                .then()
                .statusCode(400);
    }

    @Test
    void contactherstelBijwerken_zonderStatus_geeft400() {
        given().contentType(ContentType.JSON)
                .body(Map.of())
                .when()
                .patch(PAD_MET_ID, UUID.randomUUID())
                .then()
                .statusCode(400);
    }

    private void startGeeft503() {
        given().contentType(ContentType.JSON)
                .body(geldigeStartAanvraag())
                .when()
                .post(PAD)
                .then()
                .statusCode(503)
                .contentType("application/problem+json")
                .body("title", equalTo("Contactherstel niet gestart"))
                .body(
                        "detail",
                        equalTo("De Contactherstelservice is tijdelijk niet beschikbaar; probeer het later opnieuw"));
    }

    private StartContactherstelRequest verzoekAanDeChs() {
        ArgumentCaptor<StartContactherstelRequest> verzoek = ArgumentCaptor.forClass(StartContactherstelRequest.class);
        verify(chsApi).contactherstelStarten(verzoek.capture());

        return verzoek.getValue();
    }

    private Map<String, Object> geldigeStartAanvraag() {
        Map<String, Object> aanvraag = new HashMap<>();
        aanvraag.put("identificatieType", "KVK");
        aanvraag.put("identificatieNummer", "12345678");
        aanvraag.put("emailAdres", "ontvanger@example.nl");
        aanvraag.put("notificatieId", notificatieId.toString());
        aanvraag.put("berichtsoort", "kennisgeving");
        aanvraag.put("notificatieStatus", "niet-bezorgbaar");

        return aanvraag;
    }
}
