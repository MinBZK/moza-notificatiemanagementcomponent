package nl.rijksoverheid.moz.nmc.service.aanname;

import io.quarkus.logging.Log;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import nl.rijksoverheid.moz.nmc.domain.Dienstverlener;
import nl.rijksoverheid.moz.nmc.domain.Notificatie;
import nl.rijksoverheid.moz.nmc.domain.Taak;
import nl.rijksoverheid.moz.nmc.domain.TaakSoort;
import nl.rijksoverheid.moz.nmc.repository.DienstverlenerRepository;
import nl.rijksoverheid.moz.nmc.repository.NotificatieRepository;
import nl.rijksoverheid.moz.nmc.repository.TaakRepository;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import nl.rijksoverheid.moz.nmc.service.Overgangsfunctie;
import nl.rijksoverheid.moz.nmc.service.Regie;
import nl.rijksoverheid.moz.nmc.service.Verzendbeleid;
import nl.rijksoverheid.moz.nmc.service.sleutel.Sleutelbeheer;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.hibernate.exception.ConstraintViolationException;
import org.postgresql.util.PSQLException;

/**
 * Neemt een notificatie aan: notificatie op {@code aangenomen} met event 0, de versleutelde payload en
 * de verzendtaak, in één transactie. Een referentieId die de dienstverlener al gebruikte, wordt geweigerd:
 * eerst met een controle vooraf, en bij twee gelijktijdige aanvragen door de unieke index op
 * dienstverlener en referentieId. De referentie blijft bezet zolang de notificatie bestaat. Het antwoord
 * aan de aanroeper volgt op de commit; de verzending doet de worker. De aanname roept de Profielservice
 * en NotifyNL niet aan.
 * <p>
 * Het quotum per dienstverlener per dag komt uit {@code dienstverlener.quotum_per_dag}, anders uit
 * {@code nmc.aanname.quotum-per-dag}; zonder beide is er geen quotum. Eager bij het opstarten, zodat
 * een ongeldig standaardquotum de applicatie niet laat starten.
 */
@Startup
@ApplicationScoped
public class AannameService {

    private final Overgangsfunctie overgangsfunctie;
    private final Sleutelbeheer sleutelbeheer;
    private final DvProvider dvProvider;
    private final DienstverlenerRepository dienstverlenerRepository;
    private final NotificatieRepository notificatieRepository;
    private final TaakRepository taakRepository;
    private final Verzendbeleid verzendbeleid;
    private final Optional<Integer> standaardQuotumPerDag;
    private final Clock clock;

    public AannameService(
            Overgangsfunctie overgangsfunctie,
            Sleutelbeheer sleutelbeheer,
            DvProvider dvProvider,
            DienstverlenerRepository dienstverlenerRepository,
            NotificatieRepository notificatieRepository,
            TaakRepository taakRepository,
            Verzendbeleid verzendbeleid,
            Clock clock,
            @ConfigProperty(name = "nmc.aanname.quotum-per-dag") Optional<Integer> standaardQuotumPerDag) {
        if (standaardQuotumPerDag.isPresent() && standaardQuotumPerDag.get() < 1) {
            throw new IllegalStateException("nmc.aanname.quotum-per-dag moet leeg of 1 of hoger zijn");
        }

        this.overgangsfunctie = overgangsfunctie;
        this.sleutelbeheer = sleutelbeheer;
        this.dvProvider = dvProvider;
        this.dienstverlenerRepository = dienstverlenerRepository;
        this.notificatieRepository = notificatieRepository;
        this.taakRepository = taakRepository;
        this.verzendbeleid = verzendbeleid;
        this.standaardQuotumPerDag = standaardQuotumPerDag;
        this.clock = clock;
    }

    /**
     * @return het interne id van de aangenomen notificatie
     * @throws ReferentieIdBestaatAlException als deze dienstverlener al een notificatie met deze referentieId
     *                                        heeft; er wordt dan niets aangemaakt en de aanvraag telt niet
     *                                        voor het quotum
     * @throws QuotumOverschredenException    als de dienstverlener zijn quotum voor vandaag heeft bereikt
     */
    @Transactional
    public UUID neemAan(AannameOpdracht opdracht) {
        UUID dvId = dvProvider.huidigeDvId();

        // Vóór het quotum, zodat een herhaling ook bij een bereikt quotum als herhaling herkend wordt. De
        // unieke index beslist; deze controle bespaart alleen het werk tot aan de insert.
        if (notificatieRepository.bestaatMetReferentieId(dvId, opdracht.referentieId())) {
            throw new ReferentieIdBestaatAlException(opdracht.referentieId());
        }

        Dienstverlener dienstverlener = dienstverlenerRepository.findById(dvId);

        if (dienstverlener == null) {
            throw new IllegalStateException("Dienstverlener " + dvId + " staat niet in het register");
        }

        toetsQuotum(dvId, dienstverlener);

        // De versleutelde gegevens gaan vóór de aanname op de entity, zodat de insert ze meeneemt.
        Notificatie notificatie = new Notificatie(dvId, opdracht.referentieId(), OffsetDateTime.now(clock));

        notificatie.bewaarVersleuteldeGegevens(
                sleutelbeheer.versleutel(notificatie.getId(), opdracht.ontvanger(), opdracht.berichtgegevens()));
        // Op de notificatie en niet in de taak, zodat ook een later geplande verzendtaak kan versturen. De naam
        // uit het register is de scope bij de Profielservice; bij decentrale regie is er geen lookup.
        notificatie.bewaarVerzendgegevens(
                opdracht.berichtType().getTemplateId(),
                opdracht.regie().name(),
                opdracht.regie() == Regie.CENTRAAL ? dienstverlener.getNaam() : null,
                opdracht.dienst());
        notificatie.bewaarVerzendbeleid(
                opdracht.berichtType().name(),
                notificatie.getAangenomenOp().plus(verzendbeleid.geldigheid(opdracht.berichtType())));

        // Een gelijktijdige aanvraag met dezelfde referentieId komt langs de controle hierboven; de insert
        // wacht dan op de andere transactie en botst op de unieke index.
        try {
            overgangsfunctie.neemAan(notificatie);
        } catch (ConstraintViolationException e) {
            throw botstOpReferentieId(e) ? new ReferentieIdBestaatAlException(opdracht.referentieId()) : e;
        }

        taakRepository.persist(new Taak(
                TaakSoort.VERZENDEN,
                dvId,
                notificatie.getId(),
                OffsetDateTime.now(clock),
                UUID.randomUUID().toString(),
                null));

        return notificatie.getId();
    }

    /**
     * Of de insert botste op de unieke index van de referentieId. Niet via {@code getConstraintName()}:
     * Hibernate leest die naam uit de Engelse foutmelding, en met een andere {@code lc_messages} op de server
     * is hij null. PostgreSQL stuurt de naam ook als apart veld, los van de taal.
     */
    private static boolean botstOpReferentieId(ConstraintViolationException fout) {
        for (Throwable oorzaak = fout.getCause(); oorzaak != null; oorzaak = oorzaak.getCause()) {
            if (oorzaak instanceof PSQLException postgres && postgres.getServerErrorMessage() != null) {
                return NotificatieRepository.REFERENTIE_ID_INDEX.equals(
                        postgres.getServerErrorMessage().getConstraint());
            }
        }

        return false;
    }

    /**
     * Per kalenderdag in UTC. Het quotum uit het register gaat voor; zonder quotum daar geldt de standaard.
     * De telling is niet vergrendeld: gelijktijdige aanvragen op meerdere pods kunnen het quotum met
     * enkele overschrijden. Het quotum begrenst, het rekent niet af, dus dat is aanvaard.
     */
    private void toetsQuotum(UUID dvId, Dienstverlener dienstverlener) {
        dienstverlener.getQuotumPerDag().or(() -> standaardQuotumPerDag).ifPresent(quotum -> {
            OffsetDateTime beginVanDeDag = LocalDate.now(clock).atStartOfDay().atOffset(ZoneOffset.UTC);

            if (notificatieRepository.telAangenomenSinds(dvId, beginVanDeDag) >= quotum) {
                Log.infof("Dienstverlener %s heeft het quotum van %d notificaties per dag bereikt", dvId, quotum);

                throw new QuotumOverschredenException(quotum);
            }
        });
    }
}
