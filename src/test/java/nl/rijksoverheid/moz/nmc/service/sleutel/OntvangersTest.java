package nl.rijksoverheid.moz.nmc.service.sleutel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.testhelper.NotificatieFixtures;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("unit")
class OntvangersTest {

    private static final Ontvanger BEDRIJF = new Ontvanger(Ontvanger.Soort.KVK, "12345678");
    private static final Ontvanger BURGER = Ontvanger.email("burger@example.nl");

    private final NotificatieRepository notificatieRepository = mock(NotificatieRepository.class);
    private final Sleutelbeheer sleutelbeheer = mock(Sleutelbeheer.class);
    private final Ontvangers ontvangers = new Ontvangers(notificatieRepository, sleutelbeheer);

    @Test
    void van_geenNotificaties_geeftNiemandEnZoektNietsOp() {
        assertEquals(new Ontvangers.Resultaat(Set.of(), false, false), ontvangers.van(List.of()));

        verifyNoInteractions(notificatieRepository, sleutelbeheer);
    }

    @Test
    void van_eenNotificatie_geeftHaarOntvanger() {
        Notificatie notificatie = notificatieVoor(BEDRIJF);
        when(notificatieRepository.metIds(any())).thenReturn(List.of(notificatie));

        assertEquals(
                new Ontvangers.Resultaat(Set.of(BEDRIJF), false, false), ontvangers.van(List.of(notificatie.getId())));
    }

    /** De receiptopslag heeft de notificatie al geladen en leest haar niet nog eens. */
    @Test
    void van_geladenNotificatie_geeftHaarOntvangerZonderDeDatabase() {
        Notificatie notificatie = notificatieVoor(BURGER);

        assertEquals(new Ontvangers.Resultaat(Set.of(BURGER), false, false), ontvangers.van(notificatie));

        verifyNoInteractions(notificatieRepository);
    }

    @Test
    void van_verschillendeOntvangers_geeftZeAllebei() {
        Notificatie eerste = notificatieVoor(BEDRIJF);
        Notificatie tweede = notificatieVoor(BURGER);
        when(notificatieRepository.metIds(any())).thenReturn(List.of(eerste, tweede));

        assertEquals(
                new Ontvangers.Resultaat(Set.of(BEDRIJF, BURGER), false, false),
                ontvangers.van(List.of(eerste.getId(), tweede.getId())));
    }

    /** Meerdere events van één notificatie, en twee notificaties aan dezelfde ontvanger: één betrokkene. */
    @Test
    void van_dezelfdeOntvangerVaker_geeftHemEenKeerEnOntsleuteltElkeNotificatieEenKeer() {
        Notificatie eerste = notificatieVoor(BEDRIJF);
        Notificatie tweede = notificatieVoor(BEDRIJF);
        when(notificatieRepository.metIds(any())).thenReturn(List.of(eerste, tweede));

        assertEquals(
                new Ontvangers.Resultaat(Set.of(BEDRIJF), false, false),
                ontvangers.van(List.of(eerste.getId(), eerste.getId(), tweede.getId(), eerste.getId())));

        verify(sleutelbeheer, times(1)).ontsleutelOntvanger(eq(eerste.getId()), any());
        verify(sleutelbeheer, times(1)).ontsleutelOntvanger(eq(tweede.getId()), any());
    }

    /** Een gewiste sleutel of een defecte rij komt met herhalen niet terug; de andere ontvangers tellen wel mee. */
    @ParameterizedTest
    @MethodSource("blijvendeOntsleutelfouten")
    void van_ontvangerBlijvendNietTeOntsleutelen_meldtOnbekendEnGeeftDeAnderen(OntsleutelenMisluktException fout) {
        Notificatie leesbaar = notificatieVoor(BURGER);
        Notificatie onleesbaar = notificatie();
        when(sleutelbeheer.ontsleutelOntvanger(eq(onleesbaar.getId()), any())).thenThrow(fout);
        when(notificatieRepository.metIds(any())).thenReturn(List.of(onleesbaar, leesbaar));

        assertEquals(
                new Ontvangers.Resultaat(Set.of(BURGER), true, false),
                ontvangers.van(List.of(onleesbaar.getId(), leesbaar.getId())));
    }

    static Stream<OntsleutelenMisluktException> blijvendeOntsleutelfouten() {
        return Stream.of(
                new SleutelGewistException("De notificatie heeft geen sleutel"),
                new OntsleutelenMisluktException("Versleutelde waarde is gewijzigd"));
    }

    /** De onderhoudstaak kan een notificatie verwijderen tussen het lezen van de events en het opzoeken. */
    @Test
    void van_notificatieIntussenVerwijderd_meldtOnbekend() {
        Notificatie gebleven = notificatieVoor(BEDRIJF);
        when(notificatieRepository.metIds(any())).thenReturn(List.of(gebleven));

        assertEquals(
                new Ontvangers.Resultaat(Set.of(BEDRIJF), true, false),
                ontvangers.van(List.of(UUID.randomUUID(), gebleven.getId())));
    }

    /** Een herhaling kan wel alle ontvangers geven, dus een deel teruggeven zou de logregels onvolledig maken. */
    @Test
    void van_kekOntbreekt_meldtHetZonderOntvangers() {
        Notificatie leesbaar = notificatieVoor(BEDRIJF);
        Notificatie nieuweKek = notificatie();
        when(sleutelbeheer.ontsleutelOntvanger(eq(nieuweKek.getId()), any()))
                .thenThrow(new KekOntbreektException("KEK-versie 2 is niet geconfigureerd"));
        when(notificatieRepository.metIds(any())).thenReturn(List.of(leesbaar, nieuweKek));

        assertEquals(
                new Ontvangers.Resultaat(Set.of(), false, true),
                ontvangers.van(List.of(leesbaar.getId(), nieuweKek.getId())));
    }

    private Notificatie notificatieVoor(Ontvanger ontvanger) {
        Notificatie notificatie = notificatie();
        when(sleutelbeheer.ontsleutelOntvanger(eq(notificatie.getId()), any())).thenReturn(ontvanger);

        return notificatie;
    }

    private static Notificatie notificatie() {
        return new Notificatie(NotificatieFixtures.DV_ID, OffsetDateTime.parse("2026-01-15T09:00:00Z"));
    }
}
