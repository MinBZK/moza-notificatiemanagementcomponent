package nl.rijksoverheid.moz.nmc.controller;

import io.quarkus.logging.Log;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.UUID;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.Logboek;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.api.EventsApi;
import nl.rijksoverheid.moz.nmc.api.model.BevestigingRequest;
import nl.rijksoverheid.moz.nmc.api.model.EventsResponse;
import nl.rijksoverheid.moz.nmc.client.webhook.NotificatieStatusEvent;
import nl.rijksoverheid.moz.nmc.config.LogboekInstelling;
import nl.rijksoverheid.moz.nmc.domain.Cursor;
import nl.rijksoverheid.moz.nmc.domain.Event;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.helper.Problems;
import nl.rijksoverheid.moz.nmc.service.DvProvider;
import nl.rijksoverheid.moz.nmc.service.feed.Aanroeplimiet;
import nl.rijksoverheid.moz.nmc.service.feed.CursorVervallenException;
import nl.rijksoverheid.moz.nmc.service.feed.Cursorondertekening;
import nl.rijksoverheid.moz.nmc.service.feed.EventPagina;
import nl.rijksoverheid.moz.nmc.service.feed.Eventfeed;
import nl.rijksoverheid.moz.nmc.service.feed.OngeldigeCursorException;
import nl.rijksoverheid.moz.nmc.service.sleutel.Ontvangers;

/**
 * De eventfeed en de bevestiging, binnen de dienstverlener uit {@link DvProvider}.
 * <p>
 * Het lezen registreert in het logboek elke ontvanger van een notificatie op de pagina als betrokkene, elk één
 * keer. Een ontvanger die niet meer te achterhalen is, omdat de sleutel gewist is of de rij defect is, telt als
 * {@code onbekend}; een lege pagina ook. Kent deze pod de KEK-versie van een notificatie niet, dan antwoordt het
 * lezen 503: de herhaling registreert de juiste betrokkenen. Staat het logboek uit, dan zoekt het lezen de
 * ontvangers niet op. De bevestiging verwerkt alleen een cursor en registreert met {@code onbekend}.
 */
public class EventfeedController implements EventsApi {

    private static final String BETROKKENE_ONBEKEND = "onbekend";
    private static final String BETROKKENE_TYPE_ONBEKEND = "ONBEKEND";

    // Package-private, zodat de test dezelfde tekst toetst die het antwoord draagt.
    static final String CURSOR_VERVALLEN_DETAIL = "De cursor is vervallen; lees de feed opnieuw zonder cursor";
    static final String ONGELDIGE_CURSOR_DETAIL =
            "De cursor is niet door het NMC aan deze dienstverlener uitgegeven; geef hem ongewijzigd mee. Krijgt een"
                    + " ongewijzigde cursor deze fout, lees de feed dan opnieuw zonder cursor";

    private final Eventfeed eventfeed;
    private final Aanroeplimiet aanroeplimiet;
    private final DvProvider dvProvider;
    private final Cursorondertekening cursorondertekening;
    private final LogboekContext logboekContext;
    private final LogboekInstelling logboekInstelling;
    private final Ontvangers ontvangers;
    private final HashHelper hashHelper;

    public EventfeedController(
            Eventfeed eventfeed,
            Aanroeplimiet aanroeplimiet,
            DvProvider dvProvider,
            Cursorondertekening cursorondertekening,
            LogboekContext logboekContext,
            LogboekInstelling logboekInstelling,
            Ontvangers ontvangers,
            HashHelper hashHelper) {
        this.eventfeed = eventfeed;
        this.aanroeplimiet = aanroeplimiet;
        this.dvProvider = dvProvider;
        this.cursorondertekening = cursorondertekening;
        this.logboekContext = logboekContext;
        this.logboekInstelling = logboekInstelling;
        this.ontvangers = ontvangers;
        this.hashHelper = hashHelper;
    }

    @Override
    @Logboek(name = "eventsLezen", processingActivityId = Verwerkingsactiviteiten.AFLEVERSTATUS_TERUGKOPPELEN)
    public Response eventsLezen(String cursor, Integer limiet) {
        UUID dvId = dvProvider.huidigeDvId();
        zetBetrokkeneOnbekend();

        eisBinnenAanroeplimiet(dvId);
        String oin = dvProvider.huidigeOin();

        EventPagina pagina;
        try {
            pagina = eventfeed.lees(dvId, ontleed(cursor, dvId, oin), limiet);
        } catch (CursorVervallenException e) {
            throw cursorVervallen(dvId, e);
        }

        zetBetrokkenen(pagina.events());

        List<NotificatieStatusEvent> events = pagina.events().stream()
                .map(event -> NotificatieStatusEvent.of(event, eventfeed.source()))
                .toList();
        EventsResponse antwoord = new EventsResponse(events)
                .cursor(pagina.cursor() == null ? null : cursorondertekening.codeer(pagina.cursor(), oin));

        return Response.ok(antwoord).build();
    }

    @Override
    @Logboek(name = "eventsBevestigen", processingActivityId = Verwerkingsactiviteiten.AFLEVERSTATUS_TERUGKOPPELEN)
    public Response eventsBevestigen(BevestigingRequest bevestigingRequest) {
        UUID dvId = dvProvider.huidigeDvId();
        zetBetrokkeneOnbekend();

        eisBinnenAanroeplimiet(dvId);

        // Het ontleden staat in de try: een cursor van vóór de ondertekening is vervallen.
        try {
            Cursor cursor = ontleed(bevestigingRequest.getCursor(), dvId, dvProvider.huidigeOin());

            if (cursor == null) {
                throw Problems.badRequest("Cursor ontbreekt", "Een bevestiging heeft een cursor nodig");
            }

            eventfeed.bevestig(dvId, cursor);
        } catch (CursorVervallenException e) {
            throw cursorVervallen(dvId, e);
        }

        return Response.noContent().build();
    }

    /**
     * Zet de ontvangers van de notificaties op de pagina als betrokkenen. De wrapper schrijft een logregel per
     * betrokkene; zonder betrokkene blijft {@code onbekend} staan.
     */
    private void zetBetrokkenen(List<Event> events) {
        if (!logboekInstelling.aan()) {
            return;
        }

        Ontvangers.Resultaat resultaat =
                ontvangers.van(events.stream().map(Event::getNotificatieId).toList());

        if (resultaat.kekOntbreekt()) {
            throw Problems.serviceUnavailable(
                    "Tijdelijk niet beschikbaar",
                    "De events kunnen nu niet met de juiste betrokkenen worden geregistreerd; probeer het later"
                            + " opnieuw");
        }

        for (Ontvanger ontvanger : resultaat.ontvangers()) {
            logboekContext.addSubject(
                    hashHelper.hashIdentifier(ontvanger.waarde()),
                    ontvanger.soort().name());
        }

        if (resultaat.onbekend() && !resultaat.ontvangers().isEmpty()) {
            logboekContext.addSubject(BETROKKENE_ONBEKEND, BETROKKENE_TYPE_ONBEKEND);
        }
    }

    private void zetBetrokkeneOnbekend() {
        logboekContext.setDataSubjectId(BETROKKENE_ONBEKEND);
        logboekContext.setDataSubjectType(BETROKKENE_TYPE_ONBEKEND);
    }

    // Het antwoord zegt niet waarom de cursor vervallen is: de reden noemt het cluster-epoch en de
    // grenzen van het log. Voor beheer staat hij in de log.
    private static RuntimeException cursorVervallen(UUID dvId, CursorVervallenException e) {
        Log.infof("Cursor van dienstverlener %s is vervallen: %s", dvId, e.getMessage());

        return Problems.gone(Problems.TYPE_CURSOR_VERVALLEN, "Cursor vervallen", CURSOR_VERVALLEN_DETAIL);
    }

    // Lezen en bevestigen tellen samen voor dezelfde limiet per dienstverlener.
    private void eisBinnenAanroeplimiet(UUID dvId) {
        if (!aanroeplimiet.registreer(dvId)) {
            throw Problems.tooManyRequests(
                    Problems.TYPE_AANROEPLIMIET_OVERSCHREDEN,
                    "Aanroeplimiet bereikt",
                    "Het maximum aantal feedaanroepen per minuut is bereikt; probeer het in de volgende minuut opnieuw",
                    aanroeplimiet.secondenTotVolgendVenster());
        }
    }

    /**
     * Een lege cursor betekent: vanaf het oudste beschikbare event. Het antwoord zegt niet wat er aan een
     * ongeldige cursor mankeert: dat helpt alleen wie een cursor probeert na te maken. Voor beheer staat het in
     * de log.
     */
    private Cursor ontleed(String cursor, UUID dvId, String oin) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }

        try {
            return cursorondertekening.decodeer(cursor.strip(), oin);
        } catch (OngeldigeCursorException e) {
            Log.infof("Ongeldige cursor van dienstverlener %s: %s", dvId, e.getMessage());

            throw Problems.badRequest("Ongeldige cursor", ONGELDIGE_CURSOR_DETAIL);
        }
    }
}
