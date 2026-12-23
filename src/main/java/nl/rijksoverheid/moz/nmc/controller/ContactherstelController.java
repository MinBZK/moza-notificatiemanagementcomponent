package nl.rijksoverheid.moz.nmc.controller;

import io.quarkiverse.httpproblem.HttpProblem;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.Logboek;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.api.contactherstel.ContactherstelApi;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.ContactherstelStartRequest;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.ContactherstelStartResponse;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.ContactherstelWijzigingRequest;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.helper.Problems;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import nl.rijksoverheid.moz.nmc.service.NotificatieNietGevondenException;
import nl.rijksoverheid.moz.nmc.service.contactherstel.ChsAfwijzingException;
import nl.rijksoverheid.moz.nmc.service.contactherstel.ChsStoringException;
import nl.rijksoverheid.moz.nmc.service.contactherstel.ContactherstelNietBeschikbaarException;
import nl.rijksoverheid.moz.nmc.service.contactherstel.ContactherstelService;

/**
 * Contactherstel starten, opvragen en afronden of intrekken. Starten zet de aanvraag voor een eigen
 * notificatie door naar de Contactherstelservice (CHS) en antwoordt met het antwoord van de CHS; is er
 * geen CHS ingesteld, dan antwoordt het 501. Opvragen en bijwerken zijn er nog niet en antwoorden altijd
 * 501. Elke operatie zet eerst de betrokkene voor het logboek.
 */
public class ContactherstelController implements ContactherstelApi {

    // TODO placeholder; vervang door de URL van de verwerkingsactiviteit uit het register van
    // verwerkingsactiviteiten zodra die er is.
    private static final String VERWERKINGSACTIVITEIT =
            "https://mijnoverheidzakelijk.nl/verwerkingsactiviteiten/TODO-NMC";
    private static final String BETROKKENE_TYPE_DIENSTVERLENER = "DIENSTVERLENER";

    private final LogboekContext logboekContext;
    private final HashHelper hashHelper;
    private final DvProvider dvProvider;
    private final ContactherstelService contactherstelService;

    public ContactherstelController(
            LogboekContext logboekContext,
            HashHelper hashHelper,
            DvProvider dvProvider,
            ContactherstelService contactherstelService) {
        this.logboekContext = logboekContext;
        this.hashHelper = hashHelper;
        this.dvProvider = dvProvider;
        this.contactherstelService = contactherstelService;
    }

    @Override
    @Logboek(name = "contactherstelStarten", processingActivityId = VERWERKINGSACTIVITEIT)
    public Response contactherstelStarten(ContactherstelStartRequest contactherstelStartRequest) {
        logboekContext.setDataSubjectId(hashHelper.hashIdentifier(contactherstelStartRequest.getIdentificatieNummer()));
        logboekContext.setDataSubjectType(String.valueOf(contactherstelStartRequest.getIdentificatieType()));

        try {
            ContactherstelService.Uitkomst uitkomst = contactherstelService.start(contactherstelStartRequest);

            return Response.accepted(new ContactherstelStartResponse()
                            .contactherstelId(uitkomst.contactherstelId())
                            .alLopend(uitkomst.alLopend()))
                    .build();
        } catch (ContactherstelNietBeschikbaarException e) {
            throw nietGeimplementeerd("Contactherstel starten");
        } catch (NotificatieNietGevondenException e) {
            throw Problems.badRequest("Contactherstel niet gestart", "Het notificatieId is onbekend");
        } catch (ChsAfwijzingException e) {
            throw Problems.badRequest(
                    "Contactherstel niet gestart", "De Contactherstelservice heeft de aanvraag afgewezen");
        } catch (ChsStoringException e) {
            throw Problems.serviceUnavailable(
                    "Contactherstel niet gestart",
                    "De Contactherstelservice is tijdelijk niet beschikbaar; probeer het later opnieuw");
        }
    }

    @Override
    @Logboek(name = "contactherstelOpvragen", processingActivityId = VERWERKINGSACTIVITEIT)
    public Response contactherstelOpvragen(UUID contactherstelId) {
        zetDienstverlenerAlsBetrokkene();

        throw nietGeimplementeerd("Contactherstel opvragen");
    }

    @Override
    @Logboek(name = "contactherstelBijwerken", processingActivityId = VERWERKINGSACTIVITEIT)
    public Response contactherstelBijwerken(
            UUID contactherstelId, ContactherstelWijzigingRequest contactherstelWijzigingRequest) {
        zetDienstverlenerAlsBetrokkene();

        throw nietGeimplementeerd("Contactherstel afronden of intrekken");
    }

    // TODO de ontvanger van het contactherstel is de betrokkene; die is pas op te zoeken als het
    // contactherstel wordt opgeslagen. Tot dan de dienstverlener.
    private void zetDienstverlenerAlsBetrokkene() {
        logboekContext.setDataSubjectId(dvProvider.huidigeDvId().toString());
        logboekContext.setDataSubjectType(BETROKKENE_TYPE_DIENSTVERLENER);
    }

    private static HttpProblem nietGeimplementeerd(String operatie) {
        return Problems.notImplemented("Niet geïmplementeerd", operatie + " is nog niet geïmplementeerd");
    }
}
