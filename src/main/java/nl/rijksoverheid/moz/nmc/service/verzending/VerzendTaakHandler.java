package nl.rijksoverheid.moz.nmc.service.verzending;

import io.quarkus.logging.Log;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.config.TaakConfig;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Poging;
import nl.rijksoverheid.moz.nmc.domain.PogingStatus;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.repository.PogingRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.Verzendbeleid;
import nl.rijksoverheid.moz.nmc.service.sleutel.OntsleutelenMisluktException;
import nl.rijksoverheid.moz.nmc.service.taak.TaakClaimer;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;
import nl.rijksoverheid.moz.nmc.service.taak.TaakUitkomst;
import nl.rijksoverheid.moz.nmc.service.taak.Verzendpauze;

/**
 * Verstuurt een aangenomen notificatie. Drie stappen: in een eigen transactie de overgang naar
 * {@code in-verzending} met een geplande poging en het ontsleutelen, zodat een fout daarbij die overgang
 * terugdraait; daarbuiten bij centrale regie de Profielservice-lookup en NotifyNL met het poging-id als
 * {@code reference}; in een tweede transactie de overgang naar {@code verzonden}, het NotifyNL-id op de
 * poging, de navraagtaak en het afronden van de verzendtaak. De HTTP-aanroep naar NotifyNL valt nooit binnen een transactie.
 * <p>
 * Dezelfde taak doet de herverzending: vanuit {@code verzonden} na een tijdelijke of technische fout, zolang
 * het {@link Verzendbeleid} nog een herverzending toestaat, maakt de claim de volgende poging aan
 * ({@code verzonden} naar {@code verzonden}). Na {@code geldig_tot} wordt geen poging meer gestart en
 * eindigt de notificatie in {@code verlopen}; een poging die al bij NotifyNL ligt loopt door.
 * <p>
 * De aanroepen van de Profielservice en NotifyNL, en welke fout uitstelt, een poging kost of een eindstatus
 * geeft, liggen bij {@link Aflevering}; deze klasse voert die uitkomst uit en meldt aan {@link Verzendpauze}
 * wat ze over de aansluiting op NotifyNL zegt. Een herclaim na een verlopen lease
 * hergebruikt de poging, zodat {@link Aflevering} haar eerst op {@code reference} kan zoeken.
 */
@ApplicationScoped
public class VerzendTaakHandler implements TaakHandler {

    private final Overgangsfunctie overgangsfunctie;
    private final PogingRepository pogingRepository;
    private final TaakRepository taakRepository;
    private final TaakClaimer taakClaimer;
    private final Adresbepaling adresbepaling;
    private final Aflevering aflevering;
    private final Duration uitstel;
    private final NotifyNLNavraagmomenten notifyNLNavraagmomenten;
    private final Verzendbeleid verzendbeleid;
    private final Verzendpauze verzendpauze;
    private final Clock clock;

    public VerzendTaakHandler(
            Overgangsfunctie overgangsfunctie,
            PogingRepository pogingRepository,
            TaakRepository taakRepository,
            TaakClaimer taakClaimer,
            Adresbepaling adresbepaling,
            Aflevering aflevering,
            NotifyNLNavraagmomenten notifyNLNavraagmomenten,
            Verzendbeleid verzendbeleid,
            Clock clock,
            TaakConfig config,
            Verzendpauze verzendpauze) {
        this.overgangsfunctie = overgangsfunctie;
        this.pogingRepository = pogingRepository;
        this.taakRepository = taakRepository;
        this.taakClaimer = taakClaimer;
        this.adresbepaling = adresbepaling;
        this.aflevering = aflevering;
        this.uitstel = config.uitstel();
        this.notifyNLNavraagmomenten = notifyNLNavraagmomenten;
        this.verzendbeleid = verzendbeleid;
        this.verzendpauze = verzendpauze;
        this.clock = clock;
    }

    @Override
    public TaakSoort taakSoort() {
        return TaakSoort.VERZENDEN;
    }

    /**
     * Geeft de notificatie van een uitgeputte verzendtaak een eindstatus: {@code bezorgstatus-onbekend} met
     * een geplande poging, want de e-mail kan al bij NotifyNL liggen en een latere receipt corrigeert die
     * status nog, en anders {@code technisch-mislukt}. De taak houdt niet bij of NotifyNL bereikt is, dus dat
     * geldt ook als elke poging vóór het versturen strandde. Een notificatie die al verder is, houdt haar
     * status.
     */
    @Override
    public boolean handelUitputtingAf(Taak taak) {
        Notificatie notificatie = overgangsfunctie.vergrendel(taak.getNotificatieId());
        Optional<Poging> laatste = pogingRepository.findLaatsteVan(notificatie.getId());
        boolean inVerzendingZonderPoging =
                laatste.isEmpty() && notificatie.getStatus() == NotificatieStatus.IN_VERZENDING;

        if (laatste.filter(p -> isInVerzending(notificatie, p)).isPresent()) {
            // De poging blijft gepland, zodat een receipt haar NotifyNL-id en uitkomst nog kan vastleggen.
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.BEZORGSTATUS_ONBEKEND, null);

            return true;
        }

        // Zonder eindstatus plant de controletaak de verzending elke ronde opnieuw, ook bij een herverzending die
        // haar poging nooit kon aanmaken. Van aangenomen naar technisch-mislukt is er geen directe overgang.
        if (notificatie.getStatus() == NotificatieStatus.AANGENOMEN) {
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.IN_VERZENDING, null);
        } else if (!inVerzendingZonderPoging
                && laatste.filter(p -> isHerverzendbaar(notificatie, p)).isEmpty()) {
            Log.infof(
                    "Notificatie %s staat inmiddels op %s; uitgeputte verzendtaak afgerond zonder overgang",
                    notificatie.getId(), notificatie.getStatus());

            return true;
        }

        overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.TECHNISCH_MISLUKT, Reden.TECHNISCH);

        return true;
    }

    /**
     * Biedt de e-mail van de notificatie aan bij NotifyNL. De LDV-registratie daarvan ontbreekt nog: de
     * {@code @Logboek}-interceptor leest de headers van een REST-aanroep en werkt niet in een worker. Dat
     * vraagt een eigen registratie-API.
     */
    @Override
    public TaakUitkomst voerUit(Taak taak, Lease lease) {
        Verzending verzending;

        try {
            verzending = QuarkusTransaction.requiringNew().call(() -> bereidVoor(taak));
        } catch (OntsleutelenMisluktException e) {
            return switch (Aflevering.bijOntsleutelfout(e, taak.getNotificatieId())) {
                case Aflevering.Uitstel u -> uitgesteld(u);
                case Aflevering.NietMeerTeVerzenden() -> nietMeerTeVerzenden(taak);
            };
        }

        if (verzending == null) {
            return TaakUitkomst.alAfgerond();
        }

        lease.verleng();

        Aflevering.Uitkomst uitkomst = aflevering.lever(verzending, lease);

        switch (uitkomst.aansluiting()) {
            case WERKT -> verzendpauze.registreerVerstuurd();
            case FAALT -> verzendpauze.registreerSysteemfout(taak);
            case ONBEKEND -> {}
        }

        return switch (uitkomst) {
            case Aflevering.Aangeboden a -> {
                UUID notifyId = a.notifyId();

                QuarkusTransaction.requiringNew().run(() -> rondVerzendingAf(taak, verzending, notifyId));

                yield TaakUitkomst.alAfgerond();
            }
            case Aflevering.Eindstatus e -> rondAfAls(taak, verzending, e.naar(), e.reden());
            case Aflevering.Uitstel u -> uitgesteld(u);
        };
    }

    /**
     * Eerste transactie: {@code aangenomen} naar {@code in-verzending} met een geplande poging, bij een
     * herverzending {@code verzonden} naar {@code verzonden} met de volgende poging, of bij een herclaim de
     * bestaande geplande poging. Na {@code geldig_tot} wordt geen poging gestart en eindigt de notificatie
     * in {@code verlopen}. Is de notificatie inmiddels verder (een receipt vóór de verzend-commit, of
     * geannuleerd), dan is er niets te verzenden en wordt de taak afgerond.
     *
     * @return null als de taak is afgerond zonder verzending
     */
    private Verzending bereidVoor(Taak taak) {
        // Eerst de notificatierij, dan de taakrij: dezelfde volgorde als een receipt die de taak verwijdert.
        Notificatie notificatie = overgangsfunctie.vergrendel(taak.getNotificatieId());
        taakClaimer.eisClaim(taak);
        Optional<Poging> laatste = pogingRepository.findLaatsteVan(notificatie.getId());
        OffsetDateTime nu = OffsetDateTime.now(clock);
        Poging poging;
        boolean herclaim;

        switch (notificatie.getStatus()) {
            case AANGENOMEN -> {
                if (notificatie.isVerlopen(nu)) {
                    return verloop(taak, notificatie);
                }

                overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.IN_VERZENDING, null);
                poging = new Poging(notificatie.getId(), volgendPogingnummer(laatste));
                pogingRepository.persist(poging);
                herclaim = false;
            }
            case IN_VERZENDING -> {
                poging = laatste.orElseThrow(() -> new IllegalStateException(
                        "Notificatie " + notificatie.getId() + " staat op in-verzending zonder poging"));
                herclaim = true;
            }
            case VERZONDEN -> {
                // Een herverzending: de volgende poging, of bij een herclaim de al geplande.
                if (laatste.filter(p -> p.getStatus() == PogingStatus.GEPLAND).isPresent()) {
                    poging = laatste.get();
                    herclaim = true;
                } else if (laatste.filter(p -> isHerverzendbaar(notificatie, p)).isPresent()) {
                    if (notificatie.isVerlopen(nu)) {
                        return verloop(taak, notificatie);
                    }

                    overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.VERZONDEN, null);
                    poging = new Poging(notificatie.getId(), volgendPogingnummer(laatste));
                    pogingRepository.persist(poging);
                    herclaim = false;
                } else {
                    return rondAfZonderVerzending(taak, notificatie);
                }
            }
            default -> {
                return rondAfZonderVerzending(taak, notificatie);
            }
        }

        // Een notificatie van vóór de takentabel heeft geen verzendgegevens en is niet te verzenden.
        if (notificatie.getTemplateId() == null || notificatie.getRegie() == null) {
            Log.warnf("Notificatie %s heeft geen verzendgegevens; technisch-mislukt", notificatie.getId());
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.TECHNISCH_MISLUKT, Reden.TECHNISCH);
            taakClaimer.rondAf(taak);

            return null;
        }

        Adresbepaling.Gegevens gegevens = adresbepaling.ontsleutel(notificatie);

        return new Verzending(
                notificatie.getId(),
                notificatie.getDvId(),
                poging.getId(),
                herclaim,
                herclaim && notificatie.isVerlopen(nu),
                gegevens.ontvanger(),
                Regie.valueOf(notificatie.getRegie()),
                notificatie.getDienstverlenerNaam(),
                notificatie.getDienst(),
                notificatie.getTemplateId(),
                gegevens.personalisation(),
                taak.getTraceId());
    }

    private Verzending verloop(Taak taak, Notificatie notificatie) {
        Log.infof(
                "Notificatie %s is verlopen (geldig tot %s); geen verzending gestart",
                notificatie.getId(), notificatie.getGeldigTot());
        overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.VERLOPEN, Reden.VERLOPEN);
        taakClaimer.rondAf(taak);

        return null;
    }

    private Verzending rondAfZonderVerzending(Taak taak, Notificatie notificatie) {
        Log.infof(
                "Notificatie %s staat op %s; verzendtaak %s afgerond zonder verzending",
                notificatie.getId(), notificatie.getStatus(), taak.getId());
        taakClaimer.rondAf(taak);

        return null;
    }

    private static int volgendPogingnummer(Optional<Poging> laatste) {
        return laatste.map(p -> p.getNummer() + 1).orElse(1);
    }

    /**
     * Tweede transactie, onder de rijvergrendeling. Kwam een receipt eerder binnen dan deze commit, dan
     * draagt de poging het id al en is de status al verder; dan wordt hier alleen een afwijkend id als
     * duplicaat vastgelegd.
     */
    private void rondVerzendingAf(Taak taak, Verzending verzending, UUID notifyId) {
        Notificatie notificatie = overgangsfunctie.vergrendel(verzending.notificatieId());
        Poging poging = pogingRepository.findById(verzending.pogingId());
        pogingRepository.herlaad(poging);
        OffsetDateTime nu = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);

        if (poging.getNotifyId() == null) {
            poging.markeerVerzonden(notifyId, nu);
        } else if (!poging.hoortBij(notifyId)) {
            poging.registreerDuplicaat(notifyId);
        }

        if (notificatie.getStatus() == NotificatieStatus.IN_VERZENDING) {
            overgangsfunctie.voerUit(notificatie.getId(), NotificatieStatus.VERZONDEN, null);
        }

        // De navraag bewaakt de eindstatus als de receipt uitblijft; is die er al, dan is hij overbodig.
        if (notificatie.getStatus() == NotificatieStatus.VERZONDEN) {
            taakRepository.persist(new Taak(
                    TaakSoort.RECONCILIEREN,
                    verzending.dvId(),
                    notificatie.getId(),
                    notifyNLNavraagmomenten.eerste(poging.getVerzondenOp()),
                    verzending.traceId(),
                    Map.of(PAYLOAD_POGING_ID, poging.getId().toString())));
        }

        taakClaimer.rondAf(taak);
    }

    private TaakUitkomst rondAfAls(Taak taak, Verzending verzending, NotificatieStatus naar, Reden reden) {
        QuarkusTransaction.requiringNew().run(() -> {
            Notificatie notificatie = overgangsfunctie.vergrendel(verzending.notificatieId());
            Poging poging = pogingRepository.findById(verzending.pogingId());
            pogingRepository.herlaad(poging);

            // Kwam er tussen de twee transacties een receipt binnen, voor deze poging of bij een
            // herverzending een bezorging van de eerste, dan gaat die uitkomst voor.
            if (isInVerzending(notificatie, poging)) {
                overgangsfunctie.voerUit(notificatie.getId(), naar, reden);
            } else {
                Log.infof(
                        "Notificatie %s staat inmiddels op %s; uitkomst %s van de verzendtaak niet toegepast",
                        notificatie.getId(), notificatie.getStatus(), naar);
            }

            taakClaimer.rondAf(taak);
        });

        return TaakUitkomst.alAfgerond();
    }

    private boolean isHerverzendbaar(Notificatie notificatie, Poging poging) {
        return notificatie.getStatus() == NotificatieStatus.VERZONDEN
                && verzendbeleid.magHerverzenden(poging, notificatie.getBerichtType());
    }

    private static boolean isInVerzending(Notificatie notificatie, Poging poging) {
        return poging.getStatus() == PogingStatus.GEPLAND
                && (notificatie.getStatus() == NotificatieStatus.IN_VERZENDING
                        || notificatie.getStatus() == NotificatieStatus.VERZONDEN);
    }

    private TaakUitkomst uitgesteld(Aflevering.Uitstel u) {
        return TaakUitkomst.uitgesteld(
                OffsetDateTime.now(clock).plus(u.wachttijd().orElse(uitstel)), u.kostPoging());
    }

    /**
     * Handelt de notificatie af zoals bij een uitgeputte taak ({@link #handelUitputtingAf}) en rondt de taak af, voor
     * een fout die met herhalen niet verdwijnt.
     */
    private TaakUitkomst nietMeerTeVerzenden(Taak taak) {
        QuarkusTransaction.requiringNew().run(() -> {
            handelUitputtingAf(taak);
            taakClaimer.rondAf(taak);
        });

        return TaakUitkomst.alAfgerond();
    }
}
