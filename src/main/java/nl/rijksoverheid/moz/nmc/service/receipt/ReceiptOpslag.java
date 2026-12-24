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
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOntbreektException;
import nl.rijksoverheid.moz.nmc.service.sleutel.OntsleutelenMisluktException;
import nl.rijksoverheid.moz.nmc.service.sleutel.SleutelGewistException;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;

/**
 * Slaat een binnengekomen delivery receipt op als receipttaak, zodat de callback pas 2xx antwoordt als
 * de receipt duurzaam vastligt en een fout in de verwerking geen receipt kost. Het e-mailadres uit de
 * receipt wordt niet opgeslagen. De aanroeper krijgt op verzoek de ontsleutelde ontvanger van de notificatie
 * terug, als betrokkene voor het logboek. Een ontvanger die niet te ontsleutelen is, kost de receipt niet: de
 * taak ligt dan al vast en het resultaat meldt of het aan een ontbrekende KEK ligt.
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
     * @param uitkomst     wat er met de receipt is gebeurd
     * @param ontvanger    de ontvanger van de notificatie; null als de receipt bij geen poging hoort, de
     *                     ontvanger niet te ontsleutelen is of er niet om gevraagd is
     * @param kekOntbreekt of de ontvanger ontbreekt doordat deze pod de KEK-versie van de notificatie niet
     *                     kent; een herhaling kan dan wel slagen
     */
    public record Resultaat(Uitkomst uitkomst, Ontvanger ontvanger, boolean kekOntbreekt) {

        private static Resultaat geenPoging() {
            return new Resultaat(Uitkomst.GEEN_POGING, null, false);
        }
    }

    /**
     * @param notifyId  het id dat NotifyNL aan de verzending gaf
     * @param reference de eigen referentie uit de receipt: het poging-id; mag null zijn
     * @param status    de afleverstatus volgens NotifyNL
     * @param tijdstip  het tijdstip van de status volgens NotifyNL; mag null zijn
     * @param metOntvanger of de ontvanger ontsleuteld moet worden; alleen nodig voor een logregel
     */
    @Transactional
    public Resultaat slaOp(
            UUID notifyId, String reference, String status, OffsetDateTime tijdstip, boolean metOntvanger) {
        Optional<Poging> poging = pogingRepository.zoekVoorReceipt(notifyId, reference);

        if (poging.isEmpty()) {
            afgewezen.increment();

            return Resultaat.geenPoging();
        }

        Notificatie notificatie = notificatieRepository.findById(poging.get().getNotificatieId());

        if (notificatie == null) {
            afgewezen.increment();

            return Resultaat.geenPoging();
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

        Uitkomst uitkomst = nieuw ? Uitkomst.OPGESLAGEN : Uitkomst.HERHALING;

        if (!metOntvanger) {
            return new Resultaat(uitkomst, null, false);
        }

        return ontsleuteld(uitkomst, notificatie);
    }

    private Resultaat ontsleuteld(Uitkomst uitkomst, Notificatie notificatie) {
        try {
            return new Resultaat(
                    uitkomst,
                    sleutelbeheer.ontsleutelOntvanger(notificatie.getId(), notificatie.getVersleuteldeGegevens()),
                    false);
        } catch (KekOntbreektException e) {
            // Tijdens een uitrol kent een oude pod de nieuwe KEK-versie nog niet.
            Log.errorf(
                    "%s; ontvanger van notificatie %s is nu niet te ontsleutelen", e.getMessage(), notificatie.getId());

            return new Resultaat(uitkomst, null, true);
        } catch (SleutelGewistException e) {
            Log.debugf("Sleutel van notificatie %s is gewist; receipt zonder ontvanger", notificatie.getId());

            return new Resultaat(uitkomst, null, false);
        } catch (OntsleutelenMisluktException e) {
            // Een defect van deze rij: herhalen helpt niet.
            Log.errorf("%s; ontvanger van notificatie %s is niet te ontsleutelen", e.getMessage(), notificatie.getId());

            return new Resultaat(uitkomst, null, false);
        }
    }
}
