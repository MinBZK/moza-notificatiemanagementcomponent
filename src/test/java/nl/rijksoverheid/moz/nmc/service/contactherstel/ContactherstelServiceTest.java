package nl.rijksoverheid.moz.nmc.service.contactherstel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.Berichtsoort;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.ContactherstelStartRequest;
import nl.rijksoverheid.moz.nmc.api.contactherstel.model.NietBezorgdeNotificatieStatus;
import nl.rijksoverheid.moz.nmc.client.chs.ChsAdapter;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import nl.rijksoverheid.moz.nmc.controller.IdentificatieType;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import nl.rijksoverheid.moz.nmc.testhelper.TestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

@Tag("unit")
class ContactherstelServiceTest {

    private static final UUID DV_ID = UUID.fromString("00000000-0000-4000-8000-000000000042");
    private static final URI CHS_URL = URI.create("https://chs.example.nl");
    private static final URI LINK = URI.create("https://mijnoverheidzakelijk.example.nl/contactgegevens");

    private ChsAdapter chsAdapter;
    private DienstverlenerRepository dienstverlenerRepository;
    private ContactherstelService service;

    @BeforeEach
    void setUp() {
        chsAdapter = mock(ChsAdapter.class);
        dienstverlenerRepository = mock(DienstverlenerRepository.class);
        DvProvider dvProvider = mock(DvProvider.class);
        when(dvProvider.huidigeDvId()).thenReturn(DV_ID);

        Dienstverlener dienstverlener = mock(Dienstverlener.class);
        when(dienstverlener.getOin()).thenReturn("00000000000000000042");
        when(dienstverlener.getNaam()).thenReturn("Gemeente Voorbeeld");
        when(dienstverlenerRepository.findById(DV_ID)).thenReturn(dienstverlener);

        service = new ContactherstelService(
                TestConfig.chs(CHS_URL, "token", LINK), chsAdapter, dvProvider, dienstverlenerRepository);
    }

    @Test
    void start_zetDeAanvraagMetDeDienstverlenerAlsOrganisatieDoor() {
        UUID notificatieId = UUID.randomUUID();
        ContactherstelStartRequest aanvraag = aanvraag()
                .identificatieType(IdentificatieType.KVK)
                .identificatieNummer("12345678")
                .emailAdres("ontvanger@example.nl")
                .notificatieId(notificatieId);

        StartContactherstelRequest verzoek = verzoekVoor(aanvraag);

        assertEquals(StartContactherstelRequest.IdentificatieTypeEnum.KVK, verzoek.getIdentificatieType());
        assertEquals("12345678", verzoek.getIdentificatieNummer());
        assertEquals("ontvanger@example.nl", verzoek.getEmailAdres());
        assertEquals(notificatieId, verzoek.getNotificatieId());
        assertEquals("00000000000000000042", verzoek.getOrganisatie().getOin());
        assertEquals("Gemeente Voorbeeld", verzoek.getOrganisatie().getNaam());
        assertEquals(LINK, verzoek.getOrganisatie().getLink());
        assertNull(verzoek.getOrganisatie().getContactgegevens());
    }

    @ParameterizedTest
    @EnumSource(IdentificatieType.class)
    void start_elkIdentificatieType_gaatOngewijzigdMee(IdentificatieType type) {
        StartContactherstelRequest verzoek = verzoekVoor(aanvraag().identificatieType(type));

        assertEquals(type.name(), verzoek.getIdentificatieType().value());
    }

    @ParameterizedTest
    @EnumSource(Berichtsoort.class)
    void start_elkeBerichtsoort_gaatOngewijzigdMee(Berichtsoort berichtsoort) {
        StartContactherstelRequest verzoek = verzoekVoor(aanvraag().berichtsoort(berichtsoort));

        assertEquals(berichtsoort.toString(), verzoek.getBerichtsoort().value());
    }

    @ParameterizedTest
    @EnumSource(NietBezorgdeNotificatieStatus.class)
    void start_elkeNotificatieStatus_gaatOngewijzigdMee(NietBezorgdeNotificatieStatus status) {
        StartContactherstelRequest verzoek = verzoekVoor(aanvraag().notificatieStatus(status));

        assertEquals(status.toString(), verzoek.getNotificatieStatus().value());
    }

    @Test
    void start_geeftHetAntwoordVanDeChsTerug() {
        StartContactherstelResponse antwoord = new StartContactherstelResponse()
                .contactherstelId(UUID.randomUUID())
                .alLopend(false);
        when(chsAdapter.start(any())).thenReturn(antwoord);

        assertSame(antwoord, service.start(aanvraag()));
    }

    @Test
    void start_zonderChsUrl_gooitNietBeschikbaarZonderDeChsAanTeRoepen() {
        ContactherstelService zonderChs = new ContactherstelService(
                TestConfig.chsUit(), chsAdapter, mock(DvProvider.class), dienstverlenerRepository);

        assertThrows(ContactherstelNietBeschikbaarException.class, () -> zonderChs.start(aanvraag()));

        verifyNoInteractions(chsAdapter);
        verify(dienstverlenerRepository, never()).findById(any());
    }

    private StartContactherstelRequest verzoekVoor(ContactherstelStartRequest aanvraag) {
        service.start(aanvraag);

        ArgumentCaptor<StartContactherstelRequest> verzoek = ArgumentCaptor.forClass(StartContactherstelRequest.class);
        verify(chsAdapter).start(verzoek.capture());

        return verzoek.getValue();
    }

    private static ContactherstelStartRequest aanvraag() {
        return new ContactherstelStartRequest()
                .identificatieType(IdentificatieType.BSN)
                .identificatieNummer("999990019")
                .emailAdres("ontvanger@example.nl")
                .notificatieId(UUID.randomUUID())
                .berichtsoort(Berichtsoort.KENNISGEVING)
                .notificatieStatus(NietBezorgdeNotificatieStatus.NIET_BEZORGBAAR);
    }
}
