package nl.rijksoverheid.moz.nmc.service.taak;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.logging.Log;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import nl.rijksoverheid.moz.nmc.config.NotifyConfig;
import nl.rijksoverheid.moz.nmc.config.TaakConfig;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.domain.VerzendpauzeStand;
import nl.rijksoverheid.moz.nmc.repository.VerzendpauzeRepository;

/**
 * De pauze op de aanroepen van NotifyNL bij een storing, als rij per Notify-service in
 * {@code verzendpauze}, zodat alle pods dezelfde pauze zien. Na {@code nmc.notify.max-systeemfouten}
 * systeemfouten op rij bij het verzenden claimt geen pod nog taken die NotifyNL aanroepen (verzenden en navraag).
 * <p>
 * Is de pauze om, dan krijgt één claim toegang voor één taak: de proef. Die claim schuift de pauze onder
 * de rijvergrendeling op met de duur van een proef, zodat een andere pod intussen niets claimt en de proef
 * van een uitgevallen pod vanzelf vervalt. Slaagt de proef, dan is de pauze voorbij. Een systeemfout geeft
 * de volgende pauze, die vanaf {@code nmc.notify.pauze-wachttijd} per mislukte proef verdubbelt tot ten
 * hoogste een dag. Geeft de proef geen uitsluitsel over NotifyNL, bijvoorbeeld omdat de notificatie
 * verlopen is, dan start de volgende ronde een nieuwe. Wacht er een verzendtaak, dan is die de proef en
 * niet een navraag; zie {@link TaakClaimer}.
 * <p>
 * Alleen verzendtaken beginnen en beëindigen de pauze: hun systeemfouten tellen, en een verstuurverzoek dat
 * NotifyNL verwerkt zet de teller op nul en heft de pauze op. Een navraag wacht op de pauze en heft haar niet
 * op, want NotifyNL kan het versturen weigeren terwijl opvragen werkt. Haar systeemfouten tellen alleen als
 * zij de proef was: dan volgt de volgende, langere pauze, zodat een achterstand aan navragen een NotifyNL
 * dat plat ligt niet elke ronde aanroept. Een systeemfout van een taak die al liep toen de pauze begon,
 * verlengt die niet. Lukt het vastleggen van een uitkomst niet, dan wordt dat alleen gelogd; de uitkomst van
 * de taak blijft.
 * <p>
 * Metrieken, met tag {@code notify_service}: {@code nmc.notify.pauze} is 1 zolang er een pauze is, en
 * {@code nmc.notify.systeemfouten} telt de systeemfouten (per pod), ook die van een navraag.
 */
@Startup
@ApplicationScoped
public class Verzendpauze {

    /** De enige Notify-service van het NMC; de rij komt uit migratie V18. */
    static final String NOTIFY_SERVICE = "standaard";

    private static final Duration MAX_WACHTTIJD = Duration.ofDays(1);

    // Een verzendtaak doet ten hoogste drie externe aanroepen, elk binnen één lease.
    private static final int LEASES_PER_PROEF = 3;

    private final VerzendpauzeRepository verzendpauzeRepository;
    private final Clock clock;
    private final int maxSysteemfouten;
    private final Duration pauzeWachttijd;
    private final Duration proefduur;
    private final Counter systeemfouten;

    public Verzendpauze(
            VerzendpauzeRepository verzendpauzeRepository,
            Clock clock,
            MeterRegistry meterRegistry,
            NotifyConfig config,
            TaakConfig taakConfig) {
        this.verzendpauzeRepository = verzendpauzeRepository;
        this.clock = clock;
        this.maxSysteemfouten = config.maxSysteemfouten();
        this.pauzeWachttijd = config.pauzeWachttijd();
        this.proefduur = taakConfig.lease().multipliedBy(LEASES_PER_PROEF);
        this.systeemfouten = Counter.builder("nmc.notify.systeemfouten")
                .description("Aanroepen van NotifyNL die op een systeemfout eindigden")
                .tag("notify_service", NOTIFY_SERVICE)
                .register(meterRegistry);
        Gauge.builder("nmc.notify.pauze", () -> isGepauzeerd() ? 1 : 0)
                .description("Of de aanroepen van NotifyNL gepauzeerd zijn")
                .tag("notify_service", NOTIFY_SERVICE)
                .register(meterRegistry);
    }

    /** Wat een claim van taken die NotifyNL aanroepen op dit moment mag. */
    public enum Toegang {
        OPEN,
        PROEF,
        DICHT
    }

    /**
     * Wat de claim mag. Vergrendelt de rij tot het einde van de transactie, zodat twee claims niet allebei
     * een proef starten.
     */
    @Transactional(Transactional.TxType.MANDATORY)
    public Toegang toegang() {
        OffsetDateTime tot = verzendpauzeRepository.vergrendel(NOTIFY_SERVICE).getGepauzeerdTot();

        if (tot == null) {
            return Toegang.OPEN;
        }

        return tot.isAfter(nu()) ? Toegang.DICHT : Toegang.PROEF;
    }

    /**
     * Houdt andere claims tegen zolang de proef duurt, in de transactie van {@link #toegang()}.
     *
     * @return tot wanneer de proef duurt; daaraan wordt haar uitkomst herkend
     */
    @Transactional(Transactional.TxType.MANDATORY)
    public OffsetDateTime startProef() {
        OffsetDateTime tot = nu().plus(proefduur);
        verzendpauzeRepository.vergrendel(NOTIFY_SERVICE).pauzeerTot(tot);

        return tot;
    }

    /** Laat meteen een volgende proef toe, tenzij deze al een uitkomst gaf. */
    public void geefProefTerug(OffsetDateTime eindeProefPeriode) {
        legVast(() -> verzendpauzeRepository.verzetPauze(NOTIFY_SERVICE, eindeProefPeriode, nu()));
    }

    /** Of er een pauze is, ook als die om is maar er nog niets verstuurd is. */
    public boolean isGepauzeerd() {
        return QuarkusTransaction.requiringNew().call(() -> verzendpauzeRepository.isGepauzeerd(NOTIFY_SERVICE));
    }

    /** NotifyNL heeft een verstuurverzoek verwerkt, ook als het antwoord een afwijzing was. */
    public void registreerVerstuurd() {
        legVast(() -> {
            if (verzendpauzeRepository.herstel(NOTIFY_SERVICE)) {
                Log.info(
                        "NotifyNL verwerkt verzendingen weer; teller van systeemfouten op nul en een eventuele pauze opgeheven");
            }
        });
    }

    /**
     * De aanroep van NotifyNL voor deze taak eindigde op een systeemfout. Die telt voor de pauze bij een
     * verzendtaak, en bij een navraag alleen als zij de proef was.
     */
    public void registreerSysteemfout(Taak taak) {
        systeemfouten.increment();
        boolean verzending = taak.getTaakSoort() == TaakSoort.VERZENDEN;

        if (!verzending && taak.getEindeProefPeriode() == null) {
            return;
        }

        legVast(() -> telSysteemfout(taak.getEindeProefPeriode(), verzending));
    }

    private void telSysteemfout(OffsetDateTime eindeProefPeriode, boolean verzending) {
        VerzendpauzeStand stand = verzendpauzeRepository.vergrendel(NOTIFY_SERVICE);
        OffsetDateTime lopend = stand.getGepauzeerdTot();
        boolean lopendeProef = lopend != null && eindeProefPeriode != null && lopend.isEqual(eindeProefPeriode);

        // Tijdens een pauze telt alleen de lopende proef, en zonder pauze alleen een verzending.
        if (lopend == null ? !verzending : !lopendeProef) {
            return;
        }

        int opRij = stand.telSysteemfout();

        if (opRij < maxSysteemfouten) {
            return;
        }

        OffsetDateTime tot = nu().plus(wachttijd(opRij - maxSysteemfouten));
        stand.pauzeerTot(tot);
        Log.errorf("Aanroepen van NotifyNL gepauzeerd tot %s na %d systeemfouten op rij", tot, opRij);
    }

    private static void legVast(Runnable wijziging) {
        try {
            QuarkusTransaction.requiringNew().run(wijziging);
        } catch (RuntimeException e) {
            Log.warn("De stand van de verzendpauze kon niet worden bijgewerkt", e);
        }
    }

    /** De duur van de pauze: verdubbelt per stap, begrensd op een dag zodat een lange storing niet overloopt. */
    private Duration wachttijd(int stap) {
        Duration wachttijd = pauzeWachttijd.multipliedBy(1L << Math.min(stap, 20));

        return wachttijd.compareTo(MAX_WACHTTIJD) > 0 ? MAX_WACHTTIJD : wachttijd;
    }

    /** De huidige tijd op microseconden, zoals de database die bewaart: de proef wordt aan dit tijdstip herkend. */
    private OffsetDateTime nu() {
        return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
