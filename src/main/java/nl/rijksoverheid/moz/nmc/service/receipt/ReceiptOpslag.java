package nl.rijksoverheid.moz.nmc.service.receipt;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.sleutel.OntsleutelenMisluktException;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;

/**
 * Slaat een binnengekomen delivery receipt op als receipttaak, zodat de callback pas 2xx antwoordt als
 * de receipt duurzaam vastligt en een fout in de verwerking geen receipt kost. Het e-mailadres uit de
 * receipt wordt niet opgeslagen. De aanroeper krijgt de ontsleutelde ontvanger van de notificatie terug,
 * als betrokkene voor het logboek.
 */
@ApplicationScoped
public class ReceiptOpslag {

    static final String PAYLOAD_NOTIFY_ID = "notifyId";
    static final String PAYLOAD_STATUS = "status";
    static final String PAYLOAD_TIJDSTIP = "tijdstip";

    private final PogingRepository pogingRepository;
    private final NotificatieRepository notificatieRepository;
    private final TaakRepository taakRepository;
    private final Sleutelbeheer sleutelbeheer;
    private final Counter afgewezen;
    private final Clock clock;

    public ReceiptOpslag(
            PogingRepository pogingRepository,
            NotificatieRepository notificatieRepository,
            TaakRepository taakRepository,
            Sleutelbeheer sleutelbeheer,
            MeterRegistry meterRegistry,
            Clock clock) {
        this.pogingRepository = pogingRepository;
        this.notificatieRepository = notificatieRepository;
        this.taakRepository = taakRepository;
        this.sleutelbeheer = sleutelbeheer;
        this.afgewezen = Counter.builder("nmc.receipts.afgewezen")
                .description("Receipts die bij geen poging horen en niet zijn opgeslagen")
                .register(meterRegistry);
        this.clock = clock;
    }

    /** Wat er met een receipt is gebeurd. */
    public enum Uitkomst {
        OPGESLAGEN,
        HERHALING,
        GEEN_POGING
    }

    /**
     * @param uitkomst  wat er met de receipt is gebeurd
     * @param ontvanger de ontvanger van de notificatie; null als de receipt bij geen poging hoort of de
     *                  ontvanger niet te ontsleutelen is
     */
    public record Resultaat(Uitkomst uitkomst, Ontvanger ontvanger) {}

    /**
     * @param notifyId  het id dat NotifyNL aan de verzending gaf
     * @param reference de eigen referentie uit de receipt: het poging-id; mag null zijn
     * @param status    de afleverstatus volgens NotifyNL
     * @param tijdstip  het tijdstip van de status volgens NotifyNL; mag null zijn
     */
    @Transactional
    public Resultaat slaOp(UUID notifyId, String reference, String status, OffsetDateTime tijdstip) {
        Optional<Poging> poging = pogingRepository.zoekVoorReceipt(notifyId, reference);

        if (poging.isEmpty()) {
            afgewezen.increment();

            return new Resultaat(Uitkomst.GEEN_POGING, null);
        }

        Notificatie notificatie = notificatieRepository.findById(poging.get().getNotificatieId());

        if (notificatie == null) {
            afgewezen.increment();

            return new Resultaat(Uitkomst.GEEN_POGING, null);
        }

        Map<String, String> payload = new LinkedHashMap<>();
        payload.put(TaakHandler.PAYLOAD_POGING_ID, poging.get().getId().toString());
        payload.put(PAYLOAD_NOTIFY_ID, notifyId.toString());
        payload.put(PAYLOAD_STATUS, status);
        // Leeg in plaats van null: de unieke index behandelt elke NULL als verschillend, waardoor een
        // herhaalde receipt zonder tijdstip anders een tweede taak oplevert.
        payload.put(
                PAYLOAD_TIJDSTIP,
                tijdstip == null
                        ? ""
                        : tijdstip.withOffsetSameInstant(ZoneOffset.UTC).toString());

        boolean nieuw = taakRepository.planReceipt(
                notificatie.getDvId(), notificatie.getId(), payload, OffsetDateTime.now(clock));

        if (!nieuw) {
            Log.debugf(
                    "Receipt %s voor poging %s staat al klaar; herhaling genegeerd",
                    status, poging.get().getId());
        }

        return new Resultaat(nieuw ? Uitkomst.OPGESLAGEN : Uitkomst.HERHALING, ontvangerOfNull(notificatie));
    }

    // Een ontvanger die niet te ontsleutelen is, kost de receipt niet: de sleutel kan al gewist zijn.
    private Ontvanger ontvangerOfNull(Notificatie notificatie) {
        try {
            return sleutelbeheer.ontsleutelOntvanger(notificatie.getId(), notificatie.getVersleuteldeGegevens());
        } catch (OntsleutelenMisluktException e) {
            Log.debugf(
                    "Ontvanger van notificatie %s is niet te ontsleutelen (%s)",
                    notificatie.getId(), e.getClass().getSimpleName());

            return null;
        }
    }
}
