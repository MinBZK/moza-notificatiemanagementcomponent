package nl.rijksoverheid.moz.nmc.client.chs;

import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import nl.rijksoverheid.moz.nmc.client.chs.generated.api.ContactherstellenApi;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * De adapter naar de Contactherstelservice (CHS): start contactherstel en geeft het antwoord van de CHS
 * terug zoals het binnenkomt.
 * <p>
 * Alleen een 404 met een problem+json-body gaat over de ontvanger (de CHS vond geen profiel) en wordt
 * een {@link ChsProfielNietGevondenException}. Al het andere wordt een {@link ChsException}: een 404
 * zonder zo'n body komt van een verkeerd adres of een proxy, een 400 of 401 ligt aan het verzoek of het
 * token van de NMC, een 5xx aan de CHS. Dat geldt ook voor een verbindingsfout en voor een antwoord
 * zonder {@code contactherstelId}, waarmee de dienstverlener het contactherstel niet kan volgen.
 */
@ApplicationScoped
public class ChsAdapter {

    private static final MediaType PROBLEEM = new MediaType("application", "problem+json");

    private final ContactherstellenApi chsApi;

    public ChsAdapter(@RestClient ContactherstellenApi chsApi) {
        this.chsApi = chsApi;
    }

    public StartContactherstelResponse start(StartContactherstelRequest verzoek) {
        StartContactherstelResponse antwoord;

        try {
            antwoord = chsApi.contactherstelStarten(verzoek);
        } catch (WebApplicationException e) {
            Response response = e.getResponse();
            int status = response.getStatus();

            if (status == 404 && PROBLEEM.isCompatible(response.getMediaType())) {
                Log.info("CHS vond geen profiel bij het starten van contactherstel");
                throw new ChsProfielNietGevondenException();
            }

            Log.errorf("CHS gaf status %d terug bij het starten van contactherstel", status);
            throw new ChsException("De CHS gaf status " + status + " terug", e);
        } catch (ProcessingException e) {
            // Verbindingsfout of time-out: een storing, geen uitkomst over de ontvanger.
            Log.error("CHS niet bereikbaar", e);
            throw new ChsException("De CHS was niet bereikbaar", e);
        }

        if (antwoord == null || antwoord.getContactherstelId() == null) {
            Log.error("CHS gaf bij het starten van contactherstel een antwoord zonder contactherstelId terug");
            throw new ChsException("De CHS gaf een antwoord zonder contactherstelId terug");
        }

        return antwoord;
    }
}
