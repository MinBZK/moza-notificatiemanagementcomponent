package nl.rijksoverheid.moz.nmc.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import au.com.dius.pact.consumer.dsl.PactDslWithProvider;
import au.com.dius.pact.consumer.junit.MockServerConfig;
import au.com.dius.pact.consumer.junit5.PactConsumerTestExt;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.RequestResponsePact;
import au.com.dius.pact.core.model.annotations.Pact;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.Map;
import nl.rijksoverheid.moz.nmc.client.profielservice.GeenEmailadresGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijIdentificatie;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceAdapter;
import nl.rijksoverheid.moz.nmc.controller.IdentificatieType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Schrijft het consumer-pact voor de naad NMC naar Profielservice en toetst de keuzeregel van
 * {@link ProfielServiceAdapter} daar tegen.
 *
 * <p>Het NMC is hier de consumer, dus het NMC schrijft het pact. Elke {@code @Pact}-methode legt
 * één interactie vast; de bijbehorende test roept de adapter aan, die via de gegenereerde
 * {@code ProfielApi} bij de mockserver van pact-jvm uitkomt. Het pact belandt in
 * {@code target/pacts} en gaat als bestand naar {@code src/test/resources/pacts/} van de
 * Profielservice, die het met de providerkant van pact-jvm verifieert.
 *
 * <p>De mockserver bindt op poort 8081, want daar wijst {@code quarkus.rest-client.profielservice.url}
 * onder het testprofiel al naar. Die poort is vast, dus deze klasse verdraagt geen parallelle
 * uitvoering; de eigen testpoort van Quarkus staat op 0 en komt er niet mee in conflict.
 *
 * <p>In het pact staat alleen wat de adapter werkelijk leest: per contactgegeven {@code type},
 * {@code waarde}, {@code isDefault} en {@code scopes}. Niet {@code partijId}, {@code identificaties},
 * {@code voorkeuren}, {@code id}, {@code createdAt}, {@code lastUpdated} of {@code isGeverifieerd} —
 * elk veld in een pact is een veld dat de provider niet meer kan wijzigen. Van de foutgevallen staat
 * alleen de 404 erin. Een 400, een 500 en een verbindingsfout zeggen niets over het contract, en de
 * 422 die de adapter ook als "partij niet gevonden" behandelt komt in geen van beide contracten voor;
 * die blijft gedekt door {@code ProfielServiceAdapterTest}.
 *
 * <p>Alle identificerende nummers, namen en adressen zijn synthetisch: een pact komt in een
 * repository en in CI-artefacten terecht. De e-mailadressen gebruiken het voor documentatie
 * gereserveerde {@code example.org}.
 */
@QuarkusTest
@ExtendWith(PactConsumerTestExt.class)
@MockServerConfig(port = "8081")
@PactTestFor(providerName = "moza-profiel-service", pactVersion = PactSpecVersion.V3)
class ProfielServicePactTest {

    private static final String CONSUMER = "moza-notificatiemanagementcomponent";
    private static final String PROVIDER = "moza-profiel-service";

    private static final String PAD = "/api/profielservice/v1/partij";
    private static final String DIENSTVERLENER = "Gemeente Voorbeeld";
    private static final String DIENST = "Parkeervergunning";

    private static final Map<String, String> JSON_VERZOEK = Map.of("Content-Type", "application/json");
    private static final Map<String, String> JSON_ANTWOORD = Map.of("Content-Type", "application/json");

    @Inject
    ProfielServiceAdapter adapter;

    // --- interactie 1: één e-mailadres zonder scopes ---

    @Pact(consumer = CONSUMER, provider = PROVIDER)
    RequestResponsePact eenEmailadresZonderScopes(PactDslWithProvider builder) {
        return builder.given("Partij met één e-mailadres zonder scopes voor BSN 111111111")
                .uponReceiving("het profiel van BSN 111111111")
                .path(PAD)
                .method("POST")
                .headers(JSON_VERZOEK)
                .body(verzoek("111111111"))
                .willRespondWith()
                .status(200)
                .headers(JSON_ANTWOORD)
                .body("""
                        {
                          "contactgegevens": [
                            { "type": "Email", "waarde": "los@example.org", "isDefault": false, "scopes": [] }
                          ]
                        }""")
                .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "eenEmailadresZonderScopes")
    void zoekEmailAdres_eenEmailadresZonderScopes_kiestDatAdres() {
        assertEquals("los@example.org", adapter.zoekEmailAdres(identificatie("111111111")));
    }

    // --- interactie 2: exacte scope op dienstverlener en dienst gaat voor ---

    @Pact(consumer = CONSUMER, provider = PROVIDER)
    RequestResponsePact exacteScopeNaastDefaultEnOngescoped(PactDslWithProvider builder) {
        return builder.given("Partij met een e-mailadres met scope voor dienstverlener en dienst voor BSN 222222222")
                .uponReceiving("het profiel van BSN 222222222")
                .path(PAD)
                .method("POST")
                .headers(JSON_VERZOEK)
                .body(verzoek("222222222"))
                .willRespondWith()
                .status(200)
                .headers(JSON_ANTWOORD)
                .body("""
                        {
                          "contactgegevens": [
                            { "type": "Email", "waarde": "exact@example.org", "isDefault": false,
                              "scopes": [ { "dienstverlenerNaam": "Gemeente Voorbeeld", "dienstNaam": "Parkeervergunning" } ] },
                            { "type": "Email", "waarde": "default@example.org", "isDefault": true, "scopes": [] },
                            { "type": "Email", "waarde": "los@example.org", "isDefault": false, "scopes": [] }
                          ]
                        }""")
                .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "exacteScopeNaastDefaultEnOngescoped")
    void zoekEmailAdres_exacteScope_gaatVoorDefaultEnOngescoped() {
        assertEquals("exact@example.org", adapter.zoekEmailAdres(identificatie("222222222")));
    }

    // --- interactie 3: scope op alleen de dienstverlener gaat voor het default-adres ---

    @Pact(consumer = CONSUMER, provider = PROVIDER)
    RequestResponsePact dienstverlenerScopeNaastDefault(PactDslWithProvider builder) {
        return builder.given("Partij met een e-mailadres met scope voor alleen de dienstverlener voor BSN 333333333")
                .uponReceiving("het profiel van BSN 333333333")
                .path(PAD)
                .method("POST")
                .headers(JSON_VERZOEK)
                .body(verzoek("333333333"))
                .willRespondWith()
                .status(200)
                .headers(JSON_ANTWOORD)
                // Een dienstverlener-brede scope komt als expliciete null in dienstNaam over de lijn,
                // niet als een ontbrekende sleutel. Daar hangt de keuze van de adapter aan.
                .body("""
                        {
                          "contactgegevens": [
                            { "type": "Email", "waarde": "dienstverlener@example.org", "isDefault": false,
                              "scopes": [ { "dienstverlenerNaam": "Gemeente Voorbeeld", "dienstNaam": null } ] },
                            { "type": "Email", "waarde": "default@example.org", "isDefault": true, "scopes": [] }
                          ]
                        }""")
                .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "dienstverlenerScopeNaastDefault")
    void zoekEmailAdres_scopeOpAlleenDeDienstverlener_gaatVoorDefault() {
        assertEquals("dienstverlener@example.org", adapter.zoekEmailAdres(identificatie("333333333")));
    }

    // --- interactie 4: default-adres bij een scope van een andere dienstverlener ---

    @Pact(consumer = CONSUMER, provider = PROVIDER)
    RequestResponsePact defaultNaastVreemdeScope(PactDslWithProvider builder) {
        return builder.given("Partij met een default e-mailadres voor BSN 444444444")
                .uponReceiving("het profiel van BSN 444444444")
                .path(PAD)
                .method("POST")
                .headers(JSON_VERZOEK)
                .body(verzoek("444444444"))
                .willRespondWith()
                .status(200)
                .headers(JSON_ANTWOORD)
                .body("""
                        {
                          "contactgegevens": [
                            { "type": "Email", "waarde": "vreemd@example.org", "isDefault": false,
                              "scopes": [ { "dienstverlenerNaam": "Andere Dienstverlener", "dienstNaam": "Parkeervergunning" } ] },
                            { "type": "Email", "waarde": "default@example.org", "isDefault": true, "scopes": [] }
                          ]
                        }""")
                .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "defaultNaastVreemdeScope")
    void zoekEmailAdres_scopeVanAndereDienstverlener_valtTerugOpDefault() {
        assertEquals("default@example.org", adapter.zoekEmailAdres(identificatie("444444444")));
    }

    // --- interactie 5: partij zonder e-mailcontactgegeven ---

    @Pact(consumer = CONSUMER, provider = PROVIDER)
    RequestResponsePact partijZonderEmailadres(PactDslWithProvider builder) {
        return builder.given("Partij zonder e-mailadres voor BSN 555555555")
                .uponReceiving("het profiel van BSN 555555555")
                .path(PAD)
                .method("POST")
                .headers(JSON_VERZOEK)
                .body(verzoek("555555555"))
                .willRespondWith()
                .status(200)
                .headers(JSON_ANTWOORD)
                .body("""
                        {
                          "contactgegevens": [
                            { "type": "Telefoonnummer", "waarde": "0600000000", "isDefault": true, "scopes": [] }
                          ]
                        }""")
                .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "partijZonderEmailadres")
    void zoekEmailAdres_partijZonderEmailadres_gooitGeenEmailadresGevondenException() {
        assertThrows(GeenEmailadresGevondenException.class, () -> adapter.zoekEmailAdres(identificatie("555555555")));
    }

    // --- interactie 6: onbekende identificatie ---

    @Pact(consumer = CONSUMER, provider = PROVIDER)
    RequestResponsePact geenPartij(PactDslWithProvider builder) {
        return builder.given("Geen Partij voor BSN 999999999")
                .uponReceiving("het profiel van de onbekende BSN 999999999")
                .path(PAD)
                .method("POST")
                .headers(JSON_VERZOEK)
                .body(verzoek("999999999"))
                .willRespondWith()
                // Geen body: de adapter leest er niets uit en kijkt alleen naar de status.
                .status(404)
                .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "geenPartij")
    void zoekEmailAdres_onbekendeIdentificatie_gooitPartijNietGevondenException() {
        assertThrows(PartijNietGevondenException.class, () -> adapter.zoekEmailAdres(identificatie("999999999")));
    }

    private static PartijIdentificatie identificatie(String bsn) {
        return new PartijIdentificatie(IdentificatieType.BSN, bsn, DIENSTVERLENER, DIENST);
    }

    private static String verzoek(String bsn) {
        return """
                {
                  "identificatieType": "BSN",
                  "identificatieNummer": "%s",
                  "dienstverlener": "%s",
                  "dienstNaam": "%s"
                }""".formatted(bsn, DIENSTVERLENER, DIENST);
    }
}
