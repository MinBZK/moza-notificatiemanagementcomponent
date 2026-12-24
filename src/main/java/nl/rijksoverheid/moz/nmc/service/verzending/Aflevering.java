package nl.rijksoverheid.moz.nmc.service.verzending;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLConfiguratieException;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendAdapter;
import nl.rijksoverheid.moz.nmc.client.notifynl.NotifyNLVerzendException;
import nl.rijksoverheid.moz.nmc.client.profielservice.GeenEmailadresGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.PartijNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.profielservice.ProfielServiceException;
import nl.rijksoverheid.moz.nmc.config.NotifyConfig;
import nl.rijksoverheid.moz.nmc.domain.NotificatieStatus;
import nl.rijksoverheid.moz.nmc.domain.Reden;
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOntbreektException;
import nl.rijksoverheid.moz.nmc.service.sleutel.OntsleutelenMisluktException;
import nl.rijksoverheid.moz.nmc.service.sleutel.SleutelGewistException;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;
import nl.rijksoverheid.moz.nmc.service.taak.Verzendpauze;

/**
 * De aflevering van een verzending bij NotifyNL en de indeling van elke fout daarbij: welke fout uitstelt,
 * welke een poging kost en welke de notificatie een eindstatus geeft. {@link VerzendTaakHandler} roept haar
 * buiten een transactie aan en voert de uitkomst uit, ook wat die over de aansluiting op NotifyNL zegt.
 * <p>
 * Bij een herclaim na een verlopen lease zoekt de aflevering eerst op {@code reference}, zodat een al
 * aangeboden e-mail niet nog eens gaat. Daarna: na {@code geldig_tot} geen verzending meer, anders het adres
 * en de aanroep van NotifyNL.
 * <p>
 * Wat een fout met de taak doet:
 * <ul>
 *   <li><b>Adres of partij</b>: direct {@code niet-bezorgbaar}. De Profielservice kent de partij niet (404 of
 *       422) of heeft geen e-mailadres, of NotifyNL geeft een {@code ValidationError} op {@code email_address}.
 *   <li><b>Gegevens van de notificatie</b>: direct {@code technisch-mislukt}. Een 400 van NotifyNL die zeker
 *       over die gegevens gaat, zoals een ontbrekende personalisation.
 *   <li><b>Andere 4xx van NotifyNL op het versturen</b>: uitstel met {@code nmc.notify.afwijzing-uitstel}
 *       zonder poging, omdat de oorzaak in de configuratie van het NMC kan liggen (API-key, service,
 *       template). Telt in {@code nmc.notify.uitgestelde-afwijzingen}, niet voor de pauze: de fout kan ook
 *       maar één berichttype raken.
 *   <li><b>Systeemfout van NotifyNL</b>: uitstel zonder poging; telt voor {@link Verzendpauze}. Geen antwoord,
 *       een 401, 403, 429 of 5xx, een 4xx zonder het foutformaat van NotifyNL (van een gateway ervoor), of een
 *       API-key waar geen JWT uit te maken is.
 *   <li><b>Andere fout van de Profielservice, of een KEK-versie die deze pod niet kent</b>: uitstel zonder
 *       poging; telt niet voor de pauze. Een 401 of 403 telt in {@code nmc.profielservice.geweigerd}.
 *   <li><b>4xx van NotifyNL op het zoeken bij een herclaim, of een antwoord zonder bruikbaar
 *       notificatie-ID</b>: kost een poging. Na {@code nmc.taak.max-pogingen} volgt de eindstatus van
 *       {@link VerzendTaakHandler#handelUitputtingAf}.
 *   <li><b>Sleutel gewist, of sleutel of gegevens gaan met de geconfigureerde KEK niet open</b>: direct die
 *       eindstatus, zodat de Dienstverlener het hoort. Een verkeerde KEK onder een bestaande versie houdt
 *       {@link nl.rijksoverheid.moz.nmc.service.sleutel.KekOpstartcontrole} bij het opstarten tegen; zie daar
 *       wat die controle niet ziet.
 * </ul>
 * Is {@code geldig_tot} na een uitstel voorbij, dan eindigt de notificatie bij een volgende claim in
 * {@code verlopen}. Bij een herclaim komt die controle pas na het ontsleutelen en het zoeken, dus daar loopt
 * het uitstel door zolang de KEK-versie ontbreekt of NotifyNL faalt.
 */
@ApplicationScoped
class Aflevering {

    private final Adresbepaling adresbepaling;
    private final NotifyNLVerzendAdapter verzendAdapter;
    private final Duration afwijzingUitstel;
    private final Counter profielserviceGeweigerd;
    private final Counter uitgesteldeAfwijzingen;

    Aflevering(
            Adresbepaling adresbepaling,
            NotifyNLVerzendAdapter verzendAdapter,
            NotifyConfig notifyConfig,
            MeterRegistry meterRegistry) {
        this.adresbepaling = adresbepaling;
        this.verzendAdapter = verzendAdapter;
        this.afwijzingUitstel = notifyConfig.afwijzingUitstel();
        this.profielserviceGeweigerd = Counter.builder("nmc.profielservice.geweigerd")
                .description("Aanroepen die de Profielservice met een 401 of 403 weigerde")
                .register(meterRegistry);
        this.uitgesteldeAfwijzingen = Counter.builder("nmc.notify.uitgestelde-afwijzingen")
                .description("Verzendingen die NotifyNL weigerde en die wachten op herstel van de oorzaak")
                .register(meterRegistry);
    }

    /** Wat de aflevering over de aansluiting op NotifyNL leerde, voor {@link Verzendpauze}. */
    enum Aansluiting {
        /** NotifyNL verwerkte het verstuurverzoek, ook als het antwoord een afwijzing was. */
        WERKT,
        /** De aanroep eindigde op een systeemfout. */
        FAALT,
        /** Er is niets verstuurd, of het antwoord zegt niets over de aansluiting. */
        ONBEKEND
    }

    /** Wat de aflevering oplevert. */
    sealed interface Uitkomst {

        /** Wat deze uitkomst over de aansluiting op NotifyNL zegt. */
        Aansluiting aansluiting();
    }

    /** Wat een fout bij het ontsleutelen betekent. */
    sealed interface Ontsleutelgevolg {}

    /** NotifyNL heeft de e-mail aangenomen, nu of bij een eerdere claim. */
    record Aangeboden(UUID notifyId, Aansluiting aansluiting) implements Uitkomst {}

    /** De notificatie krijgt een eindstatus, als er intussen geen receipt voorging. */
    record Eindstatus(NotificatieStatus naar, Reden reden, Aansluiting aansluiting) implements Uitkomst {

        Eindstatus(NotificatieStatus naar, Reden reden) {
            this(naar, reden, Aansluiting.ONBEKEND);
        }
    }

    /**
     * De taak wordt uitgesteld, en telt als poging als herhalen dezelfde fout kan geven. Zonder
     * {@code wachttijd} geldt die van de taak.
     */
    record Uitstel(boolean kostPoging, Optional<Duration> wachttijd, Aansluiting aansluiting)
            implements Uitkomst, Ontsleutelgevolg {

        Uitstel(boolean kostPoging) {
            this(kostPoging, Optional.empty(), Aansluiting.ONBEKEND);
        }
    }

    /** De fout komt met herhalen niet terug: de notificatie wordt afgehandeld als bij een uitgeputte taak. */
    record NietMeerTeVerzenden() implements Ontsleutelgevolg {}

    /**
     * Levert de verzending af bij NotifyNL, of vindt een eerdere aflevering terug.
     *
     * @param verzending wat de eerste transactie klaarzette
     * @param lease      de lease van de verzendtaak, verlengd vóór de aanroep van NotifyNL
     * @throws nl.rijksoverheid.moz.nmc.service.taak.TaakVerlorenException als de taak intussen bij een andere
     *     worker ligt
     */
    Uitkomst lever(Verzending verzending, TaakHandler.Lease lease) {
        boolean bijVersturen = false;

        try {
            Optional<UUID> alAangeboden = verzending.herclaim()
                    ? verzendAdapter.zoekOpReference(verzending.pogingId().toString())
                    : Optional.empty();

            if (alAangeboden.isPresent()) {
                return new Aangeboden(alAangeboden.get(), Aansluiting.ONBEKEND);
            }

            if (verzending.verlopen()) {
                // Het uitstel na een storing liep voorbij geldig_tot, en de poging ligt niet bij NotifyNL.
                return new Eindstatus(NotificatieStatus.VERLOPEN, Reden.VERLOPEN);
            }

            String emailAdres = adresbepaling.emailAdres(verzending);
            lease.verleng();
            bijVersturen = true;
            UUID notifyId = verzendAdapter.verstuurEmail(
                    emailAdres,
                    verzending.templateId(),
                    verzending.personalisation(),
                    verzending.pogingId().toString());

            return new Aangeboden(notifyId, Aansluiting.WERKT);
        } catch (PartijNietGevondenException | GeenEmailadresGevondenException e) {
            Log.infof("Geen contactgegevens voor notificatie %s: %s", verzending.notificatieId(), e.getMessage());

            return new Eindstatus(NotificatieStatus.NIET_BEZORGBAAR, Reden.GEEN_CONTACTGEGEVENS);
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

                return new Uitstel(false);
            }

            Log.warnf(
                    e,
                    "Profielservice niet beschikbaar voor notificatie %s; verzendtaak uitgesteld",
                    verzending.notificatieId());

            return new Uitstel(false);
        } catch (NotifyNLConfiguratieException e) {
            // Een configuratiefout raakt elke notificatie tegelijk en kost daarom geen poging.
            Log.errorf(
                    e,
                    "NotifyNL-configuratie ongeldig; verzendtaak voor notificatie %s uitgesteld",
                    verzending.notificatieId());

            return new Uitstel(false, Optional.empty(), Aansluiting.FAALT);
        } catch (NotifyNLVerzendException e) {
            return bijNotifyNLFout(e, verzending.notificatieId(), bijVersturen);
        }
    }

    /**
     * Wat een fout bij het ontsleutelen in de eerste transactie betekent.
     *
     * @param e             de fout
     * @param notificatieId de notificatie, voor de log
     */
    static Ontsleutelgevolg bijOntsleutelfout(OntsleutelenMisluktException e, UUID notificatieId) {
        return switch (e) {
            case KekOntbreektException k -> {
                // Tijdens een uitrol kent een oude pod de nieuwe KEK-versie nog niet. Dat raakt elke notificatie
                // onder die versie en ligt niet aan de notificatie, dus het kost geen poging.
                Log.errorf("%s; verzendtaak voor notificatie %s uitgesteld", k.getMessage(), notificatieId);

                yield new Uitstel(false);
            }
            case SleutelGewistException g -> {
                Log.warnf("%s; notificatie %s is niet meer te verzenden", g.getMessage(), notificatieId);

                yield new NietMeerTeVerzenden();
            }
            default -> {
                // KekOpstartcontrole laat een pod alleen starten als zijn KEK's de sleutels in de database openen;
                // wat hier niet opengaat, is een defect van deze rij en komt met herhalen niet terug.
                Log.errorf("%s; notificatie %s is niet meer te verzenden", e.getMessage(), notificatieId);

                yield new NietMeerTeVerzenden();
            }
        };
    }

    private Uitkomst bijNotifyNLFout(NotifyNLVerzendException e, UUID notificatieId, boolean bijVersturen) {
        if (e.isSysteemfout()) {
            Log.warnf(e, "Systeemfout bij NotifyNL voor notificatie %s; verzendtaak uitgesteld", notificatieId);

            return new Uitstel(false, Optional.empty(), Aansluiting.FAALT);
        }

        if (e.isAdresAfgewezen()) {
            Log.warnf("NotifyNL weigert het adres van notificatie %s (%s)", notificatieId, e.getMessage());

            return new Eindstatus(NotificatieStatus.NIET_BEZORGBAAR, Reden.ONBEREIKBAAR, Aansluiting.WERKT);
        }

        if (e.isNotificatieAfgewezen()) {
            Log.errorf(e, "NotifyNL wijst notificatie %s af; technisch-mislukt", notificatieId);

            return new Eindstatus(NotificatieStatus.TECHNISCH_MISLUKT, Reden.TECHNISCH, Aansluiting.WERKT);
        }

        if (bijVersturen && e.isAfgewezen()) {
            uitgesteldeAfwijzingen.increment();
            // Zonder stacktrace: dezelfde fout kan de hele wachtrij raken.
            Log.errorf(
                    "NotifyNL weigert het versturen van notificatie %s; opnieuw over %s: %s",
                    notificatieId, afwijzingUitstel, e.getMessage());

            return new Uitstel(false, Optional.of(afwijzingUitstel), Aansluiting.WERKT);
        }

        Log.errorf(e, "Onverwacht antwoord van NotifyNL voor notificatie %s; verzendtaak uitgesteld", notificatieId);

        return new Uitstel(true);
    }
}
