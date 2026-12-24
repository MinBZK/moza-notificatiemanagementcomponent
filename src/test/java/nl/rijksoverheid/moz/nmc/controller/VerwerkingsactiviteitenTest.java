package nl.rijksoverheid.moz.nmc.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import jakarta.ws.rs.HttpMethod;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.Logboek;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Bewaakt dat elke operatie uit een contract een {@code @Logboek} heeft met de juiste verwerkingsactiviteit, of
 * hieronder met reden is uitgezonderd. Leest de annotaties zelf: het logboek staat in de meeste tests uit, dus een
 * aanroep laat de waarde niet zien.
 */
@Tag("unit")
class VerwerkingsactiviteitenTest {

    private static final Path BRONNEN = Path.of("src/main/java");
    private static final String NAMESPACE = "urn:nld:oin:00000001822477348000:systeem:nmc:verwerkingsactiviteit:";

    private static final Map<String, String> ZONDER_LOGBOEK =
            Map.of("SleutelsController.sleutelsOpvragen", "de JWKS bevat alleen publieke sleutels");

    @Test
    void elkeOperatie_heeftLogboekOfIsUitgezonderd() throws Exception {
        List<String> zonderLogboek = operaties().stream()
                .filter(operatie -> operatie.getAnnotation(Logboek.class) == null)
                .map(operatie -> operatie.getDeclaringClass().getSimpleName() + "." + operatie.getName())
                .toList();

        assertEquals(
                new TreeSet<>(ZONDER_LOGBOEK.keySet()),
                new TreeSet<>(zonderLogboek),
                "Geef elke operatie @Logboek, of zet haar hier met de reden; haal een vervallen uitzondering weg");
    }

    @Test
    void logboekAnnotaties_elkeOperatie_verwijstNaarHaarVerwerkingsactiviteit() throws Exception {
        Map<String, String> verwacht = new TreeMap<>(Map.of(
                "notificatieAannemen", NAMESPACE + "notificatie-versturen",
                "decentraleNotificatieAannemen", NAMESPACE + "notificatie-versturen",
                "afleverstatusOntvangen", NAMESPACE + "afleverstatus-terugkoppelen",
                "eventsLezen", NAMESPACE + "afleverstatus-terugkoppelen",
                "eventsBevestigen", NAMESPACE + "afleverstatus-terugkoppelen",
                "contactherstelStarten", NAMESPACE + "contactherstel",
                "contactherstelOpvragen", NAMESPACE + "contactherstel",
                "contactherstelBijwerken", NAMESPACE + "contactherstel",
                "terugmeldingOntvangen", NAMESPACE + "contactherstel"));

        Map<String, String> gevonden = new TreeMap<>();

        for (Method operatie : operaties()) {
            Logboek logboek = operatie.getAnnotation(Logboek.class);

            if (logboek != null) {
                String eerdere = gevonden.put(logboek.name(), logboek.processingActivityId());
                assertNull(eerdere, "twee operaties heten " + logboek.name());
            }
        }

        assertEquals(verwacht, gevonden);
    }

    // De methodes waarmee een klasse een operatie uit een gegenereerde *Api-interface implementeert.
    private static List<Method> operaties() throws IOException, ReflectiveOperationException {
        List<Method> resultaat = new ArrayList<>();

        for (Class<?> klasse : eigenKlassen()) {
            for (Class<?> contract : klasse.getInterfaces()) {
                if (!contract.getSimpleName().endsWith("Api")) {
                    continue;
                }

                for (Method operatie : contract.getMethods()) {
                    if (isOperatie(operatie)) {
                        resultaat.add(klasse.getMethod(operatie.getName(), operatie.getParameterTypes()));
                    }
                }
            }
        }

        assertFalse(resultaat.isEmpty(), "geen operaties gevonden onder " + BRONNEN);

        return resultaat;
    }

    private static boolean isOperatie(Method methode) {
        return Arrays.stream(methode.getAnnotations())
                .anyMatch(annotatie -> annotatie.annotationType().isAnnotationPresent(HttpMethod.class));
    }

    private static List<Class<?>> eigenKlassen() throws IOException, ClassNotFoundException {
        List<Path> bestanden;

        try (Stream<Path> bronnen = Files.walk(BRONNEN)) {
            bestanden = bronnen.filter(pad -> pad.toString().endsWith(".java")).toList();
        }

        List<Class<?>> klassen = new ArrayList<>();

        for (Path bestand : bestanden) {
            String naam = BRONNEN.relativize(bestand).toString().replace(".java", "");
            klassen.add(Class.forName(
                    naam.replace('\\', '.').replace('/', '.'),
                    false,
                    VerwerkingsactiviteitenTest.class.getClassLoader()));
        }

        return klassen;
    }
}
