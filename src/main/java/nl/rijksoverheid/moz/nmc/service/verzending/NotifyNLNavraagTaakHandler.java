package nl.rijksoverheid.moz.nmc.service.verzending;

import io.quarkus.logging.Log;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLAfleverstatus;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLConfiguratieException;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendAdapter;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendException;
import nl.rijksoverheid.moz.nmc.config.TaakConfig;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptVerwerker;
import nl.rijksoverheid.moz.nmc.service.taak.TaakClaimer;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;
import nl.rijksoverheid.moz.nmc.service.taak.TaakUitkomst;
import nl.rijksoverheid.moz.nmc.service.taak.Verzendpauze;

/**
 * De afleverstatus-navraag: vraagt bij NotifyNL de status op van een poging waarvoor de receipt
 * uitblijft. Een uitkomst gaat door {@link ReceiptVerwerker}, zoals een receipt. Zonder uitkomst volgt
 * de volgende navraag volgens {@link NotifyNLNavraagmomenten}; een 404 van NotifyNL zelf of het einde van zijn
 * bewaartermijn brengt de poging naar {@code onbekend} en de notificatie naar {@code bezorgstatus-onbekend}.
 * Een systeemfout telt in de metriek van {@link Verzendpauze}, niet voor de pauze zelf; een fout kost de
 * taak nooit een poging.
 */
@ApplicationScoped
public class NotifyNLNavraagTaakHandler implements TaakHandler {

    private final PogingRepository pogingRepository;
    private final Overgangsfunctie overgangsfunctie;
    private final ReceiptVerwerker receiptVerwerker;
    private final TaakClaimer taakClaimer;
    private final NotifyNLVerzendAdapter verzendAdapter;
    private final NotifyNLNavraagmomenten notifyNLNavraagmomenten;
    private final Verzendpauze verzendpauze;
    private final Duration uitstel;
    private final Clock clock;

    public NotifyNLNavraagTaakHandler(
            PogingRepository pogingRepository,
            Overgangsfunctie overgangsfunctie,
            ReceiptVerwerker receiptVerwerker,
            TaakClaimer taakClaimer,
            NotifyNLVerzendAdapter verzendAdapter,
            NotifyNLNavraagmomenten notifyNLNavraagmomenten,
            Verzendpauze verzendpauze,
            Clock clock,
            TaakConfig config) {
        this.pogingRepository = pogingRepository;
        this.overgangsfunctie = overgangsfunctie;
        this.receiptVerwerker = receiptVerwerker;
        this.taakClaimer = taakClaimer;
        this.verzendAdapter = verzendAdapter;
        this.notifyNLNavraagmomenten = notifyNLNavraagmomenten;
        this.verzendpauze = verzendpauze;
        this.uitstel = config.uitstel();
        this.clock = clock;
    }

    @Override
    public TaakSoort taakSoort() {
        return TaakSoort.RECONCILIEREN;
    }

    @Override
    public TaakUitkomst voerUit(Taak taak, Lease lease) {
        Navraag navraag = QuarkusTransaction.requiringNew().call(() -> leesPoging(taak));

        if (navraag == null) {
            return TaakUitkomst.alAfgerond();
        }

        lease.verleng();

        Optional<NotifyNLAfleverstatus> afleverstatus;

        try {
            afleverstatus = verzendAdapter.vraagStatusOp(navraag.notifyId());
        } catch (NotifyNLConfiguratieException | NotifyNLVerzendException e) {
            if (!(e instanceof NotifyNLVerzendException v) || v.isSysteemfout()) {
                verzendpauze.registreerSysteemfout(taak);
            }

            // Ook een navraag die blijft mislukken houdt op bij het einde van de bewaartermijn van NotifyNL.
            if (notifyNLNavraagmomenten
                    .volgende(navraag.verzondenOp(), OffsetDateTime.now(clock))
                    .isEmpty()) {
                Log.warnf(
                        e,
                        "Navraag voor poging %s (NotifyNL-id %s) blijft mislukken en de bewaartermijn is "
                                + "verstreken; bezorgstatus onbekend",
                        navraag.pogingId(),
                        navraag.notifyId());

                return sluitAf(taak, navraag);
            }

            Log.warnf(e, "Navraag bij NotifyNL voor poging %s mislukt; uitgesteld", navraag.pogingId());

            return TaakUitkomst.uitgesteld(OffsetDateTime.now(clock).plus(uitstel), false);
        }

        // Een tussenstatus of een status die het NMC niet kent is geen uitkomst; de navraag loopt dan door.
        if (afleverstatus.isPresent()
                && afleverstatus.get().uitkomst(navraag.notifyId()).isPresent()) {
            // Eerst de notificatierij, dan de taakrij: dezelfde volgorde als een receipt die de navraagtaak
            // verwijdert, anders wachten beide op elkaar. Daarna afronden, want de verwerking ruimt open
            // navraagtaken op en zou deze anders ook raken.
            QuarkusTransaction.requiringNew().run(() -> {
                overgangsfunctie.vergrendel(navraag.notificatieId());
                taakClaimer.rondAf(taak);
                receiptVerwerker.verwerk(
                        navraag.notifyId(),
                        navraag.pogingId().toString(),
                        afleverstatus.get().status(),
                        afleverstatus.get().tijdstip());
            });

            return TaakUitkomst.alAfgerond();
        }

        Optional<OffsetDateTime> volgende = afleverstatus.isEmpty()
                ? Optional.empty()
                : notifyNLNavraagmomenten.volgende(navraag.verzondenOp(), OffsetDateTime.now(clock));

        if (volgende.isPresent()) {
            return TaakUitkomst.uitgesteld(volgende.get(), false);
        }

        Log.warnf(
                "Geen afleverstatus voor poging %s (NotifyNL-id %s): %s; bezorgstatus onbekend",
                navraag.pogingId(),
                navraag.notifyId(),
                afleverstatus.isEmpty() ? "NotifyNL kent de verzending niet" : "bewaartermijn verstreken");

        return sluitAf(taak, navraag);
    }

    private TaakUitkomst sluitAf(Taak taak, Navraag navraag) {
        QuarkusTransaction.requiringNew().run(() -> {
            // Eerst de notificatierij, dan de taakrij, zoals een receipt die de navraagtaak verwijdert.
            overgangsfunctie.vergrendel(navraag.notificatieId());
            taakClaimer.rondAf(taak);
            sluitAfZonderUitkomst(navraag);
        });

        return TaakUitkomst.alAfgerond();
    }

    /** @return null als er niets na te vragen valt; de taak is dan afgerond */
    private Navraag leesPoging(Taak taak) {
        String pogingId = taak.getPayload().get(PAYLOAD_POGING_ID);
        Poging poging = pogingId == null ? null : pogingRepository.findById(UUID.fromString(pogingId));

        if (poging == null || poging.getStatus() != PogingStatus.VERZONDEN) {
            Log.infof(
                    "Navraagtaak %s: poging %s bestaat niet meer of heeft een uitkomst; afgerond",
                    taak.getId(), pogingId);
            taakClaimer.rondAf(taak);

            return null;
        }

        return new Navraag(poging.getId(), poging.getNotificatieId(), poging.getNotifyId(), poging.getVerzondenOp());
    }

    // Onder de rijvergrendeling, zodat een receipt die intussen binnenkwam voorgaat.
    private void sluitAfZonderUitkomst(Navraag navraag) {
        Notificatie notificatie = overgangsfunctie.vergrendel(navraag.notificatieId());
        Poging poging = pogingRepository.findById(navraag.pogingId());
        pogingRepository.herlaad(poging);

        if (poging.getStatus() != PogingStatus.VERZONDEN) {
            // onbereikbaar: een receipt met een uitkomst verwijdert ook deze taak, en dan faalt rondAf hierboven al
            return;
        }

        poging.markeerOnbekend();

        if (notificatie.getStatus() != NotificatieStatus.VERZONDEN) {
            return;
        }

        overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.BEZORGSTATUS_ONBEKEND, null);
    }

    private record Navraag(UUID pogingId, UUID notificatieId, UUID notifyId, OffsetDateTime verzondenOp) {}
}
