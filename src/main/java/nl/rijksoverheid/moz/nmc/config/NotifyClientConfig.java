package nl.rijksoverheid.moz.nmc.config;

import io.smallrye.config.ConfigMapping;
import jakarta.validation.constraints.Positive;

/**
 * De time-outs van de REST-client naar NotifyNL onder {@code quarkus.rest-client.notify}, in
 * milliseconden. De properties zijn van Quarkus; deze mapping leest ze alleen mee, zodat de
 * controle dezelfde waarden ziet als de client. Een ongeldige waarde laat de applicatie niet starten.
 */
@ConfigMapping(prefix = "quarkus.rest-client.notify")
public interface NotifyClientConfig {

    /**
     * Hoe lang het verbinden mag duren. Nul of negatief zou de time-out uitzetten.
     */
    @Positive
    long connectTimeout();

    /**
     * Hoe lang een stilte bij het lezen mag duren, en ook het wachten op een verbinding. Nul of negatief
     * zou de time-out uitzetten.
     */
    @Positive
    long readTimeout();
}
