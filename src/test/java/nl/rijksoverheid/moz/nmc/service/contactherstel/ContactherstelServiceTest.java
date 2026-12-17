package nl.rijksoverheid.moz.nmc.service.contactherstel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import nl.rijksoverheid.moz.nmc.client.chs.ChsException;
import nl.rijksoverheid.moz.nmc.client.chs.ChsProfielNietGevondenException;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelRequest;
import nl.rijksoverheid.moz.nmc.client.chs.generated.model.StartContactherstelResponse;
import nl.rijksoverheid.moz.nmc.controller.IdentificatieType;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import nl.rijksoverheid.moz.nmc.service.NotificatieNietGevondenException;
import nl.rijksoverheid.moz.nmc.testhelper.TestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

@Tag("unit")
class ContactherstelServiceTest {

    private static final UUID DV_ID = UUID.fromString("00000000-0000-4000-8000-000000000042");
    private static final UUID NOTIFICATIE_ID = UUID.fromString("6f1c2d3e-4b5a-4c6d-8e7f-0a1b2c3d4e5f");
    private static final URI CHS_URL = URI.create("https://chs.example.nl");
    private static final URI LINK = URI.create("https://mijnoverheidzakelijk.example.nl/contactgegevens");

    private ChsAdapter chsAdapter;
    private DienstverlenerRepository dienstverlenerRepository;
    private NotificatieRepository notificatieRepository;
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

        // Alleen deze notificatie is van deze dienstverlener; elke andere combinatie geeft false.
        notificatieRepository = mock(NotificatieRepository.class);
        when(notificatieRepository.isVanDienstverlener(NOTIFICATIE_ID, DV_ID)).thenReturn(true);

        when(chsAdapter.start(any()))
                .thenReturn(new StartContactherstelResponse()
                        .contactherstelId(UUID.randomUUID())
                        .alLopend(false));

        service = new ContactherstelService(
                TestConfig.chs(CHS_URL, "token", LINK),
                chsAdapter,
                dvProvider,
                dienstverlenerRepository,
                notificatieRepository);
    }

    @Test
    void start_zetDeAanvraagMetDeDienstverlenerAlsOrganisatieDoor() {
        ContactherstelStartRequest aanvraag = aanvraag()
                .identificatieType(IdentificatieType.KVK)
                .identificatieNummer("12345678")
                .emailAdres("ontvanger@example.nl");

        StartContactherstelRequest verzoek = verzoekVoor(aanvraag);

        assertEquals(StartContactherstelRequest.IdentificatieTypeEnum.KVK, verzoek.getIdentificatieType());
        assertEquals("12345678", verzoek.getIdentificatieNummer());
        assertEquals("ontvanger@example.nl", verzoek.getEmailAdres());
        assertEquals(NOTIFICATIE_ID, verzoek.getNotificatieId());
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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void start_geeftHetAntwoordVanDeChsTerug(boolean alLopend) {
        UUID contactherstelId = UUID.randomUUID();
        when(chsAdapter.start(any()))
                .thenReturn(new StartContactherstelResponse()
                        .contactherstelId(contactherstelId)
                        .alLopend(alLopend));

        ContactherstelService.Uitkomst uitkomst = service.start(aanvraag());

        assertEquals(contactherstelId, uitkomst.contactherstelId());
        assertEquals(alLopend, uitkomst.alLopend());
    }

    @Test
    void start_chsZonderAlLopend_geeftNietLopend() {
        when(chsAdapter.start(any())).thenReturn(new StartContactherstelResponse().contactherstelId(UUID.randomUUID()));

        assertFalse(service.start(aanvraag()).alLopend());
    }

    @Test
    void start_notificatieNietVanDeDienstverlener_gooitNietGevondenZonderDeChsAanTeRoepen() {
        UUID andereNotificatie = UUID.randomUUID();

        NotificatieNietGevondenException fout = assertThrows(
                NotificatieNietGevondenException.class,
                () -> service.start(aanvraag().notificatieId(andereNotificatie)));

        assertEquals("Geen notificatie van deze dienstverlener met id " + andereNotificatie, fout.getMessage());
        verify(notificatieRepository).isVanDienstverlener(andereNotificatie, DV_ID);
        verifyNoInteractions(chsAdapter);
        verify(dienstverlenerRepository, never()).findById(any());
    }

    @Test
    void start_chsVindtGeenProfiel_gooitProfielNietGevonden() {
        ChsProfielNietGevondenException oorzaak = new ChsProfielNietGevondenException();
        when(chsAdapter.start(any())).thenThrow(oorzaak);

        ProfielNietGevondenException fout =
                assertThrows(ProfielNietGevondenException.class, () -> service.start(aanvraag()));

        assertSame(oorzaak, fout.getCause());
    }

    @Test
    void start_chsStoring_gooitChsStoring() {
        ChsException oorzaak = new ChsException("De CHS gaf status 500 terug", null);
        when(chsAdapter.start(any())).thenThrow(oorzaak);

        ChsStoringException fout = assertThrows(ChsStoringException.class, () -> service.start(aanvraag()));

        assertSame(oorzaak, fout.getCause());
        assertEquals("Contactherstel niet gestart: De CHS gaf status 500 terug", fout.getMessage());
    }

    @Test
    void start_zonderChsUrl_gooitNietBeschikbaarZonderDeChsAanTeRoepen() {
        ContactherstelService zonderChs = new ContactherstelService(
                TestConfig.chsUit(),
                chsAdapter,
                mock(DvProvider.class),
                dienstverlenerRepository,
                notificatieRepository);

        assertThrows(ContactherstelNietBeschikbaarException.class, () -> zonderChs.start(aanvraag()));

        verifyNoInteractions(chsAdapter);
        verify(dienstverlenerRepository, never()).findById(any());
        verify(notificatieRepository, never()).isVanDienstverlener(any(), any());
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
                .notificatieId(NOTIFICATIE_ID)
                .berichtsoort(Berichtsoort.KENNISGEVING)
                .notificatieStatus(NietBezorgdeNotificatieStatus.NIET_BEZORGBAAR);
    }
}
