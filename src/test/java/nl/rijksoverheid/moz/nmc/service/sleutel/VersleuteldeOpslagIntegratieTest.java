package nl.rijksoverheid.moz.nmc.service.sleutel;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.smallrye.mutiny.Uni;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLJwtFactory;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailResponse;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.api.ProfielApi;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.model.ContactgegevenResponse;
import nl.rijksoverheid.moz.nmc.client.profielservice.generated.model.PartijResponse;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.VersleuteldeGegevens;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.service.BerichtType;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.NotifyNLFixtures;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * Leest de notificatierij na een echte verzending buiten Hibernate om, zoals een {@code SELECT} van
 * een beheerder dat zou doen, en controleert dat geen kolom het e-mailadres of de personalisation
 * leesbaar bevat.
 */
@QuarkusTest
class VersleuteldeOpslagIntegratieTest {

    private static final String EMAIL = "geheim.adres@example.nl";
    private static final Map<String, String> PERSONALISATION = Map.of(
            "naam", "Vertrouwelijke Holding BV",
            "zaaknummer", "ZAAK-2026-000123");
    private static final String KVK_NUMMER = "90004321";

    @InjectMock
    @RestClient
    ProfielApi profielApi;

    @InjectMock
    @RestClient
    SendAMessageApi sendAMessageApi;

    @InjectMock
    NotifyNLJwtFactory notifyNLJwtFactory;

    @Inject
    DataSource dataSource;

    @Inject
    NotificatieRepository notificatieRepository;

    @Inject
    Sleutelbeheer sleutelbeheer;

    @BeforeEach
    void setUp() {
        QuarkusTransaction.requiringNew().run(notificatieRepository::deleteAll);
        NotifyNLFixtures.stubJwt(notifyNLJwtFactory);
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .item(new SendEmailResponse().id(UUID.randomUUID().toString())));
    }

    @Test
    void decentraleNotificatieVersturen_rijBevatGeenLeesbaarAdresOfPersonalisation() throws Exception {
        UUID id = verstuur();

        Map<String, byte[]> rij = NotificatieFixtures.leesRuweRij(dataSource, id);

        assertNotNull(rij.get("ontvanger_versleuteld"));
        assertNotNull(rij.get("personalisation_versleuteld"));
        assertNotNull(rij.get("sleutel_gewrapt"));
        assertEquals("2", new String(rij.get("kek_versie"), StandardCharsets.UTF_8));
        // Controle op de zoekmethode zelf: het template-id staat wél leesbaar op de rij.
        String templateId = BerichtType.vanNaam("Stuurgroep Agenda").getTemplateId();
        assertTrue(bevat(rij.get("template_id"), templateId.getBytes(StandardCharsets.UTF_8)));

        List<String> geheimen = new ArrayList<>(List.of(EMAIL));
        geheimen.addAll(PERSONALISATION.values());

        for (Map.Entry<String, byte[]> kolom : rij.entrySet()) {
            for (String geheim : geheimen) {
                assertFalse(
                        bevat(kolom.getValue(), geheim.getBytes(StandardCharsets.UTF_8)),
                        "kolom " + kolom.getKey() + " bevat " + geheim + " leesbaar");
            }
        }
    }

    @Test
    void decentraleNotificatieVersturen_rijIsNaHerladenTeOntsleutelen() {
        UUID id = verstuur();

        VersleuteldeGegevens gegevens = QuarkusTransaction.requiringNew().call(() -> {
            Notificatie notificatie = notificatieRepository.findById(id);

            return notificatie.getVersleuteldeGegevens();
        });

        assertEquals(Ontvanger.email(EMAIL), sleutelbeheer.ontsleutelOntvanger(id, gegevens));
        assertEquals(PERSONALISATION, sleutelbeheer.ontsleutelPersonalisation(id, gegevens));
    }

    // Centrale regie: het adres uit de Profielservice staat nergens op de rij, ook niet versleuteld; het
    // identificerend nummer staat er alleen versleuteld.
    @Test
    void centraleNotificatieVersturen_rijBevatGeenAdresEnGeenLeesbaarNummer() throws Exception {
        Mockito.when(profielApi.apiProfielserviceV1PartijPost(any()))
                .thenReturn(new PartijResponse()
                        .partijId(UUID.randomUUID())
                        .contactgegevens(List.of(new ContactgegevenResponse()
                                .type(ContactgegevenResponse.TypeEnum.EMAIL)
                                .waarde(EMAIL)
                                .isDefault(true))));

        String referentieId = given().contentType(ContentType.JSON)
                .body(Map.of(
                        "referentieId",
                        UUID.randomUUID().toString(),
                        "identificatieType",
                        "KVK",
                        "identificatieNummer",
                        KVK_NUMMER,
                        "berichtType",
                        "Stuurgroep Agenda",
                        "berichtgegevens",
                        PERSONALISATION))
                .when()
                .post("/api/nmc/v1/centraal/notificaties")
                .then()
                .statusCode(202)
                .extract()
                .path("referentieId");
        UUID id = LeesHelper.notificatieMetReferentie(UUID.fromString(referentieId))
                .getId();

        for (Map.Entry<String, byte[]> kolom :
                NotificatieFixtures.leesRuweRij(dataSource, id).entrySet()) {
            for (String geheim : List.of(EMAIL, KVK_NUMMER)) {
                assertFalse(
                        bevat(kolom.getValue(), geheim.getBytes(StandardCharsets.UTF_8)),
                        "kolom " + kolom.getKey() + " bevat " + geheim + " leesbaar");
            }
        }

        VersleuteldeGegevens gegevens = QuarkusTransaction.requiringNew()
                .call(() -> notificatieRepository.findById(id).getVersleuteldeGegevens());
        assertEquals(new Ontvanger(Ontvanger.Soort.KVK, KVK_NUMMER), sleutelbeheer.ontsleutelOntvanger(id, gegevens));
    }

    private UUID verstuur() {
        String id = given().contentType(ContentType.JSON)
                .body(Map.of(
                        "referentieId",
                        UUID.randomUUID().toString(),
                        "emailAdres",
                        EMAIL,
                        "berichtType",
                        "Stuurgroep Agenda",
                        "berichtgegevens",
                        PERSONALISATION))
                .when()
                .post("/api/nmc/v1/decentraal/notificaties")
                .then()
                .statusCode(202)
                .extract()
                .path("referentieId");

        return LeesHelper.notificatieMetReferentie(UUID.fromString(id)).getId();
    }

    private static boolean bevat(byte[] hooiberg, byte[] naald) {
        if (hooiberg == null) {
            return false;
        }

        for (int start = 0; start <= hooiberg.length - naald.length; start++) {
            int i = 0;

            while (i < naald.length && hooiberg[start + i] == naald[i]) {
                i++;
            }

            if (i == naald.length) {
                return true;
            }
        }

        return false;
    }
}
