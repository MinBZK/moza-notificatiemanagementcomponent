package nl.rijksoverheid.moz.nmc.notifynlcallback.controller;

import io.quarkus.logging.Log;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.stream.Stream;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.Logboek;
import nl.mijnoverheidzakelijk.ldv.logboekdataverwerking.LogboekContext;
import nl.rijksoverheid.moz.nmc.controller.BuitenFsc;
import nl.rijksoverheid.moz.nmc.controller.Verwerkingsactiviteiten;
import nl.rijksoverheid.moz.nmc.domain.Ontvanger;
import nl.rijksoverheid.moz.nmc.helper.HashHelper;
import nl.rijksoverheid.moz.nmc.notifynlcallback.api.NotifyNlCallbackApi;
import nl.rijksoverheid.moz.nmc.notifynlcallback.api.model.AfleverstatusRequest;
import nl.rijksoverheid.moz.nmc.notifynlcallback.filter.NotifyNLCallbackBeveiligd;
import nl.rijksoverheid.moz.nmc.service.receipt.ReceiptOpslag;

/**
 * Ontvangt delivery receipts van NotifyNL en slaat ze op; de verwerking volgt als taak. Een receipt die
 * bij geen poging hoort krijgt ook een 2xx, zodat NotifyNL hem niet herhaalt; hij wordt geteld. De
 * betrokkene voor het logboek is de gehashte ontvanger van de notificatie, dezelfde als bij de aanname:
 * het identificerend nummer bij centrale regie, het e-mailadres bij decentrale regie. Is die er niet, omdat
 * de receipt bij geen poging hoort of de sleutel gewist is, dan is het het gehashte e-mailadres uit de
 * receipt.
 */
@BuitenFsc
@NotifyNLCallbackBeveiligd
public class NotifyNLCallbackController implements NotifyNlCallbackApi {

    private static final String BETROKKENE_TYPE_EMAIL = "EMAIL";
    private static final String BETROKKENE_ONBEKEND = "onbekend";
    private static final String BETROKKENE_TYPE_ONBEKEND = "ONBEKEND";

    private final ReceiptOpslag receiptOpslag;
    private final LogboekContext logboekContext;
    private final HashHelper hashHelper;

    public NotifyNLCallbackController(
            ReceiptOpslag receiptOpslag, LogboekContext logboekContext, HashHelper hashHelper) {
        this.receiptOpslag = receiptOpslag;
        this.logboekContext = logboekContext;
        this.hashHelper = hashHelper;
    }

    @Override
    @Logboek(
            name = "afleverstatusOntvangen",
            processingActivityId = Verwerkingsactiviteiten.AFLEVERSTATUS_TERUGKOPPELEN)
    public void verwerkAfleverstatus(AfleverstatusRequest afleverstatusRequest) {
        // Eerst het adres uit de receipt: zo heeft de logregel ook een betrokkene als het opslaan een
        // exception gooit.
        zetBetrokkeneUitReceipt(afleverstatusRequest.getTo());

        ReceiptOpslag.Resultaat resultaat = receiptOpslag.slaOp(
                afleverstatusRequest.getId(),
                afleverstatusRequest.getReference(),
                afleverstatusRequest.getStatus(),
                gebeurtenisTijdstip(afleverstatusRequest));

        Ontvanger ontvanger = resultaat.ontvanger();

        if (ontvanger != null) {
            logboekContext.setDataSubjectId(hashHelper.hashIdentifier(ontvanger.waarde()));
            logboekContext.setDataSubjectType(ontvanger.soort().name());
        }

        if (resultaat.uitkomst() == ReceiptOpslag.Uitkomst.GEEN_POGING) {
            Log.warnf(
                    "NotifyNL-receipt hoort bij geen poging (notifyNlNotificatieId=%s); niet opgeslagen",
                    afleverstatusRequest.getId());
        }
    }

    // Het veld `to` is niet verplicht in de receipt.
    private void zetBetrokkeneUitReceipt(String emailAdres) {
        if (emailAdres == null || emailAdres.isBlank()) {
            logboekContext.setDataSubjectId(BETROKKENE_ONBEKEND);
            logboekContext.setDataSubjectType(BETROKKENE_TYPE_ONBEKEND);
            return;
        }

        logboekContext.setDataSubjectId(hashHelper.hashIdentifier(emailAdres));
        logboekContext.setDataSubjectType(BETROKKENE_TYPE_EMAIL);
    }

    // completed_at is het tijdstip van déze status; sent_at en created_at zijn terugval, en geen van
    // drieën is verplicht, dus null als niets bruikbaar is.
    private static OffsetDateTime gebeurtenisTijdstip(AfleverstatusRequest afleverstatusRequest) {
        return Stream.of(
                        afleverstatusRequest.getCompletedAt(),
                        afleverstatusRequest.getSentAt(),
                        afleverstatusRequest.getCreatedAt())
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }
}
