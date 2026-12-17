package nl.rijksoverheid.moz.nmc.service.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptBeslissing.AlleenVastleggen;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptBeslissing.Herverzending;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptBeslissing.HerverzendingAlGepland;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptBeslissing.Overgang;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptBeslissing.Waarom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Toetst de beslissing per controle, met beide kanten van elke voorwaarde. Elke test legt ook vast welke
 * feiten de beslissing vroeg, en in welke volgorde: de verwerker beantwoordt twee ervan met een query, en die
 * mogen niet vaker of eerder komen dan nodig.
 */
@Tag("unit")
class ReceiptBeslissingTest {

    private final VasteFeiten feiten = new VasteFeiten();

    @Test
    void beslis_bezorgdMetTechnischeFout_alleenVastleggenZonderDeTermijnTeVragen() {
        assertEquals(
                new AlleenVastleggen(Waarom.BEZORGD_ZONDER_OVERGANG),
                beslis(NotificatieStatus.BEZORGD, PogingStatus.TECHNISCH_MISLUKT, PogingStatus.BEZORGD));
        assertEquals(List.of(), feiten.gevraagd);
    }

    @ParameterizedTest
    @EnumSource(
            value = PogingStatus.class,
            names = {"TIJDELIJK_MISLUKT", "PERMANENT_MISLUKT"})
    void beslis_bezorgdMetFaalreceiptBuitenDeTermijn_alleenVastleggen(PogingStatus uitkomst) {
        feiten.binnen = false;

        assertEquals(
                new AlleenVastleggen(Waarom.BEZORGD_ZONDER_OVERGANG),
                beslis(NotificatieStatus.BEZORGD, uitkomst, PogingStatus.BEZORGD));
        assertEquals(List.of("binnen"), feiten.gevraagd);
    }

    @Test
    void beslis_bezorgdMetFaalreceiptBinnenDeTermijnTerwijlEenAnderePogingBezorgdIs_alleenVastleggen() {
        feiten.andereBezorgd = true;

        assertEquals(
                new AlleenVastleggen(Waarom.ANDERE_POGING_BEZORGD),
                beslis(NotificatieStatus.BEZORGD, PogingStatus.PERMANENT_MISLUKT, PogingStatus.BEZORGD));
        assertEquals(List.of("binnen", "andereBezorgd"), feiten.gevraagd);
    }

    @Test
    void beslis_bezorgdMetFaalreceiptBinnenDeTermijnOpDeEnigeBezorgdePoging_geeftDeOvergang() {
        assertEquals(
                new Overgang(NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR),
                beslis(NotificatieStatus.BEZORGD, PogingStatus.PERMANENT_MISLUKT, PogingStatus.BEZORGD));
        assertEquals(List.of("binnen", "andereBezorgd", "laatste", "herverzendbaar", "verlopen"), feiten.gevraagd);
    }

    @Test
    void beslis_bezorgdMetFaalreceiptVoorEenPogingDieNietDeLaatsteIs_alleenVastleggen() {
        feiten.laatste = false;

        assertEquals(
                new AlleenVastleggen(Waarom.NIET_LAATSTE_POGING),
                beslis(NotificatieStatus.BEZORGD, PogingStatus.TIJDELIJK_MISLUKT, PogingStatus.BEZORGD));
        assertEquals(List.of("binnen", "andereBezorgd", "laatste"), feiten.gevraagd);
    }

    @Test
    void beslis_faalreceiptVoorEenPogingDieNietDeLaatsteIs_vraagtNietsOverDeBezorging() {
        feiten.laatste = false;

        assertEquals(
                new AlleenVastleggen(Waarom.NIET_LAATSTE_POGING),
                beslis(NotificatieStatus.VERZONDEN, PogingStatus.PERMANENT_MISLUKT, PogingStatus.VERZONDEN));
        assertEquals(List.of("laatste"), feiten.gevraagd);
    }

    // Een bezorging gaat altijd voor, ook op een bezorgde notificatie en op een oudere poging.
    @ParameterizedTest
    @EnumSource(
            value = NotificatieStatus.class,
            names = {"VERZONDEN", "BEZORGD", "BEZORGSTATUS_ONBEKEND"})
    void beslis_bezorging_geeftBezorgdZonderTeVragenNaarAnderePogingen(NotificatieStatus status) {
        feiten.laatste = false;
        feiten.andereBezorgd = true;

        assertEquals(
                new Overgang(NotificatieStatus.BEZORGD, null),
                beslis(status, PogingStatus.BEZORGD, PogingStatus.VERZONDEN));
        assertEquals(List.of("herverzendbaar", "verlopen"), feiten.gevraagd);
    }

    @ParameterizedTest
    @EnumSource(
            value = PogingStatus.class,
            names = {"TIJDELIJK_MISLUKT", "TECHNISCH_MISLUKT"})
    void beslis_tijdelijkeOfTechnischeFoutOpBezorgstatusOnbekend_alleenVastleggen(PogingStatus uitkomst) {
        feiten.herverzendbaar = true;

        assertEquals(
                new AlleenVastleggen(Waarom.BEZORGSTATUS_ONBEKEND),
                beslis(NotificatieStatus.BEZORGSTATUS_ONBEKEND, uitkomst, PogingStatus.VERZONDEN));
        assertEquals(List.of("laatste"), feiten.gevraagd);
    }

    @Test
    void beslis_permanenteFoutOpBezorgstatusOnbekend_corrigeertDeStatus() {
        assertEquals(
                new Overgang(NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR),
                beslis(
                        NotificatieStatus.BEZORGSTATUS_ONBEKEND,
                        PogingStatus.PERMANENT_MISLUKT,
                        PogingStatus.VERZONDEN));
    }

    @ParameterizedTest
    @EnumSource(
            value = PogingStatus.class,
            names = {"TIJDELIJK_MISLUKT", "TECHNISCH_MISLUKT"})
    void beslis_herverzendbareFoutOpVerzonden_plantEenHerverzending(PogingStatus uitkomst) {
        feiten.herverzendbaar = true;

        assertEquals(new Herverzending(), beslis(NotificatieStatus.VERZONDEN, uitkomst, PogingStatus.VERZONDEN));
        assertEquals(List.of("laatste", "herverzendbaar", "verlopen"), feiten.gevraagd);
    }

    // Een faalreceipt binnen de vaststellingstermijn haalt een bezorgde notificatie terug en plant opnieuw.
    @Test
    void beslis_herverzendbareFoutOpBezorgdBinnenDeTermijn_plantEenHerverzending() {
        feiten.herverzendbaar = true;

        assertEquals(
                new Herverzending(),
                beslis(NotificatieStatus.BEZORGD, PogingStatus.TIJDELIJK_MISLUKT, PogingStatus.BEZORGD));
    }

    @ParameterizedTest
    @EnumSource(
            value = PogingStatus.class,
            names = {"TIJDELIJK_MISLUKT", "TECHNISCH_MISLUKT"})
    void beslis_herverzendbareFoutNaGeldigTot_geeftVerlopen(PogingStatus uitkomst) {
        feiten.herverzendbaar = true;
        feiten.verlopen = true;

        assertEquals(
                new Overgang(NotificatieStatus.VERLOPEN, Reden.VERLOPEN),
                beslis(NotificatieStatus.VERZONDEN, uitkomst, PogingStatus.VERZONDEN));
    }

    // Verlopen gaat voor: ook als een eerdere faalreceipt de herverzending al plande, volgt de eindstatus.
    @Test
    void beslis_herverzendbareFoutNaGeldigTotNaEenEerdereFaalreceipt_geeftVerlopen() {
        feiten.herverzendbaar = true;
        feiten.verlopen = true;

        assertEquals(
                new Overgang(NotificatieStatus.VERLOPEN, Reden.VERLOPEN),
                beslis(NotificatieStatus.VERZONDEN, PogingStatus.TECHNISCH_MISLUKT, PogingStatus.TIJDELIJK_MISLUKT));
    }

    @ParameterizedTest
    @EnumSource(
            value = PogingStatus.class,
            names = {"TIJDELIJK_MISLUKT", "TECHNISCH_MISLUKT"})
    void beslis_herverzendbareFoutNaEenEerdereFaalreceiptOpDezelfdePoging_isAlGepland(PogingStatus vorige) {
        feiten.herverzendbaar = true;

        assertEquals(
                new HerverzendingAlGepland(),
                beslis(NotificatieStatus.VERZONDEN, PogingStatus.TIJDELIJK_MISLUKT, vorige));
    }

    @ParameterizedTest
    @EnumSource(
            value = NotificatieStatus.class,
            names = {"IN_VERZENDING", "VERLOPEN", "TECHNISCH_MISLUKT"})
    void beslis_herverzendbareFoutBuitenVerzondenOfBezorgd_alleenVastleggen(NotificatieStatus status) {
        feiten.herverzendbaar = true;

        assertEquals(
                new AlleenVastleggen(Waarom.GEEN_HERVERZENDING),
                beslis(status, PogingStatus.TIJDELIJK_MISLUKT, PogingStatus.VERZONDEN));
    }

    @Test
    void beslis_tijdelijkeFoutZonderHerverzending_geeftNietBezorgbaar() {
        assertEquals(
                new Overgang(NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR),
                beslis(NotificatieStatus.VERZONDEN, PogingStatus.TIJDELIJK_MISLUKT, PogingStatus.VERZONDEN));
    }

    @Test
    void beslis_technischeFoutZonderHerverzending_geeftTechnischMislukt() {
        assertEquals(
                new Overgang(NotificatieStatus.TECHNISCH_MISLUKT, Reden.TECHNISCH),
                beslis(NotificatieStatus.VERZONDEN, PogingStatus.TECHNISCH_MISLUKT, PogingStatus.VERZONDEN));
    }

    // Een permanente fout plant nooit een herverzending, ook niet als het beleid er nog een toestaat.
    @Test
    void beslis_permanenteFoutDieHerverzendbaarZouZijn_geeftNietBezorgbaar() {
        feiten.herverzendbaar = true;

        assertEquals(
                new Overgang(NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR),
                beslis(NotificatieStatus.VERZONDEN, PogingStatus.PERMANENT_MISLUKT, PogingStatus.VERZONDEN));
    }

    @ParameterizedTest
    @EnumSource(
            value = PogingStatus.class,
            names = {"GEPLAND", "VERZONDEN", "ONBEKEND"})
    void beslis_geenReceiptuitkomst_gooitEenException(PogingStatus uitkomst) {
        assertThrows(
                IllegalArgumentException.class,
                () -> beslis(NotificatieStatus.VERZONDEN, uitkomst, PogingStatus.VERZONDEN));
    }

    private ReceiptBeslissing.Beslissing beslis(NotificatieStatus status, PogingStatus uitkomst, PogingStatus vorige) {
        return ReceiptBeslissing.beslis(status, uitkomst, vorige, feiten);
    }

    /** Vaste antwoorden, met de volgorde waarin de beslissing ze vroeg. */
    private static final class VasteFeiten implements ReceiptBeslissing.Feiten {

        private final List<String> gevraagd = new ArrayList<>();
        private boolean binnen = true;
        private boolean andereBezorgd;
        private boolean laatste = true;
        private boolean herverzendbaar;
        private boolean verlopen;

        @Override
        public boolean binnenVaststellingstermijn() {
            gevraagd.add("binnen");

            return binnen;
        }

        @Override
        public boolean heeftAndereBezorgdePoging() {
            gevraagd.add("andereBezorgd");

            return andereBezorgd;
        }

        @Override
        public boolean isLaatstePoging() {
            gevraagd.add("laatste");

            return laatste;
        }

        @Override
        public boolean herverzendbaar() {
            gevraagd.add("herverzendbaar");

            return herverzendbaar;
        }

        @Override
        public boolean verlopen() {
            gevraagd.add("verlopen");

            return verlopen;
        }
    }
}
