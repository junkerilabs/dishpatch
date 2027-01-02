package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * A payment as the provider reports it, from a webhook or a read of the provider's API.
 *
 * @param externalId the provider's id, such as a PaymentIntent id
 * @param status where the payment stands
 * @param amountMinor the amount in the currency's smallest unit, such as cents
 * @param tipMinor the tip in it that the guest added on a card reader, in the same unit
 * @param currency the currency
 * @param metadata what this application attached when it created the payment
 * @param card the card that the guest held to a reader, where the provider said so with it
 */
public record ReportedPayment(
    String externalId,
    PaymentStatus status,
    long amountMinor,
    long tipMinor,
    Currency currency,
    Map<String, String> metadata,
    Optional<CardOnReader> card) {

  /**
   * A payment without a tip from a reader.
   *
   * @param externalId the provider's id, such as a PaymentIntent id
   * @param status where the payment stands
   * @param amountMinor the amount in the currency's smallest unit, such as cents
   * @param currency the currency
   * @param metadata what this application attached when it created the payment
   */
  public ReportedPayment(
      String externalId,
      PaymentStatus status,
      long amountMinor,
      Currency currency,
      Map<String, String> metadata) {
    this(externalId, status, amountMinor, 0, currency, metadata, Optional.empty());
  }

  /** Checks the values are present and copies the metadata. */
  public ReportedPayment {
    Objects.requireNonNull(externalId, "externalId");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(currency, "currency");
    metadata = Map.copyOf(metadata);
    Objects.requireNonNull(card, "card");
  }

  /**
   * An amount in the currency's smallest unit, as payment providers count it.
   *
   * @param amount the amount
   * @return such as 1250 for 12.50 USD, or 1200 for 1200 JPY
   */
  public static long minorUnits(Money amount) {
    return amount.minorUnits();
  }

  /**
   * An amount the provider gives in the currency's smallest unit.
   *
   * @param minor such as 1250, or a negative amount for money taken
   * @param currency the currency
   * @return such as 12.50 USD
   */
  public static Money fromMinorUnits(long minor, Currency currency) {
    return new Money(BigDecimal.valueOf(minor, currency.getDefaultFractionDigits()), currency);
  }
}
