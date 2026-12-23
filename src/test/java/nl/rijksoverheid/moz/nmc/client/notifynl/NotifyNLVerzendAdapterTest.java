package nl.rijksoverheid.moz.nmc.client.notifynl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;

import io.smallrye.mutiny.Uni;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.net.ConnectException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.GetMessageDataApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.GetMultipleMessagesResponse;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.GetOneMessageResponse;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailResponse;
import nl.rijksoverheid.moz.nmc.testhelper.NotifyNLFixtures;
import nl.rijksoverheid.moz.nmc.testhelper.TestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

@Tag("unit")
class NotifyNLVerzendAdapterTest {

    private static final String TEST_TEMPLATE_ID = "00000000-0000-0000-0000-000000000001";
    // Het poging-id, dat het NMC als reference aan NotifyNL meegeeft.
    private static final String REFERENCE = "3f1a2b4c-0000-4000-8000-00000000000a";

    private SendAMessageApi sendAMessageApi;
    private NotifyNLJwtFactory notifyNLJwtFactory;
    private GetMessageDataApi getMessageDataApi;
    private NotifyNLAuthorizationHolder authorizationHolder;
    private NotifyNLVerzendAdapter adapter;

    @BeforeEach
    void setUp() {
        sendAMessageApi = Mockito.mock(SendAMessageApi.class);
        getMessageDataApi = Mockito.mock(GetMessageDataApi.class);
        notifyNLJwtFactory = Mockito.mock(NotifyNLJwtFactory.class);
        authorizationHolder = new NotifyNLAuthorizationHolder();
        adapter = new NotifyNLVerzendAdapter(
                sendAMessageApi,
                getMessageDataApi,
                notifyNLJwtFactory,
                authorizationHolder,
                Optional.of("test-key"),
                TestConfig.notifyClient(20, 30));

        NotifyNLFixtures.stubJwt(notifyNLJwtFactory);
    }

    @Test
    void verstuurEmail_succesvol_retourneertId() throws NotifyNLConfiguratieException, NotifyNLVerzendException {
        UUID notifyNlId = UUID.randomUUID();
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse().id(notifyNlId.toString())));

        UUID result = adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of("naam", "Voorbeeld BV"));

        assertEquals(notifyNlId, result);
    }

    @Test
    void verstuurEmail_nullBerichtgegevens_werktZonderPersonalisatie()
            throws NotifyNLConfiguratieException, NotifyNLVerzendException {
        UUID notifyNlId = UUID.randomUUID();
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse().id(notifyNlId.toString())));

        UUID result = adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, null);

        assertEquals(notifyNlId, result);
    }

    @Test
    void verstuurEmail_zetBearerTokenZonderPrefixOpHolder()
            throws NotifyNLConfiguratieException, NotifyNLVerzendException {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .item(new SendEmailResponse().id(UUID.randomUUID().toString())));

        adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of());

        assertEquals("test-token", authorizationHolder.getBearerToken().orElse(null));
    }

    @Test
    void verstuurEmail_ongeldigeApiKey_gooitNotifyNLConfiguratieException() {
        Mockito.when(notifyNLJwtFactory.authorizationHeader(any()))
                .thenThrow(new IllegalArgumentException("Ongeldige key"));

        assertThrows(
                NotifyNLConfiguratieException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));
    }

    @Test
    void verstuurEmail_notifyNlFout_gooitNotifyNLVerzendException() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(
                                Response.status(Response.Status.BAD_REQUEST).build())));

        assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));
    }

    @Test
    void verstuurEmail_validationErrorOpHetAdres_isAdresafwijzing() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(fout(400, NotifyNLFixtures.ADRES_AFGEWEZEN))));

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class, () -> adapter.verstuurEmail("geen-adres", TEST_TEMPLATE_ID, Map.of()));

        assertTrue(e.isAdresAfgewezen());
    }

    // Een team-key weigert elke ontvanger buiten de whitelist met een 400; dat ligt niet aan het adres.
    @Test
    void verstuurEmail_andere400_isGeenAdresafwijzing() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(fout(400, NotifyNLFixtures.TEAM_KEY_FOUT))));

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));

        assertFalse(e.isAdresAfgewezen());
        assertEquals(Optional.of(400), e.status());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Missing personalisation: naam",
                "Your message is too long. Emails cannot be longer than 2000000 bytes.",
                "Emails cannot be longer than 2000000 bytes. Your message is 2000001 bytes.",
                "Your message is empty."
            })
    void verstuurEmail_400OpDeGegevens_isNotificatieAfgewezen(String melding) {
        NotifyNLVerzendException e = bij400(melding);

        assertTrue(e.isNotificatieAfgewezen());
        assertFalse(e.isAfgewezen());
    }

    // Een fout van het NMC, of een tekst die het niet kent: geen reden om de notificatie te laten eindigen.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Can’t send to this recipient using a team-only API key",
                "Service is not allowed to send emails",
                "Template not found",
                "template_id is not a valid UUID",
                "een tekst die NotifyNL later toevoegt"
            })
    void verstuurEmail_andere400_isAfgewezenMaarNietOmDeNotificatie(String melding) {
        NotifyNLVerzendException e = bij400(melding);

        assertTrue(e.isAfgewezen());
        assertFalse(e.isNotificatieAfgewezen());
    }

    private NotifyNLVerzendException bij400(String melding) {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(fout(400, NotifyNLFixtures.badRequest(melding)))));

        return assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));
    }

    @Test
    void isAdresAfwijzing_zonderBodyOngeldigeBodyOfAndereStatus_isGeenAdresafwijzing() {
        assertFalse(NotifyNLVerzendAdapter.isAdresAfwijzing(Response.status(400).build()));
        assertFalse(NotifyNLVerzendAdapter.isAdresAfwijzing(fout(400, "geen json")));
        assertFalse(NotifyNLVerzendAdapter.isAdresAfwijzing(fout(403, NotifyNLFixtures.ADRES_AFGEWEZEN)));
    }

    private static Response fout(int status, String body) {
        return Response.status(status).entity(body).build();
    }

    @Test
    void verstuurEmail_geenId_gooitNotifyNLVerzendException() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse()));

        assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));
    }

    @Test
    void verstuurEmail_ongeldigId_gooitNotifyNLVerzendException() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().item(new SendEmailResponse().id("niet-een-uuid")));

        assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));
    }

    @Test
    void constructor_ontbrekendeApiKey_gooitIllegalStateException() {
        assertThrows(
                IllegalStateException.class,
                () -> new NotifyNLVerzendAdapter(
                        sendAMessageApi,
                        getMessageDataApi,
                        notifyNLJwtFactory,
                        authorizationHolder,
                        Optional.empty(),
                        TestConfig.notifyClient(20, 30)));
    }

    @Test
    void constructor_legeApiKey_gooitIllegalStateException() {
        assertThrows(
                IllegalStateException.class,
                () -> new NotifyNLVerzendAdapter(
                        sendAMessageApi,
                        getMessageDataApi,
                        notifyNLJwtFactory,
                        authorizationHolder,
                        Optional.of("  "),
                        TestConfig.notifyClient(20, 30)));
    }

    // De mock geeft nooit antwoord; de grens is de 20 ms plus 30 ms uit setUp. Zonder grens wacht de
    // test eindeloos, vandaar de time-out.
    @Test
    @Timeout(5)
    void verstuurEmail_geenAntwoordBinnenDeGrens_gooitVerzendExceptionZonderStatusEnBreektAf() {
        AtomicBoolean afgebroken = new AtomicBoolean();
        Mockito.when(sendAMessageApi.sendEmail(any())).thenReturn(nooitAntwoord(afgebroken));

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));

        assertEquals(Optional.empty(), e.status());
        assertTrue(e.getCause().getMessage().contains("PT0.05S"), e.getCause().getMessage());
        assertTrue(afgebroken.get(), "de aanroep is na de grens afgebroken");
    }

    @Test
    @Timeout(5)
    void zoekOpReference_geenAntwoordBinnenDeGrens_gooitVerzendExceptionEnBreektAf() {
        AtomicBoolean afgebroken = new AtomicBoolean();
        Mockito.when(getMessageDataApi.getMultipleMessagesStatus(isNull(), isNull(), eq(REFERENCE), isNull(), isNull()))
                .thenReturn(nooitAntwoord(afgebroken));

        NotifyNLVerzendException e =
                assertThrows(NotifyNLVerzendException.class, () -> adapter.zoekOpReference(REFERENCE));

        assertEquals(Optional.empty(), e.status());
        assertTrue(afgebroken.get(), "de aanroep is na de grens afgebroken");
    }

    @Test
    @Timeout(5)
    void vraagStatusOp_geenAntwoordBinnenDeGrens_gooitVerzendExceptionEnBreektAf() {
        AtomicBoolean afgebroken = new AtomicBoolean();
        UUID id = UUID.randomUUID();
        Mockito.when(getMessageDataApi.getMessageData(id.toString())).thenReturn(nooitAntwoord(afgebroken));

        NotifyNLVerzendException e = assertThrows(NotifyNLVerzendException.class, () -> adapter.vraagStatusOp(id));

        assertEquals(Optional.empty(), e.status());
        assertTrue(afgebroken.get(), "de aanroep is na de grens afgebroken");
    }

    @Test
    @Timeout(5)
    void verstuurEmail_onderbrokenThread_gooitVerzendExceptionEnBlijftOnderbroken() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().nothing());
        Thread.currentThread().interrupt();

        try {
            NotifyNLVerzendException e = assertThrows(
                    NotifyNLVerzendException.class,
                    () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));

            assertEquals(Optional.empty(), e.status());
            assertTrue(e.getCause().getCause() instanceof InterruptedException, String.valueOf(e.getCause()));
            assertTrue(Thread.currentThread().isInterrupted(), "de onderbreking blijft staan");
        } finally {
            Thread.interrupted();
        }
    }

    // Ook een fout die geen checked exception is, telt als storing.
    @Test
    void verstuurEmail_onverwachteFoutVanDeClient_gooitVerzendExceptionZonderStatus() {
        IllegalStateException fout = new IllegalStateException("onverwacht");
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().failure(fout));

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));

        assertEquals(Optional.empty(), e.status());
        assertSame(fout, e.getCause().getCause());
        assertFalse(Thread.currentThread().isInterrupted(), "geen onderbreking zonder InterruptedException");
    }

    // De echte client levert een fout zonder antwoord als mislukte Uni af, niet als exception bij de aanroep.
    @Test
    void verstuurEmail_nietBereikbaar_gooitVerzendExceptionZonderStatus() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().failure(new ConnectException("connection refused")));

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));

        assertEquals(Optional.empty(), e.status());
        assertFalse(e.isAdresAfgewezen());
    }

    @Test
    void verstuurEmail_geenAntwoord_gooitOnbruikbaarAntwoord() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(Uni.createFrom().nullItem());

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));

        assertTrue(e.isOnbruikbaarAntwoord());
    }

    // Een ValidationError over een ander veld dan het adres ligt niet aan de ontvanger.
    @Test
    void verstuurEmail_validationErrorOpEenAnderVeld_isGeenAdresafwijzing() {
        Mockito.when(sendAMessageApi.sendEmail(any()))
                .thenReturn(
                        Uni.createFrom()
                                .failure(
                                        new WebApplicationException(
                                                fout(
                                                        400,
                                                        "{\"errors\":[{\"error\":\"ValidationError\",\"message\":\"template_id is not a valid UUID\"}],\"status_code\":400}"))));

        NotifyNLVerzendException e = assertThrows(
                NotifyNLVerzendException.class,
                () -> adapter.verstuurEmail("burger@example.nl", TEST_TEMPLATE_ID, Map.of()));

        assertFalse(e.isAdresAfgewezen());
    }

    @Test
    void zoekOpReference_verzendingMetDieReferentie_geeftHaarId() throws Exception {
        UUID gevonden = UUID.randomUUID();
        zoekGeeft(new GetMultipleMessagesResponse()
                .notifications(List.of(
                        new GetOneMessageResponse()
                                .reference("andere")
                                .id(UUID.randomUUID().toString()),
                        new GetOneMessageResponse().reference("poging-1"),
                        new GetOneMessageResponse().reference("poging-1").id(gevonden.toString()))));

        assertEquals(Optional.of(gevonden), adapter.zoekOpReference("poging-1"));
        assertEquals("test-token", authorizationHolder.getBearerToken().orElse(null));
    }

    @Test
    void zoekOpReference_nietsGevonden_isLeeg() throws Exception {
        zoekGeeft(new GetMultipleMessagesResponse()
                .notifications(List.of(new GetOneMessageResponse()
                        .reference("andere")
                        .id(UUID.randomUUID().toString()))));
        assertTrue(adapter.zoekOpReference("poging-1").isEmpty());

        zoekGeeft(new GetMultipleMessagesResponse().notifications(List.of()));
        assertTrue(adapter.zoekOpReference("poging-1").isEmpty());

        zoekGeeft(new GetMultipleMessagesResponse());
        assertTrue(adapter.zoekOpReference("poging-1").isEmpty());

        zoekGeeft(null);
        assertTrue(adapter.zoekOpReference("poging-1").isEmpty());
    }

    @Test
    void zoekOpReference_foutstatus_gooitVerzendExceptionMetStatus() {
        Mockito.when(getMessageDataApi.getMultipleMessagesStatus(isNull(), isNull(), any(), isNull(), isNull()))
                .thenReturn(Uni.createFrom()
                        .failure(
                                new WebApplicationException(Response.status(503).build())));

        NotifyNLVerzendException e =
                assertThrows(NotifyNLVerzendException.class, () -> adapter.zoekOpReference("poging-1"));

        assertEquals(Optional.of(503), e.status());
        assertFalse(e.isOnbruikbaarAntwoord());
    }

    @Test
    void zoekOpReference_nietBereikbaar_gooitVerzendExceptionZonderStatus() {
        TimeoutException storing = new TimeoutException("time-out");
        Mockito.when(getMessageDataApi.getMultipleMessagesStatus(isNull(), isNull(), any(), isNull(), isNull()))
                .thenReturn(Uni.createFrom().failure(storing));

        NotifyNLVerzendException e =
                assertThrows(NotifyNLVerzendException.class, () -> adapter.zoekOpReference("poging-1"));

        assertSame(storing, e.getCause().getCause());
        assertEquals(Optional.empty(), e.status());
    }

    @Test
    void zoekOpReference_ongeldigeApiKey_gooitNotifyNLConfiguratieException() {
        Mockito.when(notifyNLJwtFactory.authorizationHeader(any()))
                .thenThrow(new IllegalArgumentException("Ongeldige key"));

        assertThrows(NotifyNLConfiguratieException.class, () -> adapter.zoekOpReference("poging-1"));
        Mockito.verifyNoInteractions(getMessageDataApi);
    }

    private void zoekGeeft(GetMultipleMessagesResponse antwoord) {
        Mockito.when(getMessageDataApi.getMultipleMessagesStatus(null, null, "poging-1", null, null))
                .thenReturn(Uni.createFrom().item(antwoord));
    }

    // De volgorde is completed_at, sent_at, created_at; een leeg of onleesbaar tijdstip telt als afwezig.
    @ParameterizedTest
    @CsvSource({
        "2030-01-01T10:00:00Z, 2030-01-01T09:00:00Z, 2030-01-01T08:00:00Z, 2030-01-01T10:00:00Z",
        "onleesbaar, 2030-01-01T09:00:00Z, , 2030-01-01T09:00:00Z",
        "onleesbaar, 2030-01-01T09:00:00Z, 2030-01-01T08:00:00Z, 2030-01-01T09:00:00Z",
        "onleesbaar, ' ', 2030-01-01T08:00:00Z, 2030-01-01T08:00:00Z",
        ", , 2030-01-01T08:00:00Z, 2030-01-01T08:00:00Z",
    })
    void vraagStatusOp_geeftStatusEnHetEersteBruikbareTijdstip(
            String completedAt, String sentAt, String createdAt, String verwacht) throws Exception {
        UUID id = UUID.randomUUID();
        Mockito.when(getMessageDataApi.getMessageData(id.toString()))
                .thenReturn(Uni.createFrom()
                        .item(new GetOneMessageResponse()
                                .status("delivered")
                                .completedAt(completedAt)
                                .sentAt(sentAt)
                                .createdAt(createdAt)));

        NotifyNLAfleverstatus status = adapter.vraagStatusOp(id).orElseThrow();

        assertEquals("delivered", status.status());
        assertEquals(OffsetDateTime.parse(verwacht), status.tijdstip());
    }

    @Test
    void vraagStatusOp_zonderTijdstip_geeftNull() throws Exception {
        UUID id = UUID.randomUUID();
        Mockito.when(getMessageDataApi.getMessageData(id.toString()))
                .thenReturn(Uni.createFrom().item(new GetOneMessageResponse().status("sending")));

        assertNull(adapter.vraagStatusOp(id).orElseThrow().tijdstip());
    }

    @Test
    void vraagStatusOp_404VanNotifyNL_isLeeg() throws Exception {
        UUID id = UUID.randomUUID();
        Mockito.when(getMessageDataApi.getMessageData(id.toString()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(Response.status(404)
                                .entity(NotifyNLFixtures.VERZENDING_ONBEKEND)
                                .build())));

        assertTrue(adapter.vraagStatusOp(id).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<html>not found</html>", "{\"message\":\"no route\"}"})
    void vraagStatusOp_404VanEenGateway_isEenSysteemfout(String body) {
        UUID id = UUID.randomUUID();
        Mockito.when(getMessageDataApi.getMessageData(id.toString()))
                .thenReturn(Uni.createFrom()
                        .failure(new WebApplicationException(
                                Response.status(404).entity(body).build())));

        assertTrue(assertThrows(NotifyNLVerzendException.class, () -> adapter.vraagStatusOp(id))
                .isSysteemfout());
    }

    @Test
    void vraagStatusOp_storingOfGeenStatus_gooitVerzendException() {
        UUID fout = UUID.randomUUID();
        UUID onbereikbaar = UUID.randomUUID();
        UUID leeg = UUID.randomUUID();
        UUID geenAntwoord = UUID.randomUUID();
        Mockito.when(getMessageDataApi.getMessageData(geenAntwoord.toString()))
                .thenReturn(Uni.createFrom().nullItem());
        Mockito.when(getMessageDataApi.getMessageData(fout.toString()))
                .thenReturn(Uni.createFrom()
                        .failure(
                                new WebApplicationException(Response.status(500).build())));
        Mockito.when(getMessageDataApi.getMessageData(onbereikbaar.toString()))
                .thenReturn(Uni.createFrom().failure(new TimeoutException("time-out")));
        Mockito.when(getMessageDataApi.getMessageData(leeg.toString()))
                .thenReturn(Uni.createFrom().item(new GetOneMessageResponse()));

        assertThrows(NotifyNLVerzendException.class, () -> adapter.vraagStatusOp(fout));
        assertThrows(NotifyNLVerzendException.class, () -> adapter.vraagStatusOp(onbereikbaar));
        assertThrows(NotifyNLVerzendException.class, () -> adapter.vraagStatusOp(leeg));
        assertThrows(NotifyNLVerzendException.class, () -> adapter.vraagStatusOp(geenAntwoord));
    }

    @Test
    void zoekOpReference_verzendingMetDieReference_geeftHaarId() throws Exception {
        UUID notifyNlId = UUID.randomUUID();
        zoekresultaat(new GetOneMessageResponse().id(notifyNlId.toString()).reference(REFERENCE));

        assertEquals(Optional.of(notifyNlId), adapter.zoekOpReference(REFERENCE));
    }

    // Het id van een andere verzending overnemen zou betekenen dat de eigen e-mail nooit verstuurd wordt
    // en de status van een vreemde verzending aan de notificatie komt te hangen.
    @Test
    void zoekOpReference_alleenEenVerzendingMetEenAndereReference_isLeeg() throws Exception {
        zoekresultaat(
                new GetOneMessageResponse().id(UUID.randomUUID().toString()).reference("een-andere-reference"));

        assertTrue(adapter.zoekOpReference(REFERENCE).isEmpty());
    }

    @Test
    void zoekOpReference_tussenAndereVerzendingen_kiestDieMetDeEigenReference() throws Exception {
        UUID notifyNlId = UUID.randomUUID();
        zoekresultaat(
                new GetOneMessageResponse().id(UUID.randomUUID().toString()).reference("een-andere-reference"),
                new GetOneMessageResponse().id(UUID.randomUUID().toString()),
                new GetOneMessageResponse().id(notifyNlId.toString()).reference(REFERENCE));

        assertEquals(Optional.of(notifyNlId), adapter.zoekOpReference(REFERENCE));
    }

    @Test
    void zoekOpReference_geenAntwoordGeenLijstOfGeenId_isLeeg() throws Exception {
        Mockito.when(getMessageDataApi.getMultipleMessagesStatus(isNull(), isNull(), eq(REFERENCE), isNull(), isNull()))
                .thenReturn(Uni.createFrom().nullItem())
                .thenReturn(Uni.createFrom().item(new GetMultipleMessagesResponse().notifications(null)))
                .thenReturn(Uni.createFrom()
                        .item(new GetMultipleMessagesResponse()
                                .notifications(List.of(new GetOneMessageResponse().reference(REFERENCE)))));

        assertTrue(adapter.zoekOpReference(REFERENCE).isEmpty(), "geen antwoord");
        assertTrue(adapter.zoekOpReference(REFERENCE).isEmpty(), "antwoord zonder lijst");
        assertTrue(adapter.zoekOpReference(REFERENCE).isEmpty(), "verzending zonder id");
    }

    @Test
    void zoekOpReference_ongeldigId_gooitOnbruikbaarAntwoord() {
        zoekresultaat(new GetOneMessageResponse().id("geen-uuid").reference(REFERENCE));

        NotifyNLVerzendException fout =
                assertThrows(NotifyNLVerzendException.class, () -> adapter.zoekOpReference(REFERENCE));

        assertTrue(fout.isOnbruikbaarAntwoord());
    }

    @Test
    void zoekOpReference_storingBijNotifyNL_gooitVerzendException() {
        Mockito.when(getMessageDataApi.getMultipleMessagesStatus(isNull(), isNull(), eq(REFERENCE), isNull(), isNull()))
                .thenReturn(Uni.createFrom()
                        .failure(
                                new WebApplicationException(Response.status(500).build())))
                .thenReturn(Uni.createFrom().failure(new ConnectException("connection refused")));

        assertThrows(NotifyNLVerzendException.class, () -> adapter.zoekOpReference(REFERENCE), "een 500");
        assertThrows(NotifyNLVerzendException.class, () -> adapter.zoekOpReference(REFERENCE), "niet bereikbaar");
    }

    private void zoekresultaat(GetOneMessageResponse... verzendingen) {
        Mockito.when(getMessageDataApi.getMultipleMessagesStatus(isNull(), isNull(), eq(REFERENCE), isNull(), isNull()))
                .thenReturn(
                        Uni.createFrom().item(new GetMultipleMessagesResponse().notifications(List.of(verzendingen))));
    }

    // Een aanroep die nooit antwoordt en bijhoudt of hij is geannuleerd: de REST-client breekt het
    // lopende verzoek pas af bij een annulering.
    private static <T> Uni<T> nooitAntwoord(AtomicBoolean afgebroken) {
        return Uni.createFrom().<T>nothing().onCancellation().invoke(() -> afgebroken.set(true));
    }
}
