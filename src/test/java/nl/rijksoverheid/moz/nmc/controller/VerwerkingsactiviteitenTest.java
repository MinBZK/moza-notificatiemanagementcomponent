package nl.rijksoverheid.moz.nmc.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.Logboek;
import nl.rijksoverheid.moz.nmc.notifynlcallback.controller.NotifyNLCallbackController;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class VerwerkingsactiviteitenTest {

    private static final String NAMESPACE = "urn:nl:moz:nmc:verwerkingsactiviteit:";

    // Leest de annotaties zelf: het logboek staat in tests uit, dus een aanroep laat de waarde niet zien.
    @Test
    void logboekAnnotaties_elkeOperatie_verwijstNaarHaarVerwerkingsactiviteit() {
        Map<String, String> verwacht = new TreeMap<>(Map.of(
                "notificatieAannemen", NAMESPACE + "notificatie-versturen",
                "decentraleNotificatieAannemen", NAMESPACE + "notificatie-versturen",
                "afleverstatusOntvangen", NAMESPACE + "afleverstatus-terugkoppelen",
                "eventsLezen", NAMESPACE + "afleverstatus-terugkoppelen",
                "eventsBevestigen", NAMESPACE + "afleverstatus-terugkoppelen",
                "contactherstelStarten", NAMESPACE + "contactherstel",
                "contactherstelOpvragen", NAMESPACE + "contactherstel",
                "contactherstelBijwerken", NAMESPACE + "contactherstel"));

        Map<String, String> gevonden = new TreeMap<>();
        Stream.of(
                        CentraleNotificatieController.class,
                        DecentraleNotificatieController.class,
                        EventfeedController.class,
                        ContactherstelController.class,
                        NotifyNLCallbackController.class)
                .flatMap(controller -> Arrays.stream(controller.getDeclaredMethods()))
                .map(methode -> methode.getAnnotation(Logboek.class))
                .filter(logboek -> logboek != null)
                .forEach(logboek -> gevonden.put(logboek.name(), logboek.processingActivityId()));

        assertEquals(verwacht, gevonden);
    }
}
