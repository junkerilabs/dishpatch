package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.model.Charge;
import dev.manish.dishpatch.payment.domain.CardOnReader;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;

/** Reads the card that a guest held to a reader from Stripe's charge (KAN-374). */
final class StripeCards {

  private static final Pattern UNPRINTABLE = Pattern.compile("[^ -~]+");
  private static final int LONGEST_APPLICATION = 80;

  private StripeCards() {}

  /**
   * The card on a charge.
   *
   * @param charge the charge, or null while there is none
   * @return the card; empty for one that was entered online
   */
  static Optional<CardOnReader> onReader(@Nullable Charge charge) {
    return Optional.ofNullable(charge)
        .map(Charge::getPaymentMethodDetails)
        .map(Charge.PaymentMethodDetails::getCardPresent)
        .filter(card -> card.getLast4() != null)
        .map(card ->
            new CardOnReader(
                "%s %s"
                    .formatted(
                        StringUtils.capitalize(
                            Objects.toString(card.getBrand(), "card").replace('_', ' ')),
                        card.getLast4()),
                Optional.ofNullable(card.getReceipt()).flatMap(StripeCards::application)));
  }

  /** The two that the card networks require: the application's name and its id (AID). */
  private static Optional<String> application(
      Charge.PaymentMethodDetails.CardPresent.Receipt receipt) {
    if (!StringUtils.hasText(receipt.getDedicatedFileName())) {
      return Optional.empty();
    }
    String words =
        Stream.of(
                Objects.toString(receipt.getApplicationPreferredName(), ""),
                "AID %s".formatted(receipt.getDedicatedFileName()))
            .map(part -> UNPRINTABLE.matcher(part).replaceAll(" ").strip())
            .filter(StringUtils::hasText)
            .collect(Collectors.joining(", "));
    return Optional.of(words.substring(0, Math.min(words.length(), LONGEST_APPLICATION)));
  }
}
