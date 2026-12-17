package nl.rijksoverheid.moz.nmc.service.contactherstel;

import jakarta.enterprise.context.ApplicationScoped;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.ContactherstelStartRequest;
import nl.rijksoverheid.moz.nmc.client.chs.ChsAdapter;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.Organisatie;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import nl.rijksoverheid.moz.nmc.config.ChsConfig;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.service.DvProvider;

/**
 * Zet een aanvraag voor contactherstel van een dienstverlener door naar de Contactherstelservice (CHS).
 * De velden van de aanvraag gaan ongewijzigd mee; als organisatie gaan het OIN en de naam van de
 * dienstverlener uit het register mee, met de link uit {@code nmc.chs.link}. Het NMC toetst niets aan
 * de aanvraag en bewaart niets: het antwoord van de CHS gaat terug zoals het binnenkomt.
 */
@ApplicationScoped
public class ContactherstelService {

    private final ChsConfig chs;
    private final ChsAdapter chsAdapter;
    private final DvProvider dvProvider;
    private final DienstverlenerRepository dienstverlenerRepository;

    public ContactherstelService(
            ChsConfig chs,
            ChsAdapter chsAdapter,
            DvProvider dvProvider,
            DienstverlenerRepository dienstverlenerRepository) {
        this.chs = chs;
        this.chsAdapter = chsAdapter;
        this.dvProvider = dvProvider;
        this.dienstverlenerRepository = dienstverlenerRepository;
    }

    /**
     * @throws ContactherstelNietBeschikbaarException als er geen CHS is ingesteld
     */
    public StartContactherstelResponse start(ContactherstelStartRequest aanvraag) {
        if (chs.url().isEmpty()) {
            throw new ContactherstelNietBeschikbaarException();
        }

        Dienstverlener dienstverlener = dienstverlenerRepository.findById(dvProvider.huidigeDvId());

        return chsAdapter.start(verzoek(aanvraag, dienstverlener));
    }

    // De enums van beide contracten hebben dezelfde waarden; ze worden op hun tekst gekoppeld.
    private StartContactherstelRequest verzoek(ContactherstelStartRequest aanvraag, Dienstverlener dienstverlener) {
        return new StartContactherstelRequest()
                .identificatieType(StartContactherstelRequest.IdentificatieTypeEnum.fromString(
                        aanvraag.getIdentificatieType().name()))
                .identificatieNummer(aanvraag.getIdentificatieNummer())
                .emailAdres(aanvraag.getEmailAdres())
                .notificatieId(aanvraag.getNotificatieId())
                .berichtsoort(StartContactherstelRequest.BerichtsoortEnum.fromString(
                        aanvraag.getBerichtsoort().toString()))
                .notificatieStatus(StartContactherstelRequest.NotificatieStatusEnum.fromString(
                        aanvraag.getNotificatieStatus().toString()))
                .organisatie(new Organisatie()
                        .oin(dienstverlener.getOin())
                        .naam(dienstverlener.getNaam())
                        .link(chs.link().orElseThrow()));
    }
}
