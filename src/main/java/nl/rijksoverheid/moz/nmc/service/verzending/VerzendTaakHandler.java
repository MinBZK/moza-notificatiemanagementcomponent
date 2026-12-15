package nl.rijksoverheid.moz.nmc.service.verzending;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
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
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLConfiguratieException;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendAdapter;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendException;
import nl.rijksoverheid.moz.nmc.client.profielservice.GeenEmailadresGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijIdentificatie;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceAdapter;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceException;
import nl.rijksoverheid.moz.nmc.config.NotifyConfig;
import nl.rijksoverheid.moz.nmc.config.TaakConfig;
import nl.rijksoverheid.moz.nmc.controller.IdentificatieType;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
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
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOntbreektException;
import nl.rijksoverheid.moz.nmc.service.sleutel.OntsleutelenMisluktException;
import nl.rijksoverheid.moz.nmc.service.sleutel.SleutelGewistException;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import nl.rijksoverheid.moz.nmc.service.taak.TaakClaimer;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;
import nl.rijksoverheid.moz.nmc.service.taak.TaakUitkomst;
import nl.rijksoverheid.moz.nmc.service.taak.Verzendpauze;

/**
 * Verstuurt een aangenomen notificatie. Drie stappen: in een eigen transactie de overgang naar
 * {@code in-verzending} met een geplande poging; daarbuiten ontsleutelen, bij centrale regie de
 * Profielservice-lookup, en NotifyNL met het poging-id als {@code reference}; in een tweede
 * transactie de overgang naar {@code verzonden}, het NotifyNL-id op de poging, de navraagtaak en het
 * afronden van de verzendtaak. De HTTP-aanroep naar NotifyNL valt nooit binnen een transactie.
 * <p>
 * Dezelfde taak doet de herverzending: vanuit {@code verzonden} na een tijdelijke of technische fout, zolang
 * het {@link Verzendbeleid} nog een herverzending toestaat, maakt de claim de volgende poging aan
 * ({@code verzonden} naar {@code verzonden}). Na {@code geldig_tot} wordt geen poging meer gestart en
 * eindigt de notificatie in {@code verlopen}; een poging die al bij NotifyNL ligt loopt door.
 * <p>
 * Een fout over het adres of de partij leidt tot {@code niet-bezorgbaar}: een partij die de Profielservice
 * niet kent (404 of 422) of die geen e-mailadres heeft, of een {@code ValidationError} van NotifyNL op
 * {@code email_address}. Een 400 die zeker over de gegevens van de notificatie gaat, zoals een ontbrekende
 * personalisation, geeft bij herhaling dezelfde fout en eindigt direct in {@code technisch-mislukt}.
 * <p>
 * Elke andere 4xx van NotifyNL op het versturen kan aan de configuratie van het NMC liggen (de API-key, de
 * service of het template). Die stelt uit met {@code nmc.notify.afwijzing-uitstel} zonder poging, zodat de
 * notificatie na het herstel alsnog gaat. Hij telt in de metriek {@code nmc.notify.uitgestelde-afwijzingen}
 * en niet voor de pauze, want hij kan ook maar één berichttype raken.
 * <p>
 * Een systeemfout gaat over de aansluiting en niet over de notificatie: geen antwoord, een 401, 403, 429
 * of 5xx van NotifyNL, een andere 4xx zonder het foutformaat van NotifyNL (die komt van een gateway
 * ervoor), of een API-key waar geen JWT uit te maken is. Die stelt de taak uit zonder dat het
 * een poging kost en telt mee voor {@link Verzendpauze}. Ook elke andere fout van de Profielservice (ook
 * een 400) en een KEK-versie die op deze pod niet geconfigureerd is stellen uit zonder poging, maar tellen
 * niet mee voor die pauze. Een 401 of 403 van de Profielservice telt in de metriek {@code nmc.profielservice.geweigerd}.
 * Is {@code geldig_tot} na het uitstel voorbij, dan eindigt de notificatie bij een volgende claim in
 * {@code verlopen}. Bij een herclaim komt die controle pas na het ontsleutelen en het opzoeken bij
 * NotifyNL, dus daar loopt het uitstel door zolang de KEK-versie ontbreekt of NotifyNL faalt.
 * <p>
 * Wat overblijft kost een poging: een 4xx van NotifyNL op het zoeken bij een herclaim en een antwoord
 * zonder bruikbaar notificatie-ID. Na {@code nmc.taak.max-pogingen} eindigt de notificatie in
 * {@code bezorgstatus-onbekend} als er een geplande poging is, want die kan al bij NotifyNL liggen, en
 * anders in {@code technisch-mislukt}. Is de sleutel van de notificatie gewist, of gaan sleutel of gegevens
 * met de geconfigureerde KEK niet open, dan volgt die eindstatus direct, zodat de Dienstverlener het hoort.
 * Een verkeerde KEK onder een bestaande versie houdt
 * {@link nl.rijksoverheid.moz.nmc.service.sleutel.KekOpstartcontrole} bij het opstarten tegen; zie daar wat
 * die controle niet ziet. Een herclaim na een verlopen lease hergebruikt de poging en zoekt eerst op
 * {@code reference}, zodat een al aangeboden e-mail niet nog eens gaat.
 */
@ApplicationScoped
public class VerzendTaakHandler implements TaakHandler {

    private final Overgangsfunctie overgangsfunctie;
    private final PogingRepository pogingRepository;
    private final TaakRepository taakRepository;
    private final TaakClaimer taakClaimer;
    private final Sleutelbeheer sleutelbeheer;
    private final ProfielServiceAdapter profielServiceAdapter;
    private final NotifyNLVerzendAdapter verzendAdapter;
    private final Duration uitstel;
    private final NotifyNLNavraagmomenten notifyNLNavraagmomenten;
    private final Verzendbeleid verzendbeleid;
    private final Verzendpauze verzendpauze;
    private final Counter profielserviceGeweigerd;
    private final Counter uitgesteldeAfwijzingen;
    private final Duration afwijzingUitstel;
    private final Clock clock;

    public VerzendTaakHandler(
            Overgangsfunctie overgangsfunctie,
            PogingRepository pogingRepository,
            TaakRepository taakRepository,
            TaakClaimer taakClaimer,
            Sleutelbeheer sleutelbeheer,
            ProfielServiceAdapter profielServiceAdapter,
            NotifyNLVerzendAdapter verzendAdapter,
            NotifyNLNavraagmomenten notifyNLNavraagmomenten,
            Verzendbeleid verzendbeleid,
            Verzendpauze verzendpauze,
            MeterRegistry meterRegistry,
            Clock clock,
            TaakConfig config,
            NotifyConfig notifyConfig) {
        this.overgangsfunctie = overgangsfunctie;
        this.pogingRepository = pogingRepository;
        this.taakRepository = taakRepository;
        this.taakClaimer = taakClaimer;
        this.sleutelbeheer = sleutelbeheer;
        this.profielServiceAdapter = profielServiceAdapter;
        this.verzendAdapter = verzendAdapter;
        this.uitstel = config.uitstel();
        this.notifyNLNavraagmomenten = notifyNLNavraagmomenten;
        this.verzendbeleid = verzendbeleid;
        this.verzendpauze = verzendpauze;
        this.profielserviceGeweigerd = Counter.builder("nmc.profielservice.geweigerd")
                .description("Aanroepen die de Profielservice met een 401 of 403 weigerde")
                .register(meterRegistry);
        this.afwijzingUitstel = notifyConfig.afwijzingUitstel();
        this.uitgesteldeAfwijzingen = Counter.builder("nmc.notify.uitgestelde-afwijzingen")
                .description("Verzendingen die NotifyNL weigerde en die wachten op herstel van de oorzaak")
                .register(meterRegistry);
        this.clock = clock;
    }

    @Override
    public TaakSoort taakSoort() {
        return TaakSoort.VERZENDEN;
    }

    /**
     * Geeft de notificatie van een uitgeputte verzendtaak een eindstatus (ADR 0024, beslispunt 2). Met een
     * geplande poging is dat {@code bezorgstatus-onbekend}: de e-mail kan al bij NotifyNL liggen, en dat is
     * de enige eindstatus die een latere receipt nog corrigeert. Zonder geplande poging is er niets
     * aangeboden en wordt het {@code technisch-mislukt}: vanuit {@code aangenomen} via
     * {@code in-verzending}, omdat er geen directe overgang is, en ook voor een herverzending die haar
     * poging nooit kon aanmaken en voor {@code in-verzending} zonder poging; anders plant de controletaak
     * de verzending elke ronde opnieuw. Een notificatie die al verder is, houdt haar status.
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
        } catch (KekOntbreektException e) {
            // Tijdens een uitrol kent een oude pod de nieuwe KEK-versie nog niet. Dat raakt elke notificatie
            // onder die versie en ligt niet aan de notificatie, dus het kost geen poging.
            Log.errorf("%s; verzendtaak voor notificatie %s uitgesteld", e.getMessage(), taak.getNotificatieId());

            return uitgesteld();
        } catch (SleutelGewistException e) {
            Log.warnf("%s; notificatie %s is niet meer te verzenden", e.getMessage(), taak.getNotificatieId());

            return nietMeerTeVerzenden(taak);
        } catch (OntsleutelenMisluktException e) {
            // KekOpstartcontrole laat een pod alleen starten als zijn KEK's de sleutels in de database openen;
            // wat hier niet opengaat, is een defect van deze rij en komt met herhalen niet terug.
            Log.errorf("%s; notificatie %s is niet meer te verzenden", e.getMessage(), taak.getNotificatieId());

            return nietMeerTeVerzenden(taak);
        }

        if (verzending == null) {
            return TaakUitkomst.alAfgerond();
        }

        lease.verleng();

        UUID notifyId;
        boolean bijVersturen = false;

        try {
            Optional<UUID> alAangeboden = verzending.herclaim()
                    ? verzendAdapter.zoekOpReference(verzending.pogingId().toString())
                    : Optional.empty();

            if (alAangeboden.isPresent()) {
                notifyId = alAangeboden.get();
            } else if (verzending.verlopen()) {
                // Het uitstel na een storing liep voorbij geldig_tot, en de poging ligt niet bij NotifyNL.
                return rondAfAls(taak, verzending, NotificatieStatus.VERLOPEN, Reden.VERLOPEN);
            } else {
                String emailAdres = emailAdres(verzending);

                if (emailAdres == null) {
                    return rondAfAls(taak, verzending, NotificatieStatus.NIET_BEZORGBAAR, Reden.GEEN_CONTACTGEGEVENS);
                }

                lease.verleng();
                bijVersturen = true;
                notifyId = verzendAdapter.verstuurEmail(
                        emailAdres,
                        verzending.templateId(),
                        verzending.personalisation(),
                        verzending.pogingId().toString());
                verzendpauze.registreerVerstuurd();
            }
        } catch (ProfielServiceException e) {
            // Een 400, 401 of 403 ligt aan de aanroep van het NMC, niet aan de poging: elke notificatie
            // zou anders in de tijd dat het verzoek of de toegang niet klopt op een eindstatus eindigen.
            // Het wachten wordt alleen door geldig_tot begrensd.
            if (e.status().filter(s -> s == 400 || s == 401 || s == 403).isPresent()) {
                if (e.status().get() != 400) {
                    profielserviceGeweigerd.increment();
                }

                Log.errorf(
                        e,
                        "Profielservice weigert de aanroep voor notificatie %s; verzendtaak uitgesteld",
                        verzending.notificatieId());

                return uitgesteld();
            }

            Log.warnf(
                    e,
                    "Profielservice niet beschikbaar voor notificatie %s; verzendtaak uitgesteld",
                    verzending.notificatieId());

            return uitgesteld();
        } catch (NotifyNLConfiguratieException e) {
            // Een configuratiefout raakt elke notificatie tegelijk en kost daarom geen poging.
            Log.errorf(
                    e,
                    "NotifyNL-configuratie ongeldig; verzendtaak voor notificatie %s uitgesteld",
                    verzending.notificatieId());
            verzendpauze.registreerSysteemfout(taak);

            return uitgesteld();
        } catch (NotifyNLVerzendException e) {
            if (e.isSysteemfout()) {
                Log.warnf(
                        e,
                        "Systeemfout bij NotifyNL voor notificatie %s; verzendtaak uitgesteld",
                        verzending.notificatieId());
                verzendpauze.registreerSysteemfout(taak);

                return uitgesteld();
            }

            if (e.isAdresAfgewezen()) {
                verzendpauze.registreerVerstuurd();
                Log.warnf(
                        "NotifyNL weigert het adres van notificatie %s (%s)",
                        verzending.notificatieId(), e.getMessage());

                return rondAfAls(taak, verzending, NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR);
            }

            if (e.isNotificatieAfgewezen()) {
                verzendpauze.registreerVerstuurd();
                Log.errorf(e, "NotifyNL wijst notificatie %s af; technisch-mislukt", verzending.notificatieId());

                return rondAfAls(taak, verzending, NotificatieStatus.TECHNISCH_MISLUKT, Reden.TECHNISCH);
            }

            if (bijVersturen && e.isAfgewezen()) {
                verzendpauze.registreerVerstuurd();
                uitgesteldeAfwijzingen.increment();
                // Zonder stacktrace: dezelfde fout kan de hele wachtrij raken.
                Log.errorf(
                        "NotifyNL weigert het versturen van notificatie %s; opnieuw over %s: %s",
                        verzending.notificatieId(), afwijzingUitstel, e.getMessage());

                return TaakUitkomst.uitgesteld(OffsetDateTime.now(clock).plus(afwijzingUitstel), false);
            }

            Log.errorf(
                    e,
                    "Onverwacht antwoord van NotifyNL voor notificatie %s; verzendtaak uitgesteld",
                    verzending.notificatieId());

            return uitgesteldAlsPoging();
        }

        UUID definitiefNotifyId = notifyId;
        QuarkusTransaction.requiringNew().run(() -> rondVerzendingAf(taak, verzending, definitiefNotifyId));

        return TaakUitkomst.alAfgerond();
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

        Ontvanger ontvanger =
                sleutelbeheer.ontsleutelOntvanger(notificatie.getId(), notificatie.getVersleuteldeGegevens());
        Map<String, String> personalisation =
                sleutelbeheer.ontsleutelPersonalisation(notificatie.getId(), notificatie.getVersleuteldeGegevens());

        return new Verzending(
                notificatie.getId(),
                notificatie.getDvId(),
                poging.getId(),
                herclaim,
                herclaim && notificatie.isVerlopen(nu),
                ontvanger,
                Regie.valueOf(notificatie.getRegie()),
                notificatie.getDienstverlenerNaam(),
                notificatie.getDienst(),
                notificatie.getTemplateId(),
                personalisation,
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
     * @return het adres, of null als de partij of het adres er niet is (eindstatus)
     * @throws ProfielServiceException bij een storing, die uitstel oplevert
     */
    private String emailAdres(Verzending verzending) {
        if (verzending.regie() == Regie.DECENTRAAL) {
            return verzending.ontvanger().waarde();
        }

        try {
            // Het adres uit de Profielservice wordt alleen gebruikt en niet opgeslagen.
            return profielServiceAdapter.zoekEmailAdres(new PartijIdentificatie(
                    IdentificatieType.valueOf(verzending.ontvanger().soort().name()),
                            verzending.ontvanger().waarde(),
                    verzending.dienstverlener(), verzending.dienst()));
        } catch (PartijNietGevondenException | GeenEmailadresGevondenException e) {
            Log.infof("Geen contactgegevens voor notificatie %s: %s", verzending.notificatieId(), e.getMessage());

            return null;
        }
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

    private TaakUitkomst uitgesteld() {
        return TaakUitkomst.uitgesteld(OffsetDateTime.now(clock).plus(uitstel), false);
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

    private TaakUitkomst uitgesteldAlsPoging() {
        return TaakUitkomst.uitgesteld(OffsetDateTime.now(clock).plus(uitstel), true);
    }

    private record Verzending(
            UUID notificatieId,
            UUID dvId,
            UUID pogingId,
            boolean herclaim,
            boolean verlopen,
            Ontvanger ontvanger,
            Regie regie,
            String dienstverlener,
            String dienst,
            String templateId,
            Map<String, String> personalisation,
            String traceId) {}
}
