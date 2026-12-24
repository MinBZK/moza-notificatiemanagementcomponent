package nl.rijksoverheid.moz.nmc.config;

import io.quarkus.arc.ClientProxy;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.ProcessingHandler;

/**
 * Maakt bij het opstarten de {@link ProcessingHandler} van het Logboek Dataverwerkingen aan. In die bean controleert
 * de wrapper zijn configuratie en maakt hij de tabel van het logboek aan. Quarkus maakt hem anders pas bij de eerste
 * verwerking met {@code @Logboek} aan: met een ontbrekende waarde of een onbereikbaar logboek start de applicatie dan
 * gewoon en is ze ready, terwijl elke verwerking een 500 geeft. Nu start ze niet. Staat het logboek uit, dan bouwt de
 * wrapper alleen een exporter die niets wegschrijft.
 */
@Startup
@ApplicationScoped
public class LogboekOpstart {

    public LogboekOpstart(ProcessingHandler processingHandler) {
        // Wat geïnjecteerd wordt is een proxy; pas het uitpakken maakt de bean zelf aan.
        ClientProxy.unwrap(processingHandler);
    }
}
