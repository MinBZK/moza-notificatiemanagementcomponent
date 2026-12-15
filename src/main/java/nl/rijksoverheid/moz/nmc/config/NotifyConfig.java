package nl.rijksoverheid.moz.nmc.config;

import io.smallrye.config.ConfigMapping;
import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;

/**
 * De instellingen van de pauze bij een storing van NotifyNL onder {@code nmc.notify}. Een ongeldige
 * waarde laat de applicatie niet starten.
 */
@ConfigMapping(prefix = "nmc.notify")
public interface NotifyConfig {

    /**
     * Na hoeveel systeemfouten op rij de aanroepen van NotifyNL pauzeren.
     */
    @Min(1)
    int maxSysteemfouten();

    /**
     * De duur van de eerste pauze; verdubbelt per mislukte proef, tot ten hoogste een dag.
     */
    @DurationMin(nanos = 1)
    Duration pauzeWachttijd();
}
