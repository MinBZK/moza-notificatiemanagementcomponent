package nl.rijksoverheid.moz.nmc.service.aanname;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.VersleuteldeGegevens;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.BerichtType;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.Verzendbeleid;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.postgresql.util.ServerErrorMessage;

// Het standaardquotum komt uit de configuratie; AannameServiceTest draait zonder, dus hier zonder Quarkus.
@Tag("unit")
class AannameQuotumTest {

    private static final UUID DV_ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

    private final DienstverlenerRepository dienstverlenerRepository = mock(DienstverlenerRepository.class);
    private final NotificatieRepository notificatieRepository = mock(NotificatieRepository.class);
    private final Overgangsfunctie overgangsfunctie = mock(Overgangsfunctie.class);
    private final TaakRepository taakRepository = mock(TaakRepository.class);

    @Test
    void neemAan_geenQuotumInHetRegister_gebruiktHetStandaardquotum() {
        zetRegister(Optional.empty(), 2);

        QuotumOverschredenException fout = assertThrows(
                QuotumOverschredenException.class,
                () -> aannameService(Optional.of(2)).neemAan(opdracht()));

        assertEquals("Het quotum van 2 notificaties per dag is bereikt", fout.getMessage());
    }

    @Test
    void neemAan_quotumInHetRegister_gaatVoorHetStandaardquotum() {
        zetRegister(Optional.of(1), 1);

        QuotumOverschredenException fout = assertThrows(
                QuotumOverschredenException.class,
                () -> aannameService(Optional.of(100)).neemAan(opdracht()));

        assertEquals("Het quotum van 1 notificaties per dag is bereikt", fout.getMessage());
    }

    @Test
    void neemAan_teltVanafHetBeginVanDeDagInUtc() {
        zetRegister(Optional.of(1), 1);
        Clock vlakVoorMiddernacht = Clock.fixed(Instant.parse("2030-01-01T23:59:30Z"), ZoneOffset.UTC);

        assertThrows(
                QuotumOverschredenException.class,
                () -> aannameService(Optional.empty(), vlakVoorMiddernacht).neemAan(opdracht()));

        verify(notificatieRepository).telAangenomenSinds(DV_ID, OffsetDateTime.parse("2030-01-01T00:00:00Z"));
    }

    @Test
    void neemAan_dienstverlenerNietInHetRegister_weigert() {
        AannameService aannameService = aannameService(Optional.of(1));

        IllegalStateException fout =
                assertThrows(IllegalStateException.class, () -> aannameService.neemAan(opdracht()));

        assertEquals("Dienstverlener " + DV_ID + " staat niet in het register", fout.getMessage());
    }

    // De controle vooraf gaat voor het register en het quotum: een herhaling is geen nieuwe aanvraag.
    @Test
    void neemAan_referentieIdBestaatAl_weigertVoorHetQuotumEnSlaatNietsOp() {
        zetRegister(Optional.of(1), 1);
        AannameOpdracht opdracht = opdracht();
        when(notificatieRepository.bestaatMetReferentieId(DV_ID, opdracht.referentieId()))
                .thenReturn(true);

        assertThrows(
                ReferentieIdBestaatAlException.class,
                () -> aannameService(Optional.empty()).neemAan(opdracht));

        verifyNoInteractions(overgangsfunctie, taakRepository, dienstverlenerRepository);
    }

    // Twee gelijktijdige aanvragen komen allebei langs de controle vooraf; de tweede botst op de unieke index.
    // Hibernate kent de naam van de constraint hier niet, zoals bij een server met een andere lc_messages.
    @Test
    void neemAan_insertBotstOpDeIndexVanDeReferentieId_weigertEnPlantGeenVerzendtaak() {
        zetRegister(Optional.empty(), 0);
        when(overgangsfunctie.neemAan(any())).thenThrow(botsingOp(NotificatieRepository.REFERENTIE_ID_INDEX));
        AannameOpdracht opdracht = opdracht();

        ReferentieIdBestaatAlException fout = assertThrows(
                ReferentieIdBestaatAlException.class,
                () -> aannameService(Optional.empty()).neemAan(opdracht));

        assertEquals(
                "Er is al een notificatie aangenomen met referentieId " + opdracht.referentieId()
                        + ". Elke notificatie moet een unieke referentieId hebben.",
                fout.getMessage());
        verifyNoInteractions(taakRepository);
    }

    // Een botsing op iets anders dan de referentieId is geen herhaling en mag er niet voor doorgaan.
    @Test
    void neemAan_insertBotstOpEenAndereConstraint_gooitDieFoutDoor() {
        zetRegister(Optional.empty(), 0);
        ConstraintViolationException andere = botsingOp("notificatie_pkey");
        when(overgangsfunctie.neemAan(any())).thenThrow(andere);

        ConstraintViolationException fout = assertThrows(
                ConstraintViolationException.class,
                () -> aannameService(Optional.empty()).neemAan(opdracht()));

        assertSame(andere, fout);
        verifyNoInteractions(taakRepository);
    }

    @Test
    void neemAan_botsingZonderFoutVanDeServer_gooitDieFoutDoor() {
        zetRegister(Optional.empty(), 0);
        ConstraintViolationException zonderServerfout = new ConstraintViolationException(
                "dubbel", new PSQLException("dubbel", PSQLState.UNIQUE_VIOLATION), null);
        when(overgangsfunctie.neemAan(any())).thenThrow(zonderServerfout);

        ConstraintViolationException fout = assertThrows(
                ConstraintViolationException.class,
                () -> aannameService(Optional.empty()).neemAan(opdracht()));

        assertSame(zonderServerfout, fout);
    }

    @Test
    void standaardquotumNul_laatDeApplicatieNietStarten() {
        assertThrows(IllegalStateException.class, () -> aannameService(Optional.of(0)));
    }

    // De velden van een foutmelding van PostgreSQL: S ernst, C SQLState, M tekst, n constraint.
    private static ConstraintViolationException botsingOp(String constraint) {
        ServerErrorMessage melding = new ServerErrorMessage(String.join(
                "\0",
                "SFOUT",
                "C23505",
                "Mdubbele sleutelwaarde schendt unieke beperking \u201c" + constraint + "\u201d",
                "n" + constraint));

        return new ConstraintViolationException("dubbel", new PSQLException(melding), null);
    }

    private void zetRegister(Optional<Integer> quotum, long vandaagAangenomen) {
        Dienstverlener dienstverlener = mock(Dienstverlener.class);
        when(dienstverlener.getQuotumPerDag()).thenReturn(quotum);
        when(dienstverlenerRepository.findById(DV_ID)).thenReturn(dienstverlener);
        when(notificatieRepository.telAangenomenSinds(eq(DV_ID), any(OffsetDateTime.class)))
                .thenReturn(vandaagAangenomen);
    }

    private AannameService aannameService(Optional<Integer> standaardQuotum) {
        return aannameService(standaardQuotum, Clock.systemUTC());
    }

    private AannameService aannameService(Optional<Integer> standaardQuotum, Clock clock) {
        return new AannameService(
                overgangsfunctie,
                sleutelbeheer(),
                () -> DV_ID,
                dienstverlenerRepository,
                notificatieRepository,
                taakRepository,
                verzendbeleid(),
                clock,
                standaardQuotum);
    }

    private static Sleutelbeheer sleutelbeheer() {
        Sleutelbeheer sleutelbeheer = mock(Sleutelbeheer.class);
        when(sleutelbeheer.versleutel(any(), any(), any()))
                .thenReturn(new VersleuteldeGegevens(new byte[] {1}, new byte[] {2}, new byte[] {3}, 1));

        return sleutelbeheer;
    }

    private static Verzendbeleid verzendbeleid() {
        Verzendbeleid verzendbeleid = mock(Verzendbeleid.class);
        when(verzendbeleid.geldigheid(any())).thenReturn(Duration.ofDays(7));

        return verzendbeleid;
    }

    private static AannameOpdracht opdracht() {
        return new AannameOpdracht(
                UUID.randomUUID(),
                Regie.DECENTRAAL,
                Ontvanger.email("burger@example.nl"),
                null,
                BerichtType.DEMO_TEMPLATE,
                null);
    }
}
