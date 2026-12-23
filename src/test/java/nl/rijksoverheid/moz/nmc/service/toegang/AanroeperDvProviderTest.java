package nl.rijksoverheid.moz.nmc.service.toegang;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.testhelper.TestConfig;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class AanroeperDvProviderTest {

    private static final URI JWKS = URI.create("https://manager.example.nl/.well-known/jwks.json");
    private static final String OIN_UIT_TOKEN = "00000000000000110000";
    private static final String OIN_GECONFIGUREERD = "00000000000000000000";

    private final DienstverlenerRepository repository = mock(DienstverlenerRepository.class);

    @Test
    void huidigeDvId_controleUit_leestDeGeconfigureerdeUuid() {
        UUID geconfigureerd = UUID.randomUUID();
        Aanroeper aanroeper = aanroeper(UUID.randomUUID(), OIN_UIT_TOKEN);

        assertEquals(
                geconfigureerd,
                new AanroeperDvProvider(TestConfig.fscUit(), aanroeper, repository, " " + geconfigureerd + " ")
                        .huidigeDvId());
    }

    @Test
    void huidigeDvId_controleAan_leestDeDienstverlenerVanDeAanroep() {
        UUID uitToken = UUID.randomUUID();

        assertEquals(
                uitToken,
                new AanroeperDvProvider(
                                TestConfig.fsc(JWKS),
                                aanroeper(uitToken, OIN_UIT_TOKEN),
                                repository,
                                UUID.randomUUID().toString())
                        .huidigeDvId());
    }

    // Zonder vastgestelde dienstverlener mag de geconfigureerde er niet voor in de plaats komen.
    @Test
    void huidigeDvIdEnOin_controleAanZonderVastgesteldeDienstverlener_gooitEenException() {
        AanroeperDvProvider provider = new AanroeperDvProvider(
                TestConfig.fsc(JWKS),
                new Aanroeper(),
                repository,
                UUID.randomUUID().toString());

        assertThrows(IllegalStateException.class, provider::huidigeDvId);
        assertThrows(IllegalStateException.class, provider::huidigeOin);
    }

    @Test
    void huidigeOin_controleAan_leestHetOinVanDeAanroepZonderHetRegister() {
        AanroeperDvProvider provider = new AanroeperDvProvider(
                TestConfig.fsc(JWKS),
                aanroeper(UUID.randomUUID(), OIN_UIT_TOKEN),
                repository,
                UUID.randomUUID().toString());

        assertEquals(OIN_UIT_TOKEN, provider.huidigeOin());
        verifyNoInteractions(repository);
    }

    @Test
    void huidigeOin_controleUit_leestHetOinVanDeGeconfigureerdeDienstverlenerUitHetRegister() {
        UUID geconfigureerd = UUID.randomUUID();
        Dienstverlener dienstverlener = dienstverlener(geconfigureerd, OIN_GECONFIGUREERD);
        when(repository.findByIdOptional(geconfigureerd)).thenReturn(Optional.of(dienstverlener));

        AanroeperDvProvider provider = new AanroeperDvProvider(
                TestConfig.fscUit(),
                aanroeper(UUID.randomUUID(), OIN_UIT_TOKEN),
                repository,
                geconfigureerd.toString());

        assertEquals(OIN_GECONFIGUREERD, provider.huidigeOin());
    }

    @Test
    void huidigeOin_controleUitEnGeconfigureerdeDienstverlenerNietInHetRegister_gooitEenException() {
        UUID geconfigureerd = UUID.randomUUID();
        when(repository.findByIdOptional(geconfigureerd)).thenReturn(Optional.empty());

        AanroeperDvProvider provider =
                new AanroeperDvProvider(TestConfig.fscUit(), new Aanroeper(), repository, geconfigureerd.toString());

        assertThrows(IllegalStateException.class, provider::huidigeOin);
    }

    @Test
    void constructor_geenUuid_weigertBijHetOpstarten() {
        assertThrows(
                IllegalStateException.class,
                () -> new AanroeperDvProvider(TestConfig.fscUit(), new Aanroeper(), repository, "dienstverlener-1"));
    }

    private static Aanroeper aanroeper(UUID dvId, String oin) {
        Aanroeper aanroeper = new Aanroeper();
        aanroeper.zet(dienstverlener(dvId, oin));

        return aanroeper;
    }

    // Dienstverlener heeft alleen een constructor voor JPA; de rij komt in productie uit het register.
    private static Dienstverlener dienstverlener(UUID id, String oin) {
        Dienstverlener dienstverlener = mock(Dienstverlener.class);
        when(dienstverlener.getId()).thenReturn(id);
        when(dienstverlener.getOin()).thenReturn(oin);

        return dienstverlener;
    }
}
