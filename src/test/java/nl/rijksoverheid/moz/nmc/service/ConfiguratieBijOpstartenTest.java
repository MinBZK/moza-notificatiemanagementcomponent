package nl.rijksoverheid.moz.nmc.service;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.runtime.Startup;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.scheduler.runtime.SimpleScheduler;
import jakarta.annotation.Priority;
import java.util.Arrays;
import nl.rijksoverheid.moz.nmc.config.ConfigValidatie;
import nl.rijksoverheid.moz.nmc.service.aanname.AannameService;
import nl.rijksoverheid.moz.nmc.service.feed.Cursorondertekening;
import nl.rijksoverheid.moz.nmc.service.onderhoud.EventlogPartitiebeheer;
import nl.rijksoverheid.moz.nmc.service.sleutel.KekOpstartcontrole;
import nl.rijksoverheid.moz.nmc.service.toegang.AanroeperDvProvider;
import nl.rijksoverheid.moz.nmc.service.verzending.NotifyNLNavraagmomenten;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

// Deze beans controleren hun configuratie bij het aanmaken; zonder @Startup gebeurt dat pas bij het
// eerste gebruik, terwijl de applicatie al gereed meldt.
@Tag("unit")
class ConfiguratieBijOpstartenTest {

    @ParameterizedTest
    @ValueSource(
            classes = {
                AannameService.class,
                NotifyNLNavraagmomenten.class,
                Verzendbeleid.class,
                EventlogPartitiebeheer.class,
                ConfigValidatie.class,
                AanroeperDvProvider.class,
                Cursorondertekening.class,
                KekOpstartcontrole.class
            })
    void beanMetConfiguratiecontrole_wordtBijHetOpstartenGemaakt(Class<?> bean) {
        assertTrue(bean.isAnnotationPresent(Startup.class), bean.getSimpleName() + " mist @Startup");
    }

    // Leest de prioriteit van de scheduler uit Quarkus zelf, zodat de test ook faalt als Quarkus die verschuift.
    @Test
    void kekOpstartcontrole_draaitVoorDeScheduler() throws NoSuchMethodException {
        Priority scheduler = Arrays.stream(SimpleScheduler.class.getDeclaredMethod("start", StartupEvent.class)
                        .getParameterAnnotations()[0])
                .filter(Priority.class::isInstance)
                .map(Priority.class::cast)
                .findFirst()
                .orElseThrow();

        int kekOpstartcontrole =
                KekOpstartcontrole.class.getAnnotation(Startup.class).value();

        assertTrue(
                kekOpstartcontrole < scheduler.value(),
                "KekOpstartcontrole (" + kekOpstartcontrole + ") start niet vóór de scheduler (" + scheduler.value()
                        + ")");
    }
}
