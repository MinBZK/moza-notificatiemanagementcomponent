package nl.rijksoverheid.moz.nmc.service.receipt;

import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLAfleverstatus;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.OvergangUitkomst;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.NotificatieNietGevondenException;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.service.Verzendbeleid;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Verwerkt een delivery receipt van NotifyNL: legt de uitkomst op de poging vast en voert de
 * bijbehorende overgang van de notificatie uit. Receipts komen at-least-once en ongeordend binnen;
 * een herhaalde of oudere receipt verandert niets. De volgorde komt uit het tijdstip van NotifyNL;
 * een tijdstip dat meer dan {@code nmc.receipt.klokmarge} na de eigen klok of meer dan die marge vóór
 * het verzenden van de poging ligt, wordt het moment van verwerken. Heeft de poging nog geen
 * verzendtijdstip, dan geldt alleen de grens na de eigen klok. Dat tijdstip is het afleverbewijs: ver in de
 * toekomst zou het elke latere receipt op de poging blokkeren, en vóór het verzenden zou het de
 * vaststellingstermijn laten verstrijken voordat hij begon.
 * <p>
 * De poging wordt gezocht op de {@code reference} (het poging-id) en anders op het NotifyNL-id. Heeft
 * de poging nog geen NotifyNL-id, dan is de receipt er eerder dan de verzend-commit: de poging neemt het
 * id over en de verwerker doet de overgang naar {@code verzonden} namens de worker, ook bij een
 * tussenstatus. Een ander NotifyNL-id dan dat op de poging komt van een tweede verzending na een
 * herclaim en wordt als duplicaat op dezelfde poging vastgelegd. De poging wordt pas na het vergrendelen
 * van de notificatie opnieuw gelezen, zodat een receipt die op de vergrendeling wachtte de uitkomst van
 * de eerste ziet.
 * <p>
 * Een tussenstatus verandert niets; een onbekende status komt op de poging en wordt als ERROR gelogd. Een
 * herhaalde of oudere uitkomst wordt genegeerd. Met een uitkomst voor de lopende poging is de navraag
 * klaar. Wat de receipt daarna met de notificatie doet (alleen vastleggen, een overgang of een
 * herverzending), beslist {@link ReceiptBeslissing}; deze klasse voert dat uit.
 */
@ApplicationScoped
public class ReceiptVerwerker {

    private final PogingRepository pogingRepository;
    private final Overgangsfunctie overgangsfunctie;
    private final TaakRepository taakRepository;
    private final Vaststellingstermijn vaststellingstermijn;
    private final Verzendbeleid verzendbeleid;
    private final Duration klokmarge;
    private final Clock clock;

    public ReceiptVerwerker(
            PogingRepository pogingRepository,
            Overgangsfunctie overgangsfunctie,
            TaakRepository taakRepository,
            Vaststellingstermijn vaststellingstermijn,
            Verzendbeleid verzendbeleid,
            Clock clock,
            @ConfigProperty(name = "nmc.receipt.klokmarge") Duration klokmarge) {
        if (klokmarge.isNegative()) {
            throw new IllegalStateException("nmc.receipt.klokmarge mag niet negatief zijn, is " + klokmarge);
        }

        this.pogingRepository = pogingRepository;
        this.overgangsfunctie = overgangsfunctie;
        this.taakRepository = taakRepository;
        this.vaststellingstermijn = vaststellingstermijn;
        this.verzendbeleid = verzendbeleid;
        this.klokmarge = klokmarge;
        this.clock = clock;
    }

    /**
     * @param notifyId   het id dat NotifyNL aan de verzending gaf
     * @param reference  de eigen referentie uit de receipt: het poging-id dat bij het versturen is
     *                   meegegeven; null of onbruikbaar voor verzendingen van vóór die afspraak, dan
     *                   geldt het NotifyNL-id
     * @param status     de afleverstatus volgens NotifyNL
     * @param opgetreden het tijdstip van de status volgens NotifyNL, dat de volgorde van de receipts
     *                   bepaalt, begrensd tussen het verzenden van de poging en de eigen klok, elk met de
     *                   klokmarge; null als de receipt er
     *                   geen heeft, dan geldt het moment van verwerken en gaat de receipt nooit vóór een
     *                   al vastgelegde uitkomst
     * @throws NotificatieNietGevondenException als geen poging bij deze receipt hoort
     */
    @Transactional
    public void verwerk(UUID notifyId, String reference, String status, OffsetDateTime opgetreden) {
        Poging poging = zoekPoging(notifyId, reference);
        Optional<PogingStatus> uitkomst = NotifyNLAfleverstatus.naarUitkomst(status, notifyId);

        // Een tussenstatus voor een poging die haar id al heeft, verandert niets. Een onbekende status
        // komt wel op de poging, zodat te zien blijft wat NotifyNL meldde.
        if (uitkomst.isEmpty() && poging.getNotifyId() != null && NotifyNLAfleverstatus.isTussenstatus(status)) {
            return;
        }

        // Pogingen worden pas na de rijvergrendeling gelezen, zodat twee gelijktijdige receipts
        // elkaars uitkomst zien.
        Notificatie notificatie = overgangsfunctie.vergrendel(poging.getNotificatieId());
        pogingRepository.herlaad(poging);
        poging.registreerNotifyStatus(status);
        OffsetDateTime ontvangen = normaliseer(OffsetDateTime.now(clock));
        OffsetDateTime tijdstip = opgetreden == null
                ? ontvangen
                : begrens(normaliseer(opgetreden), ontvangen, poging.getVerzondenOp(), status, notifyId);

        if (poging.getNotifyId() == null) {
            // De receipt is er eerder dan de verzend-commit van de worker: de poging neemt het id over
            // en de overgang naar verzonden gebeurt hier, namens de worker.
            poging.markeerVerzonden(notifyId, tijdstip);

            if (notificatie.getStatus() == NotificatieStatus.IN_VERZENDING) {
                overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.VERZONDEN, null);
            }
        } else if (!poging.hoortBij(notifyId)) {
            // Een tweede verzending na een herclaim: zelfde ontvanger en inhoud, dus dezelfde poging.
            poging.registreerDuplicaat(notifyId);
        }

        if (uitkomst.isEmpty()) {
            return;
        }

        PogingStatus vorige = poging.getStatus();
        boolean verwerkt = opgetreden == null
                ? poging.verwerkReceiptZonderTijdstip(uitkomst.get(), tijdstip)
                : poging.verwerkReceipt(uitkomst.get(), tijdstip);

        if (!verwerkt) {
            // Een genegeerde receipt met een andere uitkomst is het enige spoor van een scheef tijdstip.
            if (uitkomst.get() == poging.getStatus()) {
                Log.debugf(
                        "Receipt %s voor NotifyNL-referentie %s is een herhaling en wordt genegeerd", status, notifyId);
            } else {
                Log.infof(
                        "Receipt %s voor NotifyNL-referentie %s is ouder dan de vastgelegde uitkomst %s of heeft geen "
                                + "tijdstip en wordt genegeerd",
                        status, notifyId, poging.getStatus());
            }

            return;
        }

        // Met een uitkomst voor de lopende poging is de navraag klaar.
        if (vorige == PogingStatus.VERZONDEN) {
            taakRepository.verwijderOpen(TaakSoort.RECONCILIEREN, notificatie.getId());
        }

        OffsetDateTime nu = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        ReceiptBeslissing.Feiten feiten = new ReceiptBeslissing.Feiten() {
            @Override
            public boolean binnenVaststellingstermijn() {
                return poging.getBezorgdOp() != null && vaststellingstermijn.binnen(poging.getBezorgdOp(), tijdstip);
            }

            @Override
            public boolean heeftAndereBezorgdePoging() {
                return pogingRepository.heeftAndereBezorgdePoging(notificatie.getId(), poging.getId());
            }

            @Override
            public boolean isLaatstePoging() {
                return ReceiptVerwerker.this.isLaatstePoging(poging);
            }

            @Override
            public boolean herverzendbaar() {
                // Zonder sleutel is er niets meer te verzenden: de fout telt dan als die op de laatste poging.
                return verzendbeleid.magHerverzenden(poging, notificatie.getBerichtType())
                        && !notificatie.isSleutelGewist();
            }

            @Override
            public boolean verlopen() {
                return notificatie.isVerlopen(nu);
            }
        };

        switch (ReceiptBeslissing.beslis(notificatie.getStatus(), uitkomst.get(), vorige, feiten)) {
            case ReceiptBeslissing.AlleenVastleggen(ReceiptBeslissing.Waarom waarom) ->
                logAlleenVastgelegd(waarom, status, notificatie, poging);
            case ReceiptBeslissing.HerverzendingAlGepland() -> {
                // De eerdere faalreceipt op deze poging heeft de herverzending al gepland.
            }
            case ReceiptBeslissing.Herverzending() -> planHerverzending(notificatie, nu);
            case ReceiptBeslissing.Overgang(NotificatieStatus naar, Reden reden) ->
                voerOvergangUit(notificatie, poging, naar, reden, tijdstip, status, notifyId);
        }
    }

    private void voerOvergangUit(
            Notificatie notificatie,
            Poging poging,
            NotificatieStatus naar,
            Reden reden,
            OffsetDateTime tijdstip,
            String status,
            UUID notifyId) {
        OvergangUitkomst resultaat = overgangsfunctie.voerUit(notificatie.getId(), naar, reden);

        if (!resultaat.isUitgevoerd()) {
            Log.debugf(
                    "Notificatie %s blijft op %s; receipt %s (NotifyNL-referentie %s) is op de poging vastgelegd",
                    notificatie.getId(), resultaat.van(), status, notifyId);

            return;
        }

        // Een overgang weg van bezorgd rondt de open vaststeltaak af; een nieuwe bezorging plant een nieuwe.
        taakRepository.verwijderOpen(TaakSoort.BEZORGING_VASTSTELLEN, notificatie.getId());

        if (naar == NotificatieStatus.BEZORGD) {
            taakRepository.persist(new Taak(
                    TaakSoort.BEZORGING_VASTSTELLEN,
                    notificatie.getDvId(),
                    notificatie.getId(),
                    vaststellingstermijn.vaststellenOp(tijdstip),
                    null,
                    Map.of(TaakHandler.PAYLOAD_POGING_ID, poging.getId().toString())));
        }
    }

    private static void logAlleenVastgelegd(
            ReceiptBeslissing.Waarom waarom, String status, Notificatie notificatie, Poging poging) {
        switch (waarom) {
            case BEZORGD_ZONDER_OVERGANG ->
                Log.infof(
                        "Receipt %s voor bezorgde notificatie %s geeft geen overgang (technische fout, andere poging "
                                + "of na de vaststellingstermijn); alleen op de poging vastgelegd",
                        status, notificatie.getId());
            case ANDERE_POGING_BEZORGD ->
                Log.infof(
                        "Receipt %s voor poging %d van bezorgde notificatie %s, waarvan een andere poging bezorgd "
                                + "is; alleen op de poging vastgelegd",
                        status, poging.getNummer(), notificatie.getId());
            case NIET_LAATSTE_POGING ->
                Log.infof(
                        "Receipt %s voor poging %d van notificatie %s, die niet meer de laatste is; alleen op de "
                                + "poging vastgelegd",
                        status, poging.getNummer(), notificatie.getId());
            case BEZORGSTATUS_ONBEKEND ->
                Log.infof(
                        "Receipt %s voor notificatie %s op bezorgstatus-onbekend; alleen op de poging vastgelegd",
                        status, notificatie.getId());
            case GEEN_HERVERZENDING ->
                Log.infof(
                        "Notificatie %s staat op %s; geen herverzending, de receipt is op de poging vastgelegd",
                        notificatie.getId(), notificatie.getStatus());
        }
    }

    // De herverzendtaak maakt bij de claim de volgende poging aan. Vanuit bezorgd (een faalreceipt binnen de
    // vaststellingstermijn) gaat de notificatie terug naar verzonden en vervalt de vaststeltaak.
    private void planHerverzending(Notificatie notificatie, OffsetDateTime nu) {
        taakRepository.verwijderOpen(TaakSoort.BEZORGING_VASTSTELLEN, notificatie.getId());

        if (notificatie.getStatus() == NotificatieStatus.BEZORGD) {
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.VERZONDEN, null);
        }

        // Een verzendtaak die nog openstaat vervalt, of dat een eerdere herverzending is of de verzending
        // waarvan dit de uitkomst is: de wachttijd loopt vanaf de laatste fout, en per notificatie past er
        // maar één open verzendtaak.
        taakRepository.verwijderOpen(TaakSoort.VERZENDEN, notificatie.getId());
        taakRepository.persist(new Taak(
                TaakSoort.VERZENDEN,
                notificatie.getDvId(),
                notificatie.getId(),
                nu.plus(verzendbeleid.herverzendWachttijd(notificatie.getBerichtType())),
                null,
                null));
    }

    private boolean isLaatstePoging(Poging poging) {
        return pogingRepository
                .findLaatsteVan(poging.getNotificatieId())
                .map(p -> p.getId().equals(poging.getId()))
                .orElse(true);
    }

    private Poging zoekPoging(UUID notifyId, String reference) {
        return pogingRepository
                .zoekVoorReceipt(notifyId, reference)
                .orElseThrow(() -> new NotificatieNietGevondenException("Geen poging gevonden voor NotifyNL-referentie "
                        + notifyId + " (reference " + reference + ")"));
    }

    // verzondenOp is null als de receipt er eerder is dan de verzend-commit; dan is er geen ondergrens.
    private OffsetDateTime begrens(
            OffsetDateTime opgetreden,
            OffsetDateTime ontvangen,
            OffsetDateTime verzondenOp,
            String status,
            UUID notifyId) {
        if (opgetreden.isAfter(ontvangen.plus(klokmarge))) {
            Log.warnf(
                    "Receipt %s voor NotifyNL-referentie %s heeft tijdstip %s, meer dan %s na de eigen klok; het moment "
                            + "van ontvangst %s geldt",
                    status, notifyId, opgetreden, klokmarge, ontvangen);

            return ontvangen;
        }

        if (verzondenOp != null && opgetreden.isBefore(verzondenOp.minus(klokmarge))) {
            Log.warnf(
                    "Receipt %s voor NotifyNL-referentie %s heeft tijdstip %s, meer dan %s voor het verzenden op %s; "
                            + "het moment van ontvangst %s geldt",
                    status, notifyId, opgetreden, klokmarge, verzondenOp, ontvangen);

            return ontvangen;
        }

        return opgetreden;
    }

    // Zoals de database het tijdstip bewaart, zodat een herlezen waarde gelijk vergelijkt.
    private static OffsetDateTime normaliseer(OffsetDateTime tijdstip) {
        return tijdstip.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }
}
