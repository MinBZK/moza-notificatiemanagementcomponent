package nl.rijksoverheid.moz.nmc.service.webhook;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import nl.rijksoverheid.moz.nmc.domain.Cursor;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.domain.TaakStatus;
import nl.rijksoverheid.moz.nmc.domain.Webhookpositie;
import nl.rijksoverheid.moz.nmc.job.TaakRonde;
import nl.rijksoverheid.moz.nmc.job.TaakWorker;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.repository.WebhookpositieRepository;
import nl.rijksoverheid.moz.nmc.service.feed.Aanroeplimiet;
import nl.rijksoverheid.moz.nmc.service.feed.Cursorondertekening;
import nl.rijksoverheid.moz.nmc.service.taak.TaakClaimer;
import nl.rijksoverheid.moz.nmc.testhelper.LeesHelper;
import nl.rijksoverheid.moz.nmc.testhelper.LogVanger;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TaakFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestDatabase;
import nl.rijksoverheid.moz.nmc.testhelper.VerstelbareClock;
import nl.rijksoverheid.moz.nmc.testhelper.WebhookOntvanger;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.keys.resolvers.JwksVerificationKeyResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// %test: nmc.webhook.bundel=3, nmc.webhook.max-mislukkingen=2, herpoging 30s, pauze 15m, feed max-pagina 10.
@QuarkusTest
class TerugkoppelTaakHandlerTest {

    private static final String FEED = "/api/nmc/v1/notificaties/events";

    @TestHTTPResource("/test/webhook")
    URL ontvanger;

    // De klok staat stil, zodat de test exacte tijdstippen kan verwachten.
    private final VerstelbareClock clock = VerstelbareClock.opNu();

    @InjectMock
    Aanroeplimiet aanroeplimiet;

    @Inject
    TaakWorker taakWorker;

    @Inject
    TaakClaimer taakClaimer;

    @Inject
    TaakRepository taakRepository;

    @Inject
    WebhookpositieRepository webhookpositieRepository;

    @Inject
    EntityManager entityManager;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    Cursorondertekening cursorondertekening;

    @Inject
    TerugkoppelTaakHandler terugkoppelTaakHandler;

    @BeforeEach
    void setUp() {
        QuarkusMock.installMockForType(clock, Clock.class);
        when(aanroeplimiet.registreer(any())).thenReturn(true);
        WebhookOntvanger.AANROEPEN.clear();
        WebhookOntvanger.TIJDENS_AANROEP = () -> {};
        TestDatabase.leeg();
        QuarkusTransaction.requiringNew().run(() -> {
            taakRepository.persist(
                    new Taak(TaakSoort.TERUGKOPPELEN, NotificatieFixtures.DV_ID, null, clock.nu(), null, null));
        });
    }

    // Ook na een falende assert: de hook is statisch en zou anders in een andere testklasse afgaan.
    @AfterEach
    void tearDown() {
        WebhookOntvanger.TIJDENS_AANROEP = () -> {};
        zetWebhook(null, null);
    }

    // Eén rij per dienstverlener die niets opnieuw aanmaakt: na het maximum aantal pogingen gaat hij niet
    // op mislukt maar plant de worker hem opnieuw.
    @Test
    void periodiek_isWaar() {
        assertTrue(terugkoppelTaakHandler.periodiek());
    }

    // Een eigen bundelgrootte in het register gaat voor de default, hier één event per aanroep.
    @Test
    void terugkoppelen_eigenBundelgrootte_levertZoveelEventsPerAanroep() throws Exception {
        registreerWebhook(ontvanger + "/204", null, 1);
        schrijfEvents(2);

        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        assertEquals(2, WebhookOntvanger.AANROEPEN.size());
        assertEquals(
                1,
                geleverdeEvents(List.of(WebhookOntvanger.AANROEPEN.getFirst())).size());
        assertEquals(
                1,
                geleverdeEvents(List.of(WebhookOntvanger.AANROEPEN.getLast())).size());
    }

    @Test
    void terugkoppelen_levertDezelfdeEventsAlsDeFeed_inDezelfdeVormEnVolgorde() throws Exception {
        registreerWebhook(ontvanger + "/204", null, null);
        schrijfEvents(5);

        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN));
        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN));
        assertEquals(1, TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN));

        assertEquals(
                2, WebhookOntvanger.AANROEPEN.size(), "twee bundels van ten hoogste drie; de derde ronde vond niets");
        JsonNode feed = objectMapper.readTree(
                given().when().get(FEED).then().statusCode(200).extract().asString());
        assertEquals(feed.get("events"), geleverdeEvents(WebhookOntvanger.AANROEPEN));
        assertEquals(
                feed.get("cursor").asText(),
                WebhookOntvanger.AANROEPEN.getLast().cursor());
        assertEquals(
                cursorondertekening.decodeer(feed.get("cursor").asText(), NotificatieFixtures.DV_OIN),
                positie().getPositie());

        Taak taak = terugkoppeltaak();
        assertEquals(TaakStatus.OPEN, taak.getStatus());
        assertEquals(0, taak.getPogingen());
        assertEquals(
                clock.nu().plusSeconds(10).toInstant(), taak.getDue().toInstant(), "na een lege ronde op het interval");
    }

    // De taak plant zichzelf zijn hele levensduur opnieuw; fouten die verspreid over die tijd vallen
    // mogen niet optellen tot mislukt.
    @Test
    void geslaagdeRonde_zetDePogingenTerug() {
        registreerWebhook(ontvanger + "/204", null, null);
        zetPogingen(1);
        schrijfEvents(1);

        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        assertEquals(0, terugkoppeltaak().getPogingen(), "na een levering");

        zetPogingen(1);
        maakAanDeBeurt();
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        assertEquals(0, terugkoppeltaak().getPogingen(), "na een ronde zonder events");
        assertEquals(TaakStatus.OPEN, terugkoppeltaak().getStatus());
    }

    // De JWT moet te controleren zijn met alleen wat het NMC publiceert.
    @Test
    void terugkoppelen_jwtIsTeVerifierenMetDeJwks() throws Exception {
        String url = ontvanger + "/204";
        registreerWebhook(url, null, null);
        schrijfEvents(1);

        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        String autorisatie = WebhookOntvanger.AANROEPEN.getFirst().autorisatie();
        assertTrue(autorisatie.startsWith("Bearer "));
        JsonWebKeySet jwks = new JsonWebKeySet(given().when()
                .get("/api/nmc/v1/.well-known/jwks.json")
                .then()
                .statusCode(200)
                .extract()
                .asString());
        JwtClaims claims = new JwtConsumerBuilder()
                .setVerificationKeyResolver(new JwksVerificationKeyResolver(jwks.getJsonWebKeys()))
                .setExpectedIssuer("https://mijnoverheidzakelijk.nl/nmc")
                .setExpectedAudience(url)
                .setRequireExpirationTime()
                .setRequireIssuedAt()
                .build()
                .processToClaims(autorisatie.substring("Bearer ".length()));
        assertEquals(
                Duration.ofMinutes(5).toSeconds(),
                claims.getExpirationTime().getValue() - claims.getIssuedAt().getValue());
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(WebhookOntvanger.AANROEPEN.getFirst().body().getBytes(StandardCharsets.UTF_8));
        assertEquals(
                Base64.getUrlEncoder().withoutPadding().encodeToString(digest),
                claims.getStringClaimValue("body_sha256"),
                "de JWT bindt de body aan het token");
        assertEquals(
                WebhookOntvanger.AANROEPEN.getFirst().cursor(),
                claims.getStringClaimValue("cursor"),
                "de cursor uit de header valt onder de handtekening");
        assertNotNull(claims.getJwtId(), "elke aanroep draagt een jti");
    }

    @Test
    void mislukteLevering_hervatVanafDeLeverpositie_zonderOverslaanOfDubbel() throws Exception {
        registreerWebhook(ontvanger + "/204", null, null);
        schrijfEvents(5);
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        Cursor naEersteBundel = positie().getPositie();

        zetWebhook(ontvanger + "/500", null);
        maakAanDeBeurt();
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        assertEquals(naEersteBundel, positie().getPositie(), "een mislukte levering verzet de positie niet");
        assertEquals(1, positie().getMislukkingen());
        Taak taak = terugkoppeltaak();
        assertEquals(0, taak.getPogingen(), "een mislukte levering kost de taak geen poging");
        assertUitgesteld(Duration.ofSeconds(30), taak.getDue());

        zetWebhook(ontvanger + "/204", null);
        maakAanDeBeurt();
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        List<WebhookOntvanger.Aanroep> aanroepen = WebhookOntvanger.AANROEPEN;
        assertEquals(3, aanroepen.size());
        assertEquals(
                aanroepen.get(1).body(), aanroepen.get(2).body(), "dezelfde bundel opnieuw, vanaf dezelfde positie");
        JsonNode feed = objectMapper.readTree(
                given().when().get(FEED).then().statusCode(200).extract().asString());
        assertEquals(feed.get("events"), geleverdeEvents(List.of(aanroepen.get(0), aanroepen.get(2))));
        assertEquals(0, positie().getMislukkingen());
    }

    // Default twee mislukkingen (onder %test); het register zegt drie en gaat voor.
    @Test
    void herhaaldFalen_pauzeertNaHetAfgesprokenAantal_metOplopendeWachttijd_enHervat() {
        registreerWebhook(ontvanger + "/503", 3, null);
        schrijfEvents(1);

        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        assertNull(positie().getGepauzeerdTot());
        assertUitgesteld(Duration.ofSeconds(30), terugkoppeltaak().getDue());

        maakAanDeBeurt();
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        assertNull(positie().getGepauzeerdTot());
        assertUitgesteld(Duration.ofMinutes(1), terugkoppeltaak().getDue());

        maakAanDeBeurt();
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        assertNotNull(positie().getGepauzeerdTot(), "na drie mislukkingen gepauzeerd");
        assertUitgesteld(Duration.ofMinutes(15), terugkoppeltaak().getDue());

        maakAanDeBeurt();
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        assertUitgesteld(Duration.ofMinutes(30), terugkoppeltaak().getDue());
        assertEquals(terugkoppeltaak().getDue(), positie().getGepauzeerdTot());

        zetWebhook(ontvanger + "/204", 3);
        maakAanDeBeurt();
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        Webhookpositie hervat = positie();
        assertNull(hervat.getGepauzeerdTot());
        assertEquals(0, hervat.getMislukkingen());
        assertNotNull(hervat.getPositie());
        assertEquals(5, WebhookOntvanger.AANROEPEN.size());
        assertEquals(0, terugkoppeltaak().getPogingen());
    }

    @Test
    void wachttijd_verdubbeltEnIsBegrensdOpEenDag() {
        assertEquals(Duration.ofMinutes(15), TerugkoppelTaakHandler.oplopend(Duration.ofMinutes(15), 0));
        assertEquals(Duration.ofMinutes(60), TerugkoppelTaakHandler.oplopend(Duration.ofMinutes(15), 2));
        assertEquals(Duration.ofDays(1), TerugkoppelTaakHandler.oplopend(Duration.ofMinutes(15), 7));
        assertEquals(Duration.ofDays(1), TerugkoppelTaakHandler.oplopend(Duration.ofMinutes(15), 5000));
    }

    @Test
    void ongeldigeWebhookUrl_pauzeertZonderAanroepEnLogtError() {
        schrijfEvents(1);
        zetWebhook("https://intern.local/webhook", null);

        List<String> fouten;
        try (LogVanger vanger = LogVanger.van(TerugkoppelTaakHandler.class)) {
            TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
            fouten = vanger.regelsOpNiveau(Level.SEVERE);
        }

        assertEquals(0, WebhookOntvanger.AANROEPEN.size());
        assertEquals(1, fouten.size());
        assertTrue(fouten.getFirst().contains("interne hostnaam"));
        assertNotNull(positie().getGepauzeerdTot());
        assertUitgesteld(Duration.ofMinutes(15), terugkoppeltaak().getDue());
        assertEquals(0, terugkoppeltaak().getPogingen());
    }

    @Test
    void gepauzeerdeWebhook_dieToevalligAanDeBeurtIs_wachtTotHetEindVanDePauze() {
        schrijfEvents(1);
        zetWebhook(ontvanger + "/204", null);
        OffsetDateTime tot = clock.nu().plusHours(2).withNano(0);
        QuarkusTransaction.requiringNew()
                .run(() -> webhookpositieRepository.bewaar(
                        new Webhookpositie(NotificatieFixtures.DV_ID, null, 4, tot), clock.nu()));

        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        assertEquals(0, WebhookOntvanger.AANROEPEN.size());
        assertEquals(tot.toInstant(), terugkoppeltaak().getDue().toInstant());
    }

    // Opnieuw aanzetten begint dan weer bij het registratiemoment, niet bij de oude positie.
    @Test
    void geenWebhookMeer_rondtDeTaakAfEnWistDeLeverpositie() {
        QuarkusTransaction.requiringNew()
                .run(() -> webhookpositieRepository.bewaar(
                        new Webhookpositie(NotificatieFixtures.DV_ID, new Cursor(1, 1, 1), 0, null), clock.nu()));

        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        assertEquals(0, LeesHelper.aantalTaken(TaakSoort.TERUGKOPPELEN));
        assertTrue(QuarkusTransaction.requiringNew()
                .call(() -> webhookpositieRepository
                        .findByIdOptional(NotificatieFixtures.DV_ID)
                        .isEmpty()));
    }

    // Een Dienstverlener die zich later registreert, krijgt niet de hele historie: de eerste ronde
    // legt de kop van het log vast en levert niets.
    @Test
    void registratie_levertAlleenEventsVanNaDeRegistratie() throws Exception {
        schrijfEvents(2);
        zetWebhook(ontvanger + "/204", null);

        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        assertEquals(0, WebhookOntvanger.AANROEPEN.size());
        assertNotNull(positie().getPositie(), "de registratieronde legt de kop van het log vast");
        assertEquals(
                clock.nu().plusSeconds(10).toInstant(),
                terugkoppeltaak().getDue().toInstant(),
                "daarna op het interval");

        schrijfEvents(1);
        maakAanDeBeurt();
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        assertEquals(1, WebhookOntvanger.AANROEPEN.size());
        assertEquals(1, geleverdeEvents(WebhookOntvanger.AANROEPEN).size());
    }

    // Verliest de worker zijn claim tijdens de aanroep, dan verzet hij de positie niet: de volgende
    // ronde levert dezelfde bundel opnieuw.
    @Test
    void claimVerlorenTijdensDeAanroep_verzetDePositieNiet() {
        registreerWebhook(ontvanger + "/204", null, null);
        schrijfEvents(2);
        Cursor voor = positie().getPositie();
        UUID id = terugkoppeltaak().getId();
        WebhookOntvanger.TIJDENS_AANROEP = () -> QuarkusTransaction.requiringNew()
                .run(() -> TaakFixtures.claimDoorAndereWorker(entityManager, TaakSoort.TERUGKOPPELEN, id));

        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        assertEquals(1, WebhookOntvanger.AANROEPEN.size());
        assertEquals(voor, positie().getPositie(), "een verloren claim verzet de positie niet");

        WebhookOntvanger.TIJDENS_AANROEP = () -> {};
        OffsetDateTime verstreken = clock.nu().minusSeconds(1);
        QuarkusTransaction.requiringNew().run(() -> {
            TaakFixtures.zetLeaseTot(entityManager, TaakSoort.TERUGKOPPELEN, id, verstreken);
            TaakFixtures.zetDue(entityManager, TaakSoort.TERUGKOPPELEN, id, verstreken);
        });
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);

        assertEquals(2, WebhookOntvanger.AANROEPEN.size());
        assertEquals(
                WebhookOntvanger.AANROEPEN.getFirst().body(),
                WebhookOntvanger.AANROEPEN.getLast().body(),
                "dezelfde bundel opnieuw");
    }

    @Test
    void terugkoppeltaakZonderDienstverlener_wordtGeweigerd() {
        assertThrows(
                PersistenceException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> {
                    taakRepository.persist(new Taak(TaakSoort.TERUGKOPPELEN, null, null, clock.nu(), null, null));
                    taakRepository.flush();
                }));
    }

    // Eén taak per dienstverlener, geclaimd met SKIP LOCKED en een lease: twee workers die tegelijk
    // claimen krijgen hem samen hooguit één keer.
    @Test
    void tweeWorkersTegelijk_claimenDeTerugkoppeltaakHooguitEenKeer() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<List<Taak>>> claims = new ArrayList<>();

            for (int i = 0; i < 2; i++) {
                claims.add(workers.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);

                    return taakClaimer.claim(TaakSoort.TERUGKOPPELEN, 10);
                }));
            }

            start.countDown();
            int geclaimd = 0;

            for (Future<List<Taak>> claim : claims) {
                geclaimd += claim.get(20, TimeUnit.SECONDS).size();
            }

            assertEquals(1, geclaimd);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void tweedeTerugkoppeltaakVoorDezelfdeDienstverlener_wordtGeweigerd() {
        assertThrows(
                PersistenceException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> {
                    taakRepository.persist(
                            new Taak(TaakSoort.TERUGKOPPELEN, NotificatieFixtures.DV_ID, null, clock.nu(), null, null));
                    taakRepository.flush();
                }));
    }

    private ArrayNode geleverdeEvents(List<WebhookOntvanger.Aanroep> aanroepen) throws Exception {
        ArrayNode alle = objectMapper.createArrayNode();

        for (WebhookOntvanger.Aanroep aanroep : aanroepen) {
            alle.addAll((ArrayNode) objectMapper.readTree(aanroep.body()));
        }

        return alle;
    }

    private void schrijfEvents(int aantal) {
        QuarkusTransaction.requiringNew().run(() -> {
            for (int i = 0; i < aantal; i++) {
                NotificatieFixtures.voegEventToe(
                        entityManager, UUID.randomUUID(), 0, null, NotificatieStatus.AANGENOMEN, clock.nu());
            }
        });
    }

    private void zetWebhook(String url, Integer maxMislukkingen) {
        zetWebhook(url, maxMislukkingen, null);
    }

    // Registreert de webhook en draait de registratieronde, die de kop van het log vastlegt.
    private void registreerWebhook(String url, Integer maxMislukkingen, Integer bundel) {
        zetWebhook(url, maxMislukkingen, bundel);
        TaakRonde.draai(taakWorker, TaakSoort.TERUGKOPPELEN);
        assertEquals(0, WebhookOntvanger.AANROEPEN.size(), "de registratieronde levert niets");
        maakAanDeBeurt();
    }

    private void zetWebhook(String url, Integer maxMislukkingen, Integer bundel) {
        TaakFixtures.zetWebhook(url, maxMislukkingen, bundel);
    }

    private void zetPogingen(int pogingen) {
        UUID id = terugkoppeltaak().getId();
        QuarkusTransaction.requiringNew()
                .run(() -> TaakFixtures.zetPogingen(entityManager, TaakSoort.TERUGKOPPELEN, id, pogingen));
    }

    // Laat de wachttijd en een eventuele pauze verstrijken.
    private void maakAanDeBeurt() {
        UUID id = terugkoppeltaak().getId();
        OffsetDateTime verstreken = clock.nu().minusSeconds(1);
        QuarkusTransaction.requiringNew().run(() -> {
            TaakFixtures.zetDue(entityManager, TaakSoort.TERUGKOPPELEN, id, verstreken);
            TaakFixtures.beeindigPauze(entityManager, NotificatieFixtures.DV_ID, verstreken);
        });
    }

    private Taak terugkoppeltaak() {
        return LeesHelper.enigeTaak(TaakSoort.TERUGKOPPELEN);
    }

    private Webhookpositie positie() {
        return QuarkusTransaction.requiringNew().call(() -> webhookpositieRepository.zoek(NotificatieFixtures.DV_ID));
    }

    // Het uitstel ligt op nu plus de wachttijd.
    private void assertUitgesteld(Duration wachttijd, OffsetDateTime due) {
        assertEquals(clock.nu().plus(wachttijd).toInstant(), due.toInstant());
    }
}
