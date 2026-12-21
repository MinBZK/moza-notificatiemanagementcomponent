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
            eisFscWaarde("jwks-url", fsc.jwksUrl());
            eisFscWaarde("uitgever", fsc.uitgever());
            eisFscWaarde("inway-adres", fsc.inwayAdres());
            eisFscWaarde("groep", fsc.groep());
            eisFscWaarde("dienst", fsc.dienst());

            // Wie de JWKS onderweg kan vervangen, kan zelf tokens ondertekenen.
            URI jwksUrl = fsc.jwksUrl().get();

            if (!"https".equals(jwksUrl.getScheme()) && !LOKAAL.contains(String.valueOf(jwksUrl.getHost()))) {
                throw new IllegalStateException("nmc.fsc.jwks-url moet https zijn, is " + jwksUrl);
            }
        }

        // Zonder token weigert de CHS elke start, zonder link wijst zij het verzoek af.
        if (chs.url().isPresent()) {
            eisChsWaarde("bearer-token", chs.bearerToken());
            eisChsWaarde("link", chs.link());

            // Het token en de identificatie van de ontvanger gaan naar dit adres.
            URI url = chs.url().get();

            if (!"https".equals(url.getScheme()) && !LOKAAL.contains(String.valueOf(url.getHost()))) {
                throw new IllegalStateException("nmc.chs.url moet https zijn, is " + url);
            }

            // De CHS wijst een start met een relatieve link af.
            URI link = chs.link().get();

            if (!link.isAbsolute()) {
                throw new IllegalStateException("nmc.chs.link moet een volledig adres zijn, is " + link);
            }
        }
    }

    private static void eisChsWaarde(String naam, Optional<?> waarde) {
        if (waarde.isEmpty()) {
            throw new IllegalStateException(
                    "nmc.chs." + naam + " ontbreekt; verplicht zolang nmc.chs.url is ingesteld");
        }
    }

    private static void eisFscWaarde(String naam, Optional<?> waarde) {
        if (waarde.isEmpty()) {
            throw new IllegalStateException(
                    "nmc.fsc." + naam + " ontbreekt; verplicht zolang nmc.fsc.ingeschakeld aan staat");
        }
    }
}
