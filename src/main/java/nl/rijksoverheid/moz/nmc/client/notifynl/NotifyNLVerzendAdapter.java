package nl.rijksoverheid.moz.nmc.client.notifynl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.logging.Log;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.concurrent.CompletionException;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.GetMessageDataApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.api.SendAMessageApi;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.GetMultipleMessagesResponse;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.GetOneMessageResponse;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailRequest;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailRequestPersonalisation;
import nl.rijksoverheid.moz.nmc.client.notifynl.generated.model.SendEmailResponse;
import nl.rijksoverheid.moz.nmc.config.NotifyClientConfig;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * De adapter naar NotifyNL: verstuurt een e-mail, zoekt een eerdere verzending op de eigen referentie
 * en vraagt een afleverstatus op. Elke aanroep krijgt een vers JWT: de adapter bouwt het met
 * {@link NotifyNLJwtFactory} en zet het in {@link NotifyNLAuthorizationHolder}, waarna
 * {@link NotifyNLCredentialsProvider} het als bearer token meegeeft.
 * <p>
 * Een aanroep duurt in totaal ten hoogste de connect- plus de read-time-out van de client; daarna
 * geldt NotifyNL als niet bereikbaar.
 */
@ApplicationScoped
public class NotifyNLVerzendAdapter {

    private static final String BEARER_PREFIX = "Bearer ";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final SendAMessageApi sendAMessageApi;
    private final GetMessageDataApi getMessageDataApi;
    private final NotifyNLJwtFactory notifyNLJwtFactory;
    private final NotifyNLAuthorizationHolder notifyNLAuthorizationHolder;
    private final String notifyApiKey;
    private final Duration grens;

    public NotifyNLVerzendAdapter(
            @RestClient SendAMessageApi sendAMessageApi,
            @RestClient GetMessageDataApi getMessageDataApi,
            NotifyNLJwtFactory notifyNLJwtFactory,
            NotifyNLAuthorizationHolder notifyNLAuthorizationHolder,
            @ConfigProperty(name = "notify.api-key") Optional<String> notifyApiKey,
            NotifyClientConfig notifyClient) {
        this.sendAMessageApi = sendAMessageApi;
        this.getMessageDataApi = getMessageDataApi;
        this.notifyNLJwtFactory = notifyNLJwtFactory;
        this.notifyNLAuthorizationHolder = notifyNLAuthorizationHolder;
        this.notifyApiKey = notifyApiKey
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> new IllegalStateException("notify.api-key is niet geconfigureerd"));
        // Dezelfde som die ConfigValidatie bij het opstarten tegen de lease toetst.
        this.grens = Duration.ofMillis(notifyClient.connectTimeout()).plusMillis(notifyClient.readTimeout());
    }

    public UUID verstuurEmail(
            @NotNull String emailAdres, @NotNull String templateId, Map<String, String> berichtgegevens)
            throws NotifyNLConfiguratieException, NotifyNLVerzendException {
        return verstuurEmail(emailAdres, templateId, berichtgegevens, null);
    }

    /**
     * @param emailAdres      het e-mailadres van de ontvanger
     * @param templateId      het id van het NotifyNL-template
     * @param berichtgegevens de variabelen voor het template, op naam
     * @param reference       eigen referentie die NotifyNL in de receipts terugstuurt en waarop te zoeken
     *                        is; het NMC geeft het poging-id mee
     * @return het id dat NotifyNL aan de verzending geeft
     */
    public UUID verstuurEmail(
            @NotNull String emailAdres,
            @NotNull String templateId,
            Map<String, String> berichtgegevens,
            String reference)
            throws NotifyNLConfiguratieException, NotifyNLVerzendException {
        autoriseer();
        SendEmailRequest notifyRequest =
                bouwVerzoek(emailAdres, templateId, berichtgegevens).reference(reference);
        SendEmailResponse notifyResponse = verstuur(notifyRequest);
        return extraheerNotificatieId(notifyResponse);
    }

    /**
     * Zoekt een eerdere verzending op de eigen referentie, voor een herclaim na een verlopen lease: is
     * de e-mail al aangeboden, dan hoeft dat niet nog eens.
     *
     * @return het NotifyNL-id van de gevonden verzending
     */
    public Optional<UUID> zoekOpReference(@NotNull String reference)
            throws NotifyNLConfiguratieException, NotifyNLVerzendException {
        autoriseer();

        try {
            GetMultipleMessagesResponse antwoord =
                    wacht(getMessageDataApi.getMultipleMessagesStatus(null, null, reference, null, null));

            return antwoord == null || antwoord.getNotifications() == null
                    ? Optional.empty()
                    : antwoord.getNotifications().stream()
                            .filter(n -> reference.equals(n.getReference()) && n.getId() != null)
                            .map(n -> UUID.fromString(n.getId()))
                            .findFirst();
        } catch (WebApplicationException e) {
            throw foutstatus(
                    "NotifyNL gaf status " + e.getResponse().getStatus() + " terug bij het zoeken op referentie",
                    e,
                    NotifyNLFoutmelding.body(e.getResponse()));
        } catch (ProcessingException e) {
            throw NotifyNLVerzendException.systeemfout("NotifyNL was niet bereikbaar bij het zoeken op referentie", e);
        } catch (IllegalArgumentException e) {
            throw NotifyNLVerzendException.onbruikbaarAntwoord(
                    "NotifyNL gaf een ongeldig notificatie-ID terug bij het zoeken op referentie", e);
        }
    }

    /**
     * Vraagt de afleverstatus van een verzending op, voor de navraag als de receipt uitblijft.
     *
     * @return leeg als NotifyNL de verzending niet (meer) kent: een 404 in het foutformaat van NotifyNL
     */
    public Optional<NotifyNLAfleverstatus> vraagStatusOp(@NotNull UUID notifyId)
            throws NotifyNLConfiguratieException, NotifyNLVerzendException {
        autoriseer();

        try {
            GetOneMessageResponse antwoord = wacht(getMessageDataApi.getMessageData(notifyId.toString()));

            if (antwoord == null || antwoord.getStatus() == null) {
                throw NotifyNLVerzendException.onbruikbaarAntwoord(
                        "NotifyNL gaf geen status terug voor " + notifyId, null);
            }

            return Optional.of(new NotifyNLAfleverstatus(
                    antwoord.getStatus(),
                    tijdstip(antwoord.getCompletedAt(), antwoord.getSentAt(), antwoord.getCreatedAt())));
        } catch (WebApplicationException e) {
            String body = NotifyNLFoutmelding.body(e.getResponse());

            // Een 404 van een gateway ervoor zegt niets over de verzending.
            if (e.getResponse().getStatus() == 404 && NotifyNLFoutmelding.heeftFoutformaat(body)) {
                return Optional.empty();
            }

            throw foutstatus("NotifyNL gaf status " + e.getResponse().getStatus() + " terug bij de navraag", e, body);
        } catch (ProcessingException e) {
            throw NotifyNLVerzendException.systeemfout("NotifyNL was niet bereikbaar bij de navraag", e);
        }
    }

    /**
     * Wacht op het antwoord van NotifyNL, ten hoogste de connect- plus de read-time-out. De read-time-out
     * van de client geldt tussen twee stukken antwoord en begrenst ook het wachten op een verbinding; een
     * NotifyNL die zijn antwoord rekt houdt de aanroep anders langer open dan de lease van de taak.
     * <p>
     * De client levert een fout zonder antwoord (geen verbinding, time-out, een antwoord van het
     * verkeerde type) kaal af, zonder ProcessingException eromheen; hier krijgt hij die terug, zodat hij
     * als storing telt.
     */
    private <T> T wacht(Uni<T> aanroep) {
        try {
            return aanroep.ifNoItem()
                    .after(grens)
                    .failWith(() -> new ProcessingException("NotifyNL antwoordde niet binnen " + grens))
                    .onFailure(
                            fout -> !(fout instanceof WebApplicationException || fout instanceof ProcessingException))
                    .transform(ProcessingException::new)
                    .await()
                    .indefinitely();
        } catch (CompletionException e) {
            // Alleen een onderbroken wachtende thread komt hier nog uit; Mutiny heeft de onderbreking dan
            // al teruggezet op de thread.
            throw new ProcessingException(e.getCause());
        }
    }

    // Het eerste bruikbare tijdstip; een onleesbaar tijdstip telt als afwezig.
    private static OffsetDateTime tijdstip(String... tijdstippen) {
        for (String tijdstip : tijdstippen) {
            if (tijdstip == null || tijdstip.isBlank()) {
                continue;
            }

            try {
                return OffsetDateTime.parse(tijdstip);
            } catch (DateTimeParseException e) {
                Log.debugf("Onleesbaar tijdstip '%s' van NotifyNL genegeerd", tijdstip);
            }
        }

        return null;
    }

    private void autoriseer() throws NotifyNLConfiguratieException {
        try {
            String authorization = notifyNLJwtFactory.authorizationHeader(notifyApiKey);
            notifyNLAuthorizationHolder.setBearerToken(authorization.substring(BEARER_PREFIX.length()));
        } catch (IllegalArgumentException e) {
            Log.error("Ongeldige NotifyNL API-key geconfigureerd", e);
            throw new NotifyNLConfiguratieException("Ongeldige NotifyNL API-key geconfigureerd", e);
        }
    }

    private SendEmailRequest bouwVerzoek(String emailAdres, String templateId, Map<String, String> berichtgegevens) {
        SendEmailRequestPersonalisation personalisation = new SendEmailRequestPersonalisation();
        if (berichtgegevens != null) {
            personalisation.putAll(berichtgegevens);
        }

        return new SendEmailRequest()
                .emailAddress(emailAdres)
                .templateId(templateId)
                .personalisation(personalisation);
    }

    private SendEmailResponse verstuur(SendEmailRequest notifyRequest) throws NotifyNLVerzendException {
        try {
            return wacht(sendAMessageApi.sendEmail(notifyRequest));
        } catch (WebApplicationException e) {
            Response response = e.getResponse();
            String body = NotifyNLFoutmelding.body(response);
            String melding = "NotifyNL gaf status " + response.getStatus() + " terug: "
                    + NotifyNLFoutmelding.beschrijf(response, body);

            if (isAdresAfwijzing(response.getStatus(), body)) {
                throw NotifyNLVerzendException.adresAfgewezen(melding, e);
            }

            if (heeftFout(response.getStatus(), body, NotifyNLVerzendAdapter::isNotificatieAfwijzing)) {
                throw NotifyNLVerzendException.notificatieAfgewezen(melding, e);
            }

            throw foutstatus(melding, e, body);
        } catch (ProcessingException e) {
            // Verbindingsfout of time-out: geen antwoord, dus ook geen status.
            throw NotifyNLVerzendException.systeemfout("NotifyNL was niet bereikbaar", e);
        }
    }

    /**
     * Deelt een foutstatus in als afwijzing van het verzoek of als systeemfout. Alleen een 4xx in het
     * foutformaat van NotifyNL gaat over het verzoek. Een gateway ervoor kan elk verzoek met een 4xx weigeren;
     * dat mag geen notificatie op een eindstatus zetten.
     */
    private static NotifyNLVerzendException foutstatus(String melding, WebApplicationException fout, String body) {
        int status = fout.getResponse().getStatus();
        boolean overHetVerzoek = status / 100 == 4
                && status != 401
                && status != 403
                && status != 429
                && NotifyNLFoutmelding.heeftFoutformaat(body);

        return overHetVerzoek
                ? NotifyNLVerzendException.afgewezen(melding, fout)
                : NotifyNLVerzendException.systeemfout(melding, fout);
    }

    /**
     * Of NotifyNL het e-mailadres afwijst. Het geeft een 400 voor meer dan het adres (onbekend template,
     * ontbrekende personalisation, een ontvanger buiten de team-key); alleen een {@code ValidationError} op
     * {@code email_address} gaat over het adres.
     */
    static boolean isAdresAfwijzing(Response response) {
        return isAdresAfwijzing(response.getStatus(), NotifyNLFoutmelding.body(response));
    }

    private static boolean isAdresAfwijzing(int status, String body) {
        return heeftFout(
                status,
                body,
                (soort, melding) -> "ValidationError".equals(soort) && melding.startsWith("email_address"));
    }

    /**
     * Of NotifyNL de gegevens van de notificatie afwijst. Het geeft geen foutcode, alleen een tekst. Hier staan
     * alleen teksten die zeker over die gegevens gaan: daarop eindigt de notificatie, en dat is niet terug te
     * draaien.
     */
    private static boolean isNotificatieAfwijzing(String soort, String melding) {
        return melding.startsWith("Missing personalisation")
                || melding.startsWith("Your message is too long")
                || melding.startsWith("Emails cannot be longer than")
                || melding.startsWith("Your message is empty");
    }

    /** Of een 400 een fout bevat waarvan de soort en de melding aan {@code voorwaarde} voldoen. */
    private static boolean heeftFout(int status, String body, BiPredicate<String, String> voorwaarde) {
        if (status != 400 || body == null) {
            return false;
        }

        try {
            for (JsonNode fout : OBJECT_MAPPER.readTree(body).path("errors")) {
                if (voorwaarde.test(
                        fout.path("error").asText(), fout.path("message").asText())) {
                    return true;
                }
            }

            return false;
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    private UUID extraheerNotificatieId(SendEmailResponse notifyResponse) throws NotifyNLVerzendException {
        if (notifyResponse == null || notifyResponse.getId() == null) {
            throw NotifyNLVerzendException.onbruikbaarAntwoord(
                    "NotifyNL gaf geen notificatie-ID terug in de respons", null);
        }

        try {
            return UUID.fromString(notifyResponse.getId());
        } catch (IllegalArgumentException e) {
            throw NotifyNLVerzendException.onbruikbaarAntwoord(
                    "NotifyNL gaf een ongeldig notificatie-ID terug in de respons", e);
        }
    }
}
