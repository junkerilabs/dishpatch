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
                "%s %s".formatted(brand(card.getBrand()), card.getLast4()),
                Optional.ofNullable(card.getReceipt()).flatMap(StripeCards::application)));
  }

  /**
   * The card on a charge, as an email to the guest names it.
   *
   * @param charge the charge, or null while there is none
   * @return its brand and last four digits, such as {@code Visa ending in 4242}; empty for another
   *     way to pay
   */
  static Optional<String> named(@Nullable Charge charge) {
    return Optional.ofNullable(charge)
        .map(Charge::getPaymentMethodDetails)
        .flatMap(paid ->
            paid.getCard() != null
                ? named(paid.getCard().getBrand(), paid.getCard().getLast4())
                : Optional.ofNullable(paid.getCardPresent())
                    .flatMap(card -> named(card.getBrand(), card.getLast4())));
  }

  private static Optional<String> named(@Nullable String brand, @Nullable String last4) {
    return Optional.ofNullable(last4)
        .map(digits -> "%s ending in %s".formatted(brand(brand), digits));
  }

  private static String brand(@Nullable String brand) {
    return StringUtils.capitalize(Objects.toString(brand, "card").replace('_', ' '));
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
