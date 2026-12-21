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
 * {@link nl.rijksoverheid.moz.nmc.client.ClientCredentialsProvider} het als bearer token meegeeft.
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
            throw new NotifyNLVerzendException(
                    "NotifyNL gaf status " + e.getResponse().getStatus() + " terug bij het zoeken op referentie", e);
        } catch (ProcessingException e) {
            throw new NotifyNLVerzendException("NotifyNL was niet bereikbaar bij het zoeken op referentie", e);
        } catch (IllegalArgumentException e) {
            throw NotifyNLVerzendException.onbruikbaarAntwoord(
                    "NotifyNL gaf een ongeldig notificatie-ID terug bij het zoeken op referentie", e);
        }
    }

    /**
     * Vraagt de afleverstatus van een verzending op, voor de navraag als de receipt uitblijft.
     *
     * @return leeg als NotifyNL de verzending niet (meer) kent (404)
     */
    public Optional<NotifyNLAfleverstatus> vraagStatusOp(@NotNull UUID notifyId)
            throws NotifyNLConfiguratieException, NotifyNLVerzendException {
        autoriseer();

        try {
            GetOneMessageResponse antwoord = wacht(getMessageDataApi.getMessageData(notifyId.toString()));

            if (antwoord == null || antwoord.getStatus() == null) {
                throw new NotifyNLVerzendException("NotifyNL gaf geen status terug voor " + notifyId);
            }

            return Optional.of(new NotifyNLAfleverstatus(
                    antwoord.getStatus(),
                    tijdstip(antwoord.getCompletedAt(), antwoord.getSentAt(), antwoord.getCreatedAt())));
        } catch (WebApplicationException e) {
            if (e.getResponse().getStatus() == 404) {
                return Optional.empty();
            }

            throw new NotifyNLVerzendException(
                    "NotifyNL gaf status " + e.getResponse().getStatus() + " terug bij de navraag", e);
        } catch (ProcessingException e) {
            throw new NotifyNLVerzendException("NotifyNL was niet bereikbaar bij de navraag", e);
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
            throw new NotifyNLVerzendException(
                    "NotifyNL gaf status " + response.getStatus() + " terug: "
                            + NotifyNLFoutmelding.beschrijf(response, body),
                    e,
                    isAdresAfwijzing(response.getStatus(), body));
        } catch (ProcessingException e) {
            // Verbindingsfout of time-out: geen antwoord, dus ook geen status.
            throw new NotifyNLVerzendException("NotifyNL was niet bereikbaar", e);
        }
    }

    // NotifyNL geeft een 400 voor meer dan het adres (onbekend template, ontbrekende personalisatie,
    // een ontvanger buiten de team-key). Alleen een ValidationError op email_address gaat over het adres.
    static boolean isAdresAfwijzing(Response response) {
        return isAdresAfwijzing(response.getStatus(), NotifyNLFoutmelding.body(response));
    }

    private static boolean isAdresAfwijzing(int status, String body) {
        if (status != 400 || body == null) {
            return false;
        }

        try {
            JsonNode fouten = OBJECT_MAPPER.readTree(body).path("errors");

            for (JsonNode fout : fouten) {
                if ("ValidationError".equals(fout.path("error").asText())
                        && fout.path("message").asText().startsWith("email_address")) {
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
