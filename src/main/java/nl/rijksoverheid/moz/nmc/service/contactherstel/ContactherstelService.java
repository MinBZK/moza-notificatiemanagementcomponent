package nl.rijksoverheid.moz.nmc.service.contactherstel;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.ContactherstelStartRequest;
import nl.rijksoverheid.moz.nmc.client.chs.ChsAdapter;
import nl.rijksoverheid.moz.nmc.client.chs.ChsException;
import nl.rijksoverheid.moz.nmc.client.chs.ChsProfielNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.Organisatie;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import nl.rijksoverheid.moz.nmc.config.ChsConfig;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import nl.rijksoverheid.moz.nmc.service.NotificatieNietGevondenException;

/**
 * Zet een aanvraag voor contactherstel van een dienstverlener door naar de Contactherstelservice (CHS).
 * Alleen voor een notificatie die de dienstverlener zelf heeft aangeboden; verder toetst het NMC niets
 * aan de aanvraag. De velden gaan ongewijzigd mee, en als organisatie het OIN en de naam van de
 * dienstverlener uit het register met de link uit {@code nmc.chs.link}. Het NMC bewaart niets: het
 * antwoord van de CHS gaat terug zoals het binnenkomt.
 */
@ApplicationScoped
public class ContactherstelService {

    private final ChsConfig chs;
    private final ChsAdapter chsAdapter;
    private final DvProvider dvProvider;
    private final DienstverlenerRepository dienstverlenerRepository;
    private final NotificatieRepository notificatieRepository;

    public ContactherstelService(
            ChsConfig chs,
            ChsAdapter chsAdapter,
            DvProvider dvProvider,
            DienstverlenerRepository dienstverlenerRepository,
            NotificatieRepository notificatieRepository) {
        this.chs = chs;
        this.chsAdapter = chsAdapter;
        this.dvProvider = dvProvider;
        this.dienstverlenerRepository = dienstverlenerRepository;
        this.notificatieRepository = notificatieRepository;
    }

    /**
     * @throws ContactherstelNietBeschikbaarException als er geen CHS is ingesteld
     * @throws NotificatieNietGevondenException       als de dienstverlener geen notificatie met dit kenmerk
     *                                                heeft aangeboden
     * @throws ChsAfwijzingException                  als de CHS de aanvraag afwijst: zij heeft geen profiel
     *                                                bij de identificatie
     * @throws ChsStoringException                    als de CHS een andere fout gaf of niet bereikbaar was
     */
    public Uitkomst start(ContactherstelStartRequest aanvraag) {
        if (chs.url().isEmpty()) {
            throw new ContactherstelNietBeschikbaarException();
        }

        UUID dvId = dvProvider.huidigeDvId();

        // Een notificatie van een andere dienstverlener geeft hetzelfde antwoord als een onbekende, zodat
        // een dienstverlener niet kan zien of die van een ander bestaat.
        if (!notificatieRepository.isVanDienstverlener(aanvraag.getNotificatieId(), dvId)) {
            throw new NotificatieNietGevondenException(
                    "Geen notificatie van deze dienstverlener met id " + aanvraag.getNotificatieId());
        }

        StartContactherstelRequest verzoek = verzoek(aanvraag, dienstverlenerRepository.findById(dvId));

        try {
            StartContactherstelResponse antwoord = chsAdapter.start(verzoek);

            return new Uitkomst(antwoord.getContactherstelId(), Boolean.TRUE.equals(antwoord.getAlLopend()));
        } catch (ChsProfielNietGevondenException e) {
            throw new ChsAfwijzingException(e);
        } catch (ChsException e) {
            throw new ChsStoringException(e);
        }
    }

    /** De enums van beide contracten hebben dezelfde waarden; ze worden op hun tekst gekoppeld. */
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

    /**
     * Het antwoord van de CHS op het starten.
     *
     * @param contactherstelId het gestarte contactherstel, of het lopende als {@code alLopend}
     * @param alLopend         of er voor dit e-mailadres al contactherstel liep
     */
    public record Uitkomst(UUID contactherstelId, boolean alLopend) {}
}
