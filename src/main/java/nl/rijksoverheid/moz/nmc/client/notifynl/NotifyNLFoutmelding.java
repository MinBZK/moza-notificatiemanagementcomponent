package nl.rijksoverheid.moz.nmc.client.notifynl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;

/**
 * Vat een foutrespons van NotifyNL samen voor de log. Uit het foutformaat van NotifyNL
 * ({@code {"errors":[{"error":..., "message":...}]}}) komen alleen {@code error} en {@code message}; die
 * noemen het veld, niet de waarde. Van een andere body, bijvoorbeeld van een gateway ervoor, gaat alleen
 * een korte platte-tekstmelding mee; anders alleen het type, de omvang en de {@code Server}-header.
 */
final class NotifyNLFoutmelding {

    static final int MAX_LENGTE = 200;
    private static final int MAX_FOUTEN = 5;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private NotifyNLFoutmelding() {}

    /** Beschrijft de foutrespons met een body die de aanroeper al met {@link #body(Response)} gelezen heeft. */
    static String beschrijf(Response response, String body) {
        List<String> fouten = notifyFouten(body);

        if (!fouten.isEmpty()) {
            return String.join("; ", fouten);
        }

        // Een korte platte-tekstmelding van een gateway vóór NotifyNL gaat mee; nog te besluiten of dat zo blijft.
        String type = response.getHeaderString(HttpHeaders.CONTENT_TYPE);

        if (body != null && body.length() <= 100 && type != null && type.startsWith("text/plain")) {
            return "melding van een tussenliggende server: \"" + schoon(body) + "\"";
        }

        return "geen foutformaat van NotifyNL (type " + response.getHeaderString(HttpHeaders.CONTENT_TYPE)
                + ", " + (body == null ? 0 : body.length()) + " tekens, server "
                + response.getHeaderString("Server") + ")";
    }

    /** Of de body het foutformaat van NotifyNL heeft; zo niet, dan komt ze van een server ervoor. */
    static boolean heeftFoutformaat(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }

        try {
            for (JsonNode fout : OBJECT_MAPPER.readTree(body).path("errors")) {
                if (fout.path("error").isTextual() && fout.path("message").isTextual()) {
                    return true;
                }
            }

            return false;
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    private static List<String> notifyFouten(String body) {
        List<String> fouten = new ArrayList<>();

        if (body == null || body.isBlank()) {
            return fouten;
        }

        try {
            for (JsonNode fout : OBJECT_MAPPER.readTree(body).path("errors")) {
                if (fouten.size() == MAX_FOUTEN) {
                    break;
                }

                fouten.add(schoon(fout.path("error").asText()) + ": "
                        + schoon(fout.path("message").asText()));
            }
        } catch (JsonProcessingException e) {
            fouten.clear();
        }

        return fouten;
    }

    // Een respons kan maar één keer gelezen worden; wie body en beschrijving allebei nodig heeft, leest hier.
    static String body(Response response) {
        try {
            return response.readEntity(String.class);
        } catch (RuntimeException e) {
            return response.getEntity() instanceof String tekst ? tekst : null;
        }
    }

    // Geen regeleinden of stuurtekens in de log, en een begrensde lengte.
    private static String schoon(String tekst) {
        String zonderStuurtekens = tekst.replaceAll("\\p{Cntrl}", " ");

        return zonderStuurtekens.length() > MAX_LENGTE
                ? zonderStuurtekens.substring(0, MAX_LENGTE) + "…"
                : zonderStuurtekens;
    }
}
