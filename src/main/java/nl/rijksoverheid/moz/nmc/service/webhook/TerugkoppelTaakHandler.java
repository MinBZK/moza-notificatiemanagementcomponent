package nl.rijksoverheid.moz.nmc.service.webhook;

import io.quarkus.logging.Log;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.client.webhook.NotificatieStatusEvent;
import nl.rijksoverheid.moz.nmc.client.webhook.WebhookLeveringException;
import nl.rijksoverheid.moz.nmc.config.WebhookConfig;
import nl.rijksoverheid.moz.nmc.domain.Cursor;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.domain.Webhookpositie;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.repository.WebhookpositieRepository;
import nl.rijksoverheid.moz.nmc.service.feed.EventPagina;
import nl.rijksoverheid.moz.nmc.service.feed.Eventfeed;
import nl.rijksoverheid.moz.nmc.service.taak.TaakClaimer;
import nl.rijksoverheid.moz.nmc.service.taak.TaakHandler;
import nl.rijksoverheid.moz.nmc.service.taak.TaakUitkomst;

/**
 * De terugkoppeltaak: één taak per dienstverlener met een webhook, die zichzelf steeds opnieuw plant.
 * Per ronde leest hij de events na de leverpositie onder het watermerk van de feed en levert ze als
 * één bundel aan de webhook. Na een 2xx gaat de leverpositie vooruit in dezelfde transactie die de
 * taak opnieuw plant, zodat een worker die zijn lease verloor de positie niet verzet. Een 2xx is
 * geen bevestiging; die schrijft de Dienstverlener zelf met de feedcursor. Zonder leverpositie legt
 * de eerste ronde de kop van het log vast: de webhook krijgt alleen events van na zijn registratie.
 * Vervalt de webhook-URL, dan vervalt de taak en gaat de leverpositie weg.
 * <p>
 * De controletaak plant de eerste terugkoppeltaak, dus een nieuwe webhook-URL gaat binnen
 * {@code nmc.controle.interval} leveren. Een unieke index houdt het op één taak per dienstverlener,
 * en met de claim levert normaal maar één pod tegelijk aan dezelfde webhook. Een bundel bevat ten hoogste
 * {@code webhook_bundel} uit het register, anders {@code nmc.webhook.bundel}, en nooit meer dan
 * {@code nmc.feed.max-pagina} events.
 * <p>
 * Een geslaagde ronde zet de pogingen van de taak terug, zodat alleen een reeks onverwachte fouten
 * op rij hem op mislukt zet en niet fouten verspreid over zijn hele levensduur.
 * <p>
 * Een mislukte levering kost de taak geen poging. De wachttijd is {@code nmc.webhook.herpoging-wachttijd},
 * verdubbeld per mislukking op rij; vanaf {@code webhook_max_mislukkingen} uit het register (anders
 * {@code nmc.webhook.max-mislukkingen}) pauzeert de webhook met {@code nmc.webhook.pauze-wachttijd},
 * verdubbeld per verdere mislukking. Beide wachttijden zijn begrensd op een dag. Een geslaagde levering
 * zet de teller terug. Een ongeldige webhook-URL geldt als mislukking die direct pauzeert, zonder
 * aanroep, en wordt als ERROR gelogd.
 */
@ApplicationScoped
public class TerugkoppelTaakHandler implements TaakHandler {

    static final Duration MAX_WACHTTIJD = Duration.ofDays(1);

    private final DienstverlenerRepository dienstverlenerRepository;
    private final WebhookpositieRepository webhookpositieRepository;
    private final Eventfeed eventfeed;
    private final WebhookUrlValidator webhookUrlValidator;
    private final WebhookDispatcher webhookDispatcher;
    private final TaakClaimer taakClaimer;
    private final Duration interval;
    private final int bundel;
    private final int maxMislukkingen;
    private final Duration herpogingWachttijd;
    private final Duration pauzeWachttijd;
    private final Clock clock;

    public TerugkoppelTaakHandler(
            DienstverlenerRepository dienstverlenerRepository,
            WebhookpositieRepository webhookpositieRepository,
            Eventfeed eventfeed,
            WebhookUrlValidator webhookUrlValidator,
            WebhookDispatcher webhookDispatcher,
            TaakClaimer taakClaimer,
            Clock clock,
            WebhookConfig config) {
        this.dienstverlenerRepository = dienstverlenerRepository;
        this.webhookpositieRepository = webhookpositieRepository;
        this.eventfeed = eventfeed;
        this.webhookUrlValidator = webhookUrlValidator;
        this.webhookDispatcher = webhookDispatcher;
        this.taakClaimer = taakClaimer;
        this.interval = config.interval();
        this.bundel = config.bundel();
        this.maxMislukkingen = config.maxMislukkingen();
        this.herpogingWachttijd = config.herpogingWachttijd();
        this.pauzeWachttijd = config.pauzeWachttijd();
        this.clock = clock;
    }

    // Eén rij per dienstverlener; de controletaak maakt hem niet opnieuw aan zolang er een rij staat.
    @Override
    public boolean periodiek() {
        return true;
    }

    @Override
    public TaakSoort taakSoort() {
        return TaakSoort.TERUGKOPPELEN;
    }

    @Override
    public TaakUitkomst voerUit(Taak taak, Lease lease) {
        UUID dvId = taak.getDvId();
        Ronde ronde = QuarkusTransaction.requiringNew().call(() -> bereidVoor(dvId));

        return switch (ronde) {
            case GeenWebhook() -> {
                Log.infof("Dienstverlener %s heeft geen webhook meer; de terugkoppeltaak vervalt", dvId);
                yield TaakUitkomst.afgerond();
            }
            case Gepauzeerd g -> TaakUitkomst.uitgesteld(g.tot(), false);
            case GeenEvents() -> {
                QuarkusTransaction.requiringNew().run(() -> taakClaimer.herplanNaSucces(taak, nu().plus(interval)));
                yield TaakUitkomst.alAfgerond();
            }
            case OngeldigeUrl o -> {
                Log.errorf(
                        "Webhook-URL van dienstverlener %s is ongeldig (%s); de webhook pauzeert zonder aanroep",
                        dvId, o.reden());
                QuarkusTransaction.requiringNew().run(() -> registreerMislukking(taak, o.maxMislukkingen(), true));
                yield TaakUitkomst.alAfgerond();
            }
            case Levering l -> lever(taak, lease, l);
        };
    }

    private TaakUitkomst lever(Taak taak, Lease lease, Levering levering) {
        lease.verleng();

        try {
            webhookDispatcher.lever(levering.url(), levering.events(), levering.cursor(), levering.oin());
        } catch (WebhookLeveringException e) {
            Log.warnf(
                    e,
                    "Levering van %d event(s) aan de webhook van dienstverlener %s mislukt",
                    levering.events().size(),
                    taak.getDvId());
            QuarkusTransaction.requiringNew().run(() -> registreerMislukking(taak, levering.maxMislukkingen(), false));

            return TaakUitkomst.alAfgerond();
        }

        QuarkusTransaction.requiringNew().run(() -> registreerLevering(taak, levering));

        return TaakUitkomst.alAfgerond();
    }

    private Ronde bereidVoor(UUID dvId) {
        Optional<Dienstverlener> dienstverlener = dienstverlenerRepository.findByIdOptional(dvId);
        Optional<String> webhookUrl = dienstverlener.flatMap(Dienstverlener::getWebhookUrl);

        if (webhookUrl.isEmpty()) {
            // Opnieuw aanzetten begint dan weer bij het moment van registratie.
            webhookpositieRepository.deleteById(dvId);

            return new GeenWebhook();
        }

        int max = dienstverlener.get().getWebhookMaxMislukkingen().orElse(maxMislukkingen);
        int grootte = dienstverlener.get().getWebhookBundel().orElse(bundel);
        Webhookpositie positie = webhookpositieRepository.zoek(dvId);

        if (positie.getGepauzeerdTot() != null && positie.getGepauzeerdTot().isAfter(nu())) {
            return new Gepauzeerd(positie.getGepauzeerdTot());
        }

        if (positie.getPositie() == null) {
            // De eerste ronde is het registratiemoment: de webhook krijgt alleen events van daarna.
            positie = new Webhookpositie(dvId, eventfeed.kopVanHetLog(), positie.getMislukkingen(), null);
            webhookpositieRepository.bewaar(positie, nu());
            Log.infof(
                    "Webhook van dienstverlener %s geregistreerd; de levering begint na positie %s",
                    dvId, positie.getPositie());
        }

        String url;
        try {
            url = webhookUrlValidator.controleer(webhookUrl.get());
        } catch (OngeldigeWebhookUrlException e) {
            return new OngeldigeUrl(e.getMessage(), max);
        }

        EventPagina pagina = eventfeed.leesVoorWebhook(dvId, positie.getPositie(), grootte);

        if (pagina.events().isEmpty()) {
            return new GeenEvents();
        }

        List<NotificatieStatusEvent> events = pagina.events().stream()
                .map(event -> NotificatieStatusEvent.of(event, eventfeed.source()))
                .toList();

        return new Levering(url, events, pagina.cursor(), dienstverlener.get().getOin(), max);
    }

    // Direct weer aan de beurt: er kunnen meer events klaarstaan dan in één bundel pasten.
    private void registreerLevering(Taak taak, Levering levering) {
        OffsetDateTime nu = nu();
        taakClaimer.herplanNaSucces(taak, nu);
        webhookpositieRepository.bewaar(new Webhookpositie(taak.getDvId(), levering.cursor(), 0, null), nu);
    }

    private void registreerMislukking(Taak taak, int max, boolean directPauzeren) {
        OffsetDateTime nu = nu();
        Webhookpositie positie = webhookpositieRepository.zoek(taak.getDvId());
        int mislukkingen = positie.getMislukkingen() + 1;
        boolean pauzeert = directPauzeren || mislukkingen >= max;
        Duration wachttijd = pauzeert
                ? oplopend(pauzeWachttijd, Math.max(0, mislukkingen - max))
                : oplopend(herpogingWachttijd, mislukkingen - 1);
        OffsetDateTime due = nu.plus(wachttijd);

        taakClaimer.stelUit(taak, due, false);
        webhookpositieRepository.bewaar(
                new Webhookpositie(taak.getDvId(), positie.getPositie(), mislukkingen, pauzeert ? due : null), nu);

        if (pauzeert) {
            Log.warnf(
                    "Webhook van dienstverlener %s gepauzeerd tot %s na %d mislukte levering(en) op rij; de feed "
                            + "blijft beschikbaar",
                    taak.getDvId(), due, mislukkingen);
        }
    }

    // Verdubbelt per stap, begrensd op een dag zodat een hoog aantal mislukkingen niet overloopt.
    static Duration oplopend(Duration basis, int stap) {
        Duration wachttijd = basis.multipliedBy(1L << Math.min(stap, 20));

        return wachttijd.compareTo(MAX_WACHTTIJD) > 0 ? MAX_WACHTTIJD : wachttijd;
    }

    private OffsetDateTime nu() {
        return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private sealed interface Ronde {}

    private record GeenWebhook() implements Ronde {}

    private record Gepauzeerd(OffsetDateTime tot) implements Ronde {}

    private record GeenEvents() implements Ronde {}

    private record OngeldigeUrl(String reden, int maxMislukkingen) implements Ronde {}

    private record Levering(
            String url, List<NotificatieStatusEvent> events, Cursor cursor, String oin, int maxMislukkingen)
            implements Ronde {}
}
