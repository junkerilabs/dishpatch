package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.payment.GiftCardGift;
import dev.manish.dishpatch.payment.GiftCardGifts;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Emails the code of a gift card that a guest bought on the website to whom it is for, and a
 * receipt to the buyer (KAN-500). Both go out whatever the restaurant set for its order emails: the
 * first is what the guest paid for. The receipt never has the code of a card for somebody else.
 */
@Service
public class GiftCardMailer {

  private final GiftCardGifts gifts;
  private final LocationProfiles locations;
  private final OrderEmailSettings settings;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param gifts reads the cards
   * @param locations names the location that sold them
   * @param settings says where replies go
   * @param mailer sends the emails
   */
  GiftCardMailer(
      GiftCardGifts gifts, LocationProfiles locations, OrderEmailSettings settings, Mailer mailer) {
    this.gifts = gifts;
    this.locations = locations;
    this.settings = settings;
    this.mailer = mailer;
  }

  /**
   * Sends one email. A card that was blocked or replaced meanwhile sends none.
   *
   * @param task which one
   */
  public void send(GiftCardEmailTask task) {
    gifts
        .find(task.purchaseId())
        .flatMap(gift ->
            locations
                .find(gift.locationId())
                .map(at ->
                    switch (task.email()) {
                      case CARD -> card(gift, at);
                      case RECEIPT -> receipt(gift, at);
                    }))
        .ifPresent(mailer::send);
  }

  private MailMessage card(GiftCardGift gift, LocationProfile at) {
    Map<String, Object> variables = variables(gift, at);
    variables.put("code", gift.code());
    gift.gift()
        .ifPresent(to -> {
          variables.put("recipient", to.name());
          variables.put("buyer", gift.buyerName());
          to.message().ifPresent(message -> variables.put("message", message));
        });
    return MailMessage.toGuest(
        gift.gift().map(GiftCardGift.Recipient::email).orElse(gift.buyerEmail()),
        gift.gift().isPresent()
            ? "%s sent you a gift card for %s".formatted(gift.buyerName(), at.name())
            : "Your gift card for %s".formatted(at.name()),
        "gift-card",
        variables,
        replyTo(at));
  }

  private MailMessage receipt(GiftCardGift gift, LocationProfile at) {
    Map<String, Object> variables = variables(gift, at);
    variables.put("buyer", gift.buyerName());
    variables.put(
        "paidOn",
        DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
            .withLocale(Locale.US)
            .format(gift.paidAt().atZone(at.timeZone())));
    gift.gift()
        .ifPresent(to -> {
          variables.put("recipient", to.name());
          variables.put("recipientEmail", to.email());
        });
    return MailMessage.toGuest(
        gift.buyerEmail(),
        "Your receipt for a gift card for %s".formatted(at.name()),
        "gift-card-receipt",
        variables,
        replyTo(at));
  }

  private static Map<String, Object> variables(GiftCardGift gift, LocationProfile at) {
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("locationName", at.name());
    variables.put("locationPhone", at.phone());
    variables.put("amount", EmailMoney.format(gift.amount().amount(), gift.amount().currency()));
    return variables;
  }

  private String replyTo(LocationProfile at) {
    return settings.forLocation(at.id()).replyTo().orElse(null);
  }
}
