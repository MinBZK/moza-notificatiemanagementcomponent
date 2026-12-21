package nl.rijksoverheid.moz.nmc.service.receipt;

import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Reden;

/**
 * De beslissing wat een receipt met de notificatie doet, nadat {@link ReceiptVerwerker} de uitkomst op de
 * poging heeft vastgelegd. De beslissing verandert zelf niets; de verwerker voert haar uit.
 * <p>
 * De controles, in deze volgorde:
 * <ol>
 *   <li>Op een bezorgde notificatie geeft alleen een tijdelijke of permanente fout een overgang, en alleen
 *       als hij gaat over de poging waarop bezorgd rust en binnen de vaststellingstermijn valt. Een technische
 *       fout of een faalreceipt na de termijn wordt alleen vastgelegd.</li>
 *   <li>Bezorgd blijft staan zolang een andere poging bezorgd is: na een herverzending kunnen beide pogingen
 *       zijn aangekomen, en een fout op de ene maakt de andere niet ongedaan.</li>
 *   <li>Een faalreceipt voor een poging die niet meer de laatste is, wordt alleen vastgelegd.</li>
 *   <li>Op {@code bezorgstatus-onbekend} mag alleen een bezorging of een permanente fout de status nog
 *       corrigeren; een tijdelijke of technische fout wordt alleen vastgelegd.</li>
 *   <li>Een tijdelijke of technische fout plant een herverzending zolang het beleid er nog een toestaat, of
 *       geeft {@code verlopen} na {@code geldig_tot}. Is de sleutel van de notificatie gewist, of is dit de
 *       laatste toegestane poging, dan geeft elke fout een eindstatus. Een eerdere faalreceipt op dezelfde
 *       poging heeft de herverzending al gepland; staat de notificatie niet op {@code verzonden} of
 *       {@code bezorgd}, dan komt er geen herverzending en wordt de receipt alleen vastgelegd.</li>
 *   <li>Anders volgt de overgang die bij de uitkomst hoort.</li>
 * </ol>
 * Wat de database moet beantwoorden, vraagt de beslissing via {@link Feiten} en pas als een controle het
 * nodig heeft, zodat de verwerker niet meer opzoekt dan voorheen.
 */
final class ReceiptBeslissing {

    private ReceiptBeslissing() {}

    /**
     * Wat alleen de verwerker kan nagaan; elke methode wordt hooguit één keer aangeroepen. De eerste drie
     * alleen als een controle ze nodig heeft, {@link #herverzendbaar()} en {@link #verlopen()} altijd na de
     * controles: die kosten geen query.
     */
    interface Feiten {

        /** Of de bezorging van de poging bekend is en het tijdstip van de receipt binnen de vaststellingstermijn valt. */
        boolean binnenVaststellingstermijn();

        /** Of een andere poging van de notificatie bezorgd is. */
        boolean heeftAndereBezorgdePoging();

        /** Of de poging van de receipt de laatste poging van de notificatie is. */
        boolean isLaatstePoging();

        /** Of het beleid na deze poging nog een herverzending toestaat en de sleutel er nog is. */
        boolean herverzendbaar();

        /** Of {@code geldig_tot} voorbij is. */
        boolean verlopen();
    }

    sealed interface Beslissing {}

    /** Alleen op de poging vastgelegd, zonder overgang. */
    record AlleenVastleggen(Waarom waarom) implements Beslissing {}

    /** Een eerdere faalreceipt op deze poging heeft de herverzending al gepland: niets te doen. */
    record HerverzendingAlGepland() implements Beslissing {}

    /** Een herverzending plannen; de notificatie staat op {@code verzonden} of {@code bezorgd}. */
    record Herverzending() implements Beslissing {}

    /** De overgang van de notificatie die bij de uitkomst hoort. */
    record Overgang(NotificatieStatus naar, Reden reden) implements Beslissing {}

    /** Waarom een receipt alleen op de poging wordt vastgelegd. */
    enum Waarom {
        BEZORGD_ZONDER_OVERGANG,
        ANDERE_POGING_BEZORGD,
        NIET_LAATSTE_POGING,
        BEZORGSTATUS_ONBEKEND,
        GEEN_HERVERZENDING
    }

    /**
     * Beslist wat de receipt met de notificatie doet, met de controles in de volgorde hierboven.
     *
     * @param status  de status van de notificatie, onder de rijvergrendeling gelezen
     * @param uitkomst de uitkomst van de receipt, al op de poging vastgelegd
     * @param vorige  de status van de poging vóór deze receipt
     * @param feiten  wat de verwerker uit de database of het beleid haalt
     */
    static Beslissing beslis(NotificatieStatus status, PogingStatus uitkomst, PogingStatus vorige, Feiten feiten) {
        boolean bezorgdMetFout = status == NotificatieStatus.BEZORGD && uitkomst != PogingStatus.BEZORGD;

        if (bezorgdMetFout && (uitkomst == PogingStatus.TECHNISCH_MISLUKT || !feiten.binnenVaststellingstermijn())) {
            return new AlleenVastleggen(Waarom.BEZORGD_ZONDER_OVERGANG);
        }

        if (bezorgdMetFout && feiten.heeftAndereBezorgdePoging()) {
            return new AlleenVastleggen(Waarom.ANDERE_POGING_BEZORGD);
        }

        if (uitkomst != PogingStatus.BEZORGD && !feiten.isLaatstePoging()) {
            return new AlleenVastleggen(Waarom.NIET_LAATSTE_POGING);
        }

        if (status == NotificatieStatus.BEZORGSTATUS_ONBEKEND
                && (uitkomst == PogingStatus.TIJDELIJK_MISLUKT || uitkomst == PogingStatus.TECHNISCH_MISLUKT)) {
            return new AlleenVastleggen(Waarom.BEZORGSTATUS_ONBEKEND);
        }

        boolean herverzendbaar = feiten.herverzendbaar();
        boolean verlopen = feiten.verlopen();

        return switch (uitkomst) {
            case BEZORGD -> new Overgang(NotificatieStatus.BEZORGD, null);
            case PERMANENT_MISLUKT -> new Overgang(NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR);
            case TIJDELIJK_MISLUKT ->
                herverzendbaar
                        ? herverzendingOfVerlopen(status, vorige, verlopen)
                        : new Overgang(NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR);
            case TECHNISCH_MISLUKT ->
                herverzendbaar
                        ? herverzendingOfVerlopen(status, vorige, verlopen)
                        : new Overgang(NotificatieStatus.TECHNISCH_MISLUKT, Reden.TECHNISCH);
            case GEPLAND, VERZONDEN, ONBEKEND ->
                // NotifyNLAfleverstatus.naarUitkomst levert alleen de vier uitkomsten hierboven
                throw new IllegalArgumentException("Geen receiptuitkomst: " + uitkomst);
        };
    }

    private static Beslissing herverzendingOfVerlopen(NotificatieStatus status, PogingStatus vorige, boolean verlopen) {
        if (verlopen) {
            return new Overgang(NotificatieStatus.VERLOPEN, Reden.VERLOPEN);
        }

        if (vorige == PogingStatus.TIJDELIJK_MISLUKT || vorige == PogingStatus.TECHNISCH_MISLUKT) {
            return new HerverzendingAlGepland();
        }

        if (status != NotificatieStatus.VERZONDEN && status != NotificatieStatus.BEZORGD) {
            return new AlleenVastleggen(Waarom.GEEN_HERVERZENDING);
        }

        return new Herverzending();
    }
}
