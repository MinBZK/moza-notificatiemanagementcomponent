package nl.rijksoverheid.moz.nmc.helper;

import io.quarkiverse.httpproblem.HttpProblem;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import java.net.URI;

public final class Problems {

    /** Probleemtype van een vervallen feedcursor (410); staat ook in openapi.yaml. */
    public static final URI TYPE_CURSOR_VERVALLEN =
            URI.create("https://mijnoverheidzakelijk.nl/nmc/problemen/cursor-vervallen");

    /** Probleemtype van een overschreden aanroeplimiet op de feed (429); staat ook in openapi.yaml. */
    public static final URI TYPE_AANROEPLIMIET_OVERSCHREDEN =
            URI.create("https://mijnoverheidzakelijk.nl/nmc/problemen/aanroeplimiet-overschreden");

    /** Probleemtype van een overschreden quotum bij de aanname (429); staat ook in openapi.yaml. */
    public static final URI TYPE_QUOTUM_OVERSCHREDEN =
            URI.create("https://mijnoverheidzakelijk.nl/nmc/problemen/quotum-overschreden");

    /** Probleemtype van een al gebruikte referentieId bij de aanname (409); staat ook in openapi.yaml. */
    public static final URI TYPE_REFERENTIE_ID_BESTAAT_AL =
            URI.create("https://mijnoverheidzakelijk.nl/nmc/problemen/referentie-id-bestaat-al");

    private Problems() {}

    public static HttpProblem unauthorized(String title, String detail) {
        return HttpProblem.builder()
                .withStatus(Response.Status.UNAUTHORIZED)
                .withTitle(title)
                .withDetail(detail)
                .withHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .build();
    }

    public static HttpProblem forbidden(String title, String detail) {
        return HttpProblem.builder()
                .withStatus(Response.Status.FORBIDDEN)
                .withTitle(title)
                .withDetail(detail)
                .build();
    }

    public static HttpProblem badRequest(String title, String detail) {
        return HttpProblem.builder()
                .withStatus(Response.Status.BAD_REQUEST)
                .withTitle(title)
                .withDetail(detail)
                .build();
    }

    public static HttpProblem gone(URI type, String title, String detail) {
        return HttpProblem.builder()
                .withType(type)
                .withStatus(Response.Status.GONE)
                .withTitle(title)
                .withDetail(detail)
                .build();
    }

    public static HttpProblem tooManyRequests(URI type, String title, String detail, int retryAfterSeconden) {
        return HttpProblem.builder()
                .withType(type)
                .withStatus(Response.Status.TOO_MANY_REQUESTS)
                .withTitle(title)
                .withDetail(detail)
                .withHeader(HttpHeaders.RETRY_AFTER, retryAfterSeconden)
                .build();
    }

    /** 429 met een eigen probleemtype, zodat een Dienstverlener het quotum van andere fouten onderscheidt. */
    public static HttpProblem quotumOverschreden(String detail) {
        return HttpProblem.builder()
                .withType(TYPE_QUOTUM_OVERSCHREDEN)
                .withStatus(Response.Status.TOO_MANY_REQUESTS)
                .withTitle("Quotum overschreden")
                .withDetail(detail)
                .build();
    }

    /** 409 met een eigen probleemtype, zodat een Dienstverlener een herhaalde referentieId herkent. */
    public static HttpProblem referentieIdBestaatAl(String detail) {
        return HttpProblem.builder()
                .withType(TYPE_REFERENTIE_ID_BESTAAT_AL)
                .withStatus(Response.Status.CONFLICT)
                .withTitle("ReferentieId bestaat al")
                .withDetail(detail)
                .build();
    }

    public static HttpProblem notImplemented(String title, String detail) {
        return HttpProblem.builder()
                .withStatus(Response.Status.NOT_IMPLEMENTED)
                .withTitle(title)
                .withDetail(detail)
                .build();
    }

    public static HttpProblem serverError(String title, String detail) {
        return HttpProblem.builder()
                .withStatus(Response.Status.INTERNAL_SERVER_ERROR)
                .withTitle(title)
                .withDetail(detail)
                .build();
    }

    public static HttpProblem serviceUnavailable(String title, String detail) {
        return HttpProblem.builder()
                .withStatus(Response.Status.SERVICE_UNAVAILABLE)
                .withTitle(title)
                .withDetail(detail)
                .build();
    }
}
