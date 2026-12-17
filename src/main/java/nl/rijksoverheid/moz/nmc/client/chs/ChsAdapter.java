package nl.rijksoverheid.moz.nmc.client.chs;

import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import nl.rijksoverheid.moz.nmc.client.chs.generated.api.ContactherstellenApi;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * De adapter naar de Contactherstelservice (CHS): start contactherstel en geeft het antwoord van de CHS
 * terug zoals het binnenkomt.
 * <p>
 * Alleen een 404 gaat over de ontvanger (de CHS vond geen profiel) en wordt een
 * {@link ChsProfielNietGevondenException}. Elke andere foutstatus en een verbindingsfout worden een
 * {@link ChsException}: een 400 of 401 ligt aan het verzoek of het token van het NMC, een 5xx aan de CHS.
 */
@ApplicationScoped
public class ChsAdapter {

    private final ContactherstellenApi chsApi;

    public ChsAdapter(@RestClient ContactherstellenApi chsApi) {
        this.chsApi = chsApi;
    }

    public StartContactherstelResponse start(StartContactherstelRequest verzoek) {
        try {
            return chsApi.contactherstelStarten(verzoek);
        } catch (WebApplicationException e) {
            int status = e.getResponse().getStatus();

            if (status == 404) {
                throw new ChsProfielNietGevondenException();
            }

            Log.errorf("CHS gaf status %d terug bij het starten van contactherstel", status);
            throw new ChsException("De CHS gaf status " + status + " terug", e);
        } catch (ProcessingException e) {
            // Verbindingsfout of time-out: een storing, geen uitkomst over de ontvanger.
            Log.error("CHS niet bereikbaar", e);
            throw new ChsException("De CHS was niet bereikbaar", e);
        }
    }
}
