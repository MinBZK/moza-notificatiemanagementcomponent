package nl.rijksoverheid.moz.nmc.service.sleutel;

import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;

/**
 * Service die de ontvangers van notificaties opzoekt, als betrokkenen voor het logboek. Elke ontvanger komt
 * één keer terug, ook als meerdere notificaties aan hem gericht zijn. Een notificatie waarvan de sleutel
 * gewist is, de rij defect is of die intussen verwijderd is, levert geen ontvanger; het resultaat meldt dat.
 * Kent deze pod de KEK-versie van een notificatie niet, dan stopt het opzoeken: een herhaling kan dan wel
 * alle ontvangers geven.
 */
@ApplicationScoped
public class Ontvangers {

    private final NotificatieRepository notificatieRepository;
    private final Sleutelbeheer sleutelbeheer;

    public Ontvangers(NotificatieRepository notificatieRepository, Sleutelbeheer sleutelbeheer) {
        this.notificatieRepository = notificatieRepository;
        this.sleutelbeheer = sleutelbeheer;
    }

    /**
     * @param ontvangers   de ontvangers die te ontsleutelen waren, elk één keer
     * @param onbekend     of van minstens één notificatie de ontvanger blijvend niet te achterhalen is
     * @param kekOntbreekt of het opzoeken is gestopt doordat deze pod een KEK-versie niet kent; de andere
     *                     twee zijn dan leeg en false
     */
    public record Resultaat(Set<Ontvanger> ontvangers, boolean onbekend, boolean kekOntbreekt) {}

    /** De ontvangers van de notificaties met deze id's; een id zonder rij telt als onbekend. */
    @Transactional
    public Resultaat van(Collection<UUID> notificatieIds) {
        Set<UUID> ids = new LinkedHashSet<>(notificatieIds);

        if (ids.isEmpty()) {
            return new Resultaat(Set.of(), false, false);
        }

        Map<UUID, Notificatie> gevonden = notificatieRepository.metIds(ids).stream()
                .collect(Collectors.toMap(Notificatie::getId, Function.identity()));
        Map<UUID, Notificatie> notificaties = new LinkedHashMap<>();
        ids.forEach(id -> notificaties.put(id, gevonden.get(id)));

        return ontsleutel(notificaties);
    }

    /** De ontvanger van een notificatie die de aanroeper al heeft geladen. */
    public Resultaat van(Notificatie notificatie) {
        return ontsleutel(Map.of(notificatie.getId(), notificatie));
    }

    private Resultaat ontsleutel(Map<UUID, Notificatie> notificaties) {
        Set<Ontvanger> ontvangers = new LinkedHashSet<>();
        boolean onbekend = false;

        for (Map.Entry<UUID, Notificatie> entry : notificaties.entrySet()) {
            UUID id = entry.getKey();
            Notificatie notificatie = entry.getValue();

            if (notificatie == null) {
                onbekend = true;
                continue;
            }

            try {
                ontvangers.add(sleutelbeheer.ontsleutelOntvanger(id, notificatie.getVersleuteldeGegevens()));
            } catch (KekOntbreektException e) {
                // Tijdens een uitrol kent een oude pod de nieuwe KEK-versie nog niet.
                Log.errorf("%s; ontvanger van notificatie %s is nu niet te ontsleutelen", e.getMessage(), id);

                return new Resultaat(Set.of(), false, true);
            } catch (SleutelGewistException e) {
                Log.debugf("Sleutel van notificatie %s is gewist; geen ontvanger", id);
                onbekend = true;
            } catch (OntsleutelenMisluktException e) {
                // Een defect van deze rij: herhalen helpt niet.
                Log.errorf("%s; ontvanger van notificatie %s is niet te ontsleutelen", e.getMessage(), id);
                onbekend = true;
            }
        }

        return new Resultaat(ontvangers, onbekend, false);
    }
}
