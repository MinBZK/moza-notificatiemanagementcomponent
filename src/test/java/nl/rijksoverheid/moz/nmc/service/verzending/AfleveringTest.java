package nl.rijksoverheid.moz.nmc.service.verzending;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLConfiguratieException;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendAdapter;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendException;
import nl.rijksoverheid.moz.nmc.client.profielservice.GeenEmailadresGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceException;
import nl.rijksoverheid.moz.nmc.config.NotifyConfig;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOntbreektException;
import nl.rijksoverheid.moz.nmc.service.sleutel.OntsleutelenMisluktException;
import nl.rijksoverheid.moz.nmc.service.sleutel.SleutelGewistException;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;
import nl.rijksoverheid.moz.nmc.service.taak.TaakVerlorenException;
import nl.rijksoverheid.moz.nmc.testhelper.LogVanger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

// Zonder Quarkus: de adapters zijn gemockt, zodat elke fout los op haar uitkomst te toetsen is.
@Tag("unit")
class AfleveringTest {

    private static final String EMAIL = "ontvanger@example.nl";
    private static final String TEMPLATE_ID = "template";
    private static final Map<String, String> PERSONALISATION = Map.of("naam", "Test");
    private static final UUID NOTIFICATIE_ID = UUID.randomUUID();
    private static final UUID POGING_ID = UUID.randomUUID();
    private static final UUID NOTIFY_ID = UUID.randomUUID();
    private static final Duration AFWIJZING_UITSTEL = Duration.ofHours(1);

    private final Adresbepaling adresbepaling = mock(Adresbepaling.class);
    private final NotifyNLVerzendAdapter verzendAdapter = mock(NotifyNLVerzendAdapter.class);
    private final TaakHandler.Lease lease = mock(TaakHandler.Lease.class);
    private final MeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final Aflevering aflevering = new Aflevering(adresbepaling, verzendAdapter, notifyConfig(), meterRegistry);

    @Test
    void lever_eersteClaim_verstuurtMetHetPogingIdAlsReferenceNaHetVerlengenVanDeLease() throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(EMAIL, TEMPLATE_ID, PERSONALISATION, POGING_ID.toString()))
                .thenReturn(NOTIFY_ID);

        assertEquals(
                new Aflevering.Aangeboden(NOTIFY_ID, Aflevering.Aansluiting.WERKT),
                aflevering.lever(verzending, lease));

        InOrder volgorde = inOrder(adresbepaling, lease, verzendAdapter);
        volgorde.verify(adresbepaling).emailAdres(verzending);
        volgorde.verify(lease).verleng();
        volgorde.verify(verzendAdapter).verstuurEmail(EMAIL, TEMPLATE_ID, PERSONALISATION, POGING_ID.toString());
        verify(verzendAdapter, never()).zoekOpReference(any());
    }

    // Ook na geldig_tot: een e-mail die al bij NotifyNL ligt, loopt door. Er is nu niets verstuurd, dus de
    // aansluiting blijft onbekend.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lever_herclaimDieAlBijNotifyNLLigt_geeftHetGevondenIdZonderTeVersturen(boolean verlopen) throws Exception {
        when(verzendAdapter.zoekOpReference(POGING_ID.toString())).thenReturn(Optional.of(NOTIFY_ID));

        assertEquals(
                new Aflevering.Aangeboden(NOTIFY_ID, Aflevering.Aansluiting.ONBEKEND),
                aflevering.lever(verzending(true, verlopen), lease));

        verifyNoInteractions(adresbepaling, lease);
        verify(verzendAdapter, never()).verstuurEmail(any(), any(), any(), any());
    }

    @Test
    void lever_herclaimDieNietBijNotifyNLLigt_verstuurtAlsnog() throws Exception {
        Verzending verzending = verzending(true, false);
        when(verzendAdapter.zoekOpReference(POGING_ID.toString())).thenReturn(Optional.empty());
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(EMAIL, TEMPLATE_ID, PERSONALISATION, POGING_ID.toString()))
                .thenReturn(NOTIFY_ID);

        assertEquals(
                new Aflevering.Aangeboden(NOTIFY_ID, Aflevering.Aansluiting.WERKT),
                aflevering.lever(verzending, lease));
        verify(lease).verleng();
    }

    @Test
    void lever_verlopenHerclaimDieNietBijNotifyNLLigt_geeftVerlopenZonderAdresOfVerzending() throws Exception {
        when(verzendAdapter.zoekOpReference(POGING_ID.toString())).thenReturn(Optional.empty());

        assertEquals(
                new Aflevering.Eindstatus(NotificatieStatus.VERLOPEN, Reden.VERLOPEN),
                aflevering.lever(verzending(true, true), lease));

        verifyNoInteractions(adresbepaling, lease);
        verify(verzendAdapter, never()).verstuurEmail(any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lever_partijOfAdresOntbreekt_geeftNietBezorgbaarZonderTeVersturen(boolean partijOntbreekt) throws Exception {
        Verzending verzending = verzending(false, false);
        RuntimeException fout = partijOntbreekt
                ? new PartijNietGevondenException("geen partij")
                : new GeenEmailadresGevondenException("geen adres");
        when(adresbepaling.emailAdres(verzending)).thenThrow(fout);

        assertEquals(
                new Aflevering.Eindstatus(NotificatieStatus.NIET_BEZORGBAAR, Reden.GEEN_CONTACTGEGEVENS),
                aflevering.lever(verzending, lease));

        verifyNoInteractions(lease);
        verify(verzendAdapter, never()).verstuurEmail(any(), any(), any(), any());
    }

    // Ook een 400 van de Profielservice stelt uit: een gewijzigd contract zou anders elke centrale notificatie
    // op een eindstatus zetten.
    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 500, 503})
    void lever_foutVanDeProfielservice_steltUitZonderPoging(int status) throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending))
                .thenThrow(new ProfielServiceException("fout", new WebApplicationException(status)));

        assertEquals(new Aflevering.Uitstel(false), aflevering.lever(verzending, lease));
        verify(verzendAdapter, never()).verstuurEmail(any(), any(), any(), any());
        assertEquals(status == 401 || status == 403 ? 1 : 0, teller("nmc.profielservice.geweigerd"));
    }

    // Een geweigerde aanroep ligt aan het NMC en hoort als ERROR op te vallen; een storing elders is een WARN.
    @ParameterizedTest
    @CsvSource({"400, SEVERE", "401, SEVERE", "403, SEVERE", "404, WARNING", "500, WARNING", "503, WARNING"})
    void lever_foutVanDeProfielservice_logtEenGeweigerdeAanroepAlsError(int status, String niveau) {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending))
                .thenThrow(new ProfielServiceException("fout", new WebApplicationException(status)));

        try (LogVanger vanger = LogVanger.van(Aflevering.class)) {
            aflevering.lever(verzending, lease);

            assertEquals(1, vanger.regelsOpNiveau(Level.parse(niveau)).size());
        }
    }

    @ParameterizedTest
    @CsvSource({"false, SEVERE", "true, WARNING"})
    void lever_foutVanNotifyNL_logtEenAfwijzingAlsError(boolean systeemfout, String niveau) throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(any(), any(), any(), any()))
                .thenThrow(
                        systeemfout
                                ? NotifyNLVerzendException.systeemfout("fout", new WebApplicationException(503))
                                : NotifyNLVerzendException.afgewezen("fout", new WebApplicationException(400)));

        try (LogVanger vanger = LogVanger.van(Aflevering.class)) {
            aflevering.lever(verzending, lease);

            assertEquals(1, vanger.regelsOpNiveau(Level.parse(niveau)).size());
        }
    }

    @Test
    void lever_profielserviceNietBereikbaar_steltUitZonderPoging() throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending))
                .thenThrow(new ProfielServiceException("fout", new ProcessingException("time-out")));

        assertEquals(new Aflevering.Uitstel(false), aflevering.lever(verzending, lease));
        verify(verzendAdapter, never()).verstuurEmail(any(), any(), any(), any());
    }

    @Test
    void lever_ongeldigeNotifyNLConfiguratieBijVersturen_steltUitZonderPoging() throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(any(), any(), any(), any()))
                .thenThrow(new NotifyNLConfiguratieException("geen key", null));

        assertEquals(
                new Aflevering.Uitstel(false, Optional.empty(), Aflevering.Aansluiting.FAALT),
                aflevering.lever(verzending, lease));
    }

    @Test
    void lever_ongeldigeNotifyNLConfiguratieBijHetZoeken_steltUitZonderTeVersturen() throws Exception {
        when(verzendAdapter.zoekOpReference(POGING_ID.toString()))
                .thenThrow(new NotifyNLConfiguratieException("geen key", null));

        assertEquals(
                new Aflevering.Uitstel(false, Optional.empty(), Aflevering.Aansluiting.FAALT),
                aflevering.lever(verzending(true, false), lease));
        verifyNoInteractions(adresbepaling);
        verify(verzendAdapter, never()).verstuurEmail(any(), any(), any(), any());
    }

    // NotifyNL verwerkte de aanroep, dus een afgewezen adres telt voor de pauze als een geslaagde verzending.
    @Test
    void lever_adresAfgewezenDoorNotifyNL_geeftNietBezorgbaar() throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(any(), any(), any(), any()))
                .thenThrow(NotifyNLVerzendException.adresAfgewezen("ongeldig adres", new WebApplicationException(400)));

        assertEquals(
                new Aflevering.Eindstatus(
                        NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR, Aflevering.Aansluiting.WERKT),
                aflevering.lever(verzending, lease));
    }

    // Hetzelfde verzoek geeft weer dezelfde fout, dus herhalen heeft geen zin.
    @Test
    void lever_gegevensAfgewezenDoorNotifyNL_geeftTechnischMislukt() throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(any(), any(), any(), any()))
                .thenThrow(NotifyNLVerzendException.notificatieAfgewezen(
                        "personalisation ontbreekt", new WebApplicationException(400)));

        assertEquals(
                new Aflevering.Eindstatus(
                        NotificatieStatus.TECHNISCH_MISLUKT, Reden.TECHNISCH, Aflevering.Aansluiting.WERKT),
                aflevering.lever(verzending, lease));
    }

    @Test
    void lever_antwoordZonderBruikbaarId_kostEenPoging() throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(any(), any(), any(), any()))
                .thenThrow(NotifyNLVerzendException.onbruikbaarAntwoord("geen id", null));

        assertEquals(new Aflevering.Uitstel(true), aflevering.lever(verzending, lease));
    }

    // De oorzaak kan in de configuratie van het NMC liggen: wachten op herstel, zonder poging en zonder pauze.
    @Test
    void lever_versturenAfgewezenDoorNotifyNL_wachtOpHerstelZonderPoging() throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(any(), any(), any(), any()))
                .thenThrow(NotifyNLVerzendException.afgewezen("team-only key", new WebApplicationException(400)));

        assertEquals(
                new Aflevering.Uitstel(false, Optional.of(AFWIJZING_UITSTEL), Aflevering.Aansluiting.WERKT),
                aflevering.lever(verzending, lease));
        assertEquals(1, teller("nmc.notify.uitgestelde-afwijzingen"));
    }

    @Test
    void lever_zoekenOpReferenceAfgewezenDoorNotifyNL_kostEenPoging() throws Exception {
        when(verzendAdapter.zoekOpReference(POGING_ID.toString()))
                .thenThrow(NotifyNLVerzendException.afgewezen("fout", new WebApplicationException(400)));

        assertEquals(new Aflevering.Uitstel(true), aflevering.lever(verzending(true, false), lease));
        assertEquals(0, teller("nmc.notify.uitgestelde-afwijzingen"));
        verifyNoInteractions(adresbepaling);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void lever_systeemfoutBijNotifyNL_steltUitZonderPogingEnMeldtDatDeAansluitingFaalt(boolean zonderAntwoord)
            throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        when(verzendAdapter.verstuurEmail(any(), any(), any(), any()))
                .thenThrow(NotifyNLVerzendException.systeemfout(
                        "fout",
                        zonderAntwoord ? new ProcessingException("time-out") : new WebApplicationException(503)));

        assertEquals(
                new Aflevering.Uitstel(false, Optional.empty(), Aflevering.Aansluiting.FAALT),
                aflevering.lever(verzending, lease));
    }

    @Test
    void lever_systeemfoutBijHetZoekenOpReference_steltUitZonderTeVersturen() throws Exception {
        when(verzendAdapter.zoekOpReference(POGING_ID.toString()))
                .thenThrow(NotifyNLVerzendException.systeemfout("fout", new WebApplicationException(503)));

        assertEquals(
                new Aflevering.Uitstel(false, Optional.empty(), Aflevering.Aansluiting.FAALT),
                aflevering.lever(verzending(true, false), lease));
        verifyNoInteractions(adresbepaling);
        verify(verzendAdapter, never()).verstuurEmail(any(), any(), any(), any());
    }

    @Test
    void lever_leaseVerloren_gooitDeExceptionDoorZonderTeVersturen() throws Exception {
        Verzending verzending = verzending(false, false);
        when(adresbepaling.emailAdres(verzending)).thenReturn(EMAIL);
        TaakVerlorenException verloren = new TaakVerlorenException(mock(Taak.class));
        doThrow(verloren).when(lease).verleng();

        assertSame(verloren, assertThrows(TaakVerlorenException.class, () -> aflevering.lever(verzending, lease)));
        verify(verzendAdapter, never()).verstuurEmail(any(), any(), any(), any());
    }

    @Test
    void bijOntsleutelfout_kekVersieOntbreekt_steltUitZonderPoging() {
        assertEquals(
                new Aflevering.Uitstel(false),
                Aflevering.bijOntsleutelfout(new KekOntbreektException("geen KEK"), NOTIFICATIE_ID));
    }

    @Test
    void bijOntsleutelfout_sleutelGewist_isNietMeerTeVerzenden() {
        assertEquals(
                new Aflevering.NietMeerTeVerzenden(),
                Aflevering.bijOntsleutelfout(new SleutelGewistException("gewist"), NOTIFICATIE_ID));
    }

    @Test
    void bijOntsleutelfout_gaatNietOpen_isNietMeerTeVerzenden() {
        assertEquals(
                new Aflevering.NietMeerTeVerzenden(),
                Aflevering.bijOntsleutelfout(new OntsleutelenMisluktException("kapot"), NOTIFICATIE_ID));
    }

    private static NotifyConfig notifyConfig() {
        NotifyConfig config = mock(NotifyConfig.class);
        when(config.afwijzingUitstel()).thenReturn(AFWIJZING_UITSTEL);

        return config;
    }

    private double teller(String naam) {
        return meterRegistry.get(naam).counter().count();
    }

    private static Verzending verzending(boolean herclaim, boolean verlopen) {
        return new Verzending(
                NOTIFICATIE_ID,
                UUID.randomUUID(),
                POGING_ID,
                herclaim,
                verlopen,
                Ontvanger.email(EMAIL),
                Regie.DECENTRAAL,
                "Dienstverlener",
                "dienst",
                TEMPLATE_ID,
                PERSONALISATION,
                "trace");
    }
}
