package nl.rijksoverheid.moz.nmc.config;

import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;

/**
 * Controleert bij het opstarten de regels die over meer dan één property gaan. Een geschonden regel
 * laat de applicatie niet starten.
 */
@Startup
@ApplicationScoped
public class ConfigValidatie {

    // Een test of een ontwikkelaar praat zonder TLS met de eigen machine.
    private static final Set<String> LOKAAL = Set.of("localhost", "127.0.0.1");

    private static final String FSC_AAN = "nmc.fsc.ingeschakeld aan staat";
    private static final String CHS_MET_URL = "nmc.chs.url is ingesteld";

    public ConfigValidatie(
            TaakConfig taak,
            WebhookConfig webhook,
            VerzendbudgetConfig verzendbudget,
            WissenConfig wissen,
            AfleverbewijsConfig afleverbewijs,
            FscConfig fsc,
            NotifyClientConfig notifyClient,
            ChsConfig chs) {
        // Een aanroep die langer duurt dan de lease, laat een tweede worker dezelfde bundel nog eens afleveren.
        if (webhook.timeout().compareTo(taak.lease()) >= 0) {
            throw new IllegalStateException("nmc.webhook.timeout moet korter dan nmc.taak.lease (" + taak.lease()
                    + ") zijn, is " + webhook.timeout());
        }

        // De handler verlengt de lease vóór elke aanroep van NotifyNL, niet tijdens; de adapter breekt een
        // aanroep af na de som van beide time-outs.
        Duration notifyTimeout =
                Duration.ofMillis(notifyClient.connectTimeout()).plusMillis(notifyClient.readTimeout());

        if (notifyTimeout.compareTo(taak.lease()) >= 0) {
            throw new IllegalStateException("quarkus.rest-client.notify.connect-timeout en"
                    + " quarkus.rest-client.notify.read-timeout moeten samen korter dan nmc.taak.lease ("
                    + taak.lease() + ") zijn, zijn " + notifyClient.connectTimeout() + " ms + "
                    + notifyClient.readTimeout() + " ms");
        }

        if ((long) verzendbudget.verzendReservering() + verzendbudget.navraagReservering()
                > verzendbudget.tokensPerMinuut()) {
            throw new IllegalStateException(
                    "nmc.verzendbudget.verzend-reservering en nmc.verzendbudget.navraag-reservering"
                            + " zijn samen meer dan nmc.verzendbudget.tokens-per-minuut: "
                            + verzendbudget.verzendReservering()
                            + " + " + verzendbudget.navraagReservering() + " > " + verzendbudget.tokensPerMinuut());
        }

        // De rij verdwijnt met de versleutelde gegevens; wissen moet dus eerder of tegelijk.
        if (afleverbewijs.bewaartermijn().compareTo(wissen.termijn()) < 0) {
            throw new IllegalStateException("nmc.afleverbewijs.bewaartermijn (" + afleverbewijs.bewaartermijn()
                    + ") mag niet korter zijn dan nmc.wissen.termijn (" + wissen.termijn() + ")");
        }

        if (fsc.ingeschakeld()) {
            eisWaarde("nmc.fsc.jwks-url", fsc.jwksUrl(), FSC_AAN);
            eisWaarde("nmc.fsc.uitgever", fsc.uitgever(), FSC_AAN);
            eisWaarde("nmc.fsc.inway-adres", fsc.inwayAdres(), FSC_AAN);
            eisWaarde("nmc.fsc.groep", fsc.groep(), FSC_AAN);
            eisWaarde("nmc.fsc.dienst", fsc.dienst(), FSC_AAN);

            // Wie de JWKS onderweg kan vervangen, kan zelf tokens ondertekenen.
            eisHttps("nmc.fsc.jwks-url", fsc.jwksUrl().get());
        }

        // Zonder token weigert de CHS elke start, zonder link wijst zij het verzoek af.
        if (chs.url().isPresent()) {
            eisWaarde("nmc.chs.bearer-token", chs.bearerToken(), CHS_MET_URL);
            eisWaarde("nmc.chs.link", chs.link(), CHS_MET_URL);

            // Het token en de identificatie van de ontvanger gaan naar dit adres.
            eisHttps("nmc.chs.url", chs.url().get());

            // De CHS wijst een start met een relatieve link af.
            URI link = chs.link().get();

            if (!link.isAbsolute()) {
                throw new IllegalStateException("nmc.chs.link moet een volledig adres zijn, is " + link);
            }
        }
    }

    /**
     * @param property   de volledige naam van de property, voor de foutmelding
     * @param waarde     de ingestelde waarde
     * @param voorwaarde wanneer de waarde verplicht is, als vervolg op "verplicht zolang"
     */
    private static void eisWaarde(String property, Optional<?> waarde, String voorwaarde) {
        if (waarde.isEmpty()) {
            throw new IllegalStateException(property + " ontbreekt; verplicht zolang " + voorwaarde);
        }
    }

    private static void eisHttps(String property, URI url) {
        if (!"https".equals(url.getScheme()) && !LOKAAL.contains(String.valueOf(url.getHost()))) {
            throw new IllegalStateException(property + " moet https zijn, is " + url);
        }
    }
}
