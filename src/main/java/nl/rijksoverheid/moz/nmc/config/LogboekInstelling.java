package nl.rijksoverheid.moz.nmc.config;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Instelling die zegt of het Logboek Dataverwerkingen aan staat. Werk dat alleen de logregel dient, zoals het
 * ontsleutelen van de betrokkene, blijft achterwege als het uit staat. Een eigen bean en geen
 * {@code @ConfigMapping}: de prefix {@code logboekdataverwerking} is van de wrapper, en een mapping moet elke
 * property eronder kennen.
 */
@ApplicationScoped
public class LogboekInstelling {

    private final boolean aan;

    public LogboekInstelling(
            @ConfigProperty(name = "logboekdataverwerking.enabled", defaultValue = "false") boolean aan) {
        this.aan = aan;
    }

    public boolean aan() {
        return aan;
    }
}
