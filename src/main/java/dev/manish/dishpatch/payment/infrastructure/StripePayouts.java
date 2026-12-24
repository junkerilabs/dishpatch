package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.PermissionException;
import com.stripe.exception.StripeException;
import com.stripe.model.Balance;
import com.stripe.model.BalanceTransaction;
import com.stripe.model.BankAccount;
import com.stripe.model.Card;
import com.stripe.model.ExternalAccount;
import com.stripe.model.StripeCollection;
import com.stripe.param.BalanceTransactionListParams;
import com.stripe.param.PayoutListParams;
import com.stripe.param.PayoutRetrieveParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payout;
import dev.manish.dishpatch.payment.domain.PayoutEntry;
import dev.manish.dishpatch.payment.domain.PayoutFailure;
import dev.manish.dishpatch.payment.domain.PayoutStatus;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Reads the payouts and balance of a location's connected Stripe account (KAN-319). It only reads:
 * Stripe pays out on the account's own schedule, and nothing here starts or changes a payout.
 */
@Component
public class StripePayouts {

  /** The most movements Stripe returns in one answer. */
  static final int PAGE = 100;

  private static final Logger LOG = LoggerFactory.getLogger(StripePayouts.class);
  private static final String NOT_FOUND_CODE = "resource_missing";
  private static final String LIST_DESTINATION = "data.destination";
  private static final String DESTINATION = "destination";

  private final StripeClients clients;

  /**
   * Creates the gateway.
   *
   * @param clients each location's connected account
   */
  public StripePayouts(StripeClients clients) {
    this.clients = clients;
  }

  /**
   * A page of the location's payouts, newest first.
   *
   * @param locationId the location in the current tenant
   * @param after the last payout of the previous page, or empty for the first page
   * @param size the most to return, at most {@value #PAGE}
   * @return the payouts, and whether there are more
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED}, {@link
   *     PlatformErrorCode#NOT_FOUND} for an unknown {@code after}, or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public PayoutPage list(UUID locationId, Optional<String> after, int size) {
    StripeAccount account = clients.account(locationId);
    return withBankWhenAllowed(expandBank -> {
      PayoutListParams.Builder params = PayoutListParams.builder().setLimit((long) size);
      after.ifPresent(params::setStartingAfter);
      if (expandBank) {
        params.addExpand(LIST_DESTINATION);
      }
      StripeCollection<com.stripe.model.Payout> page =
          account.client().v1().payouts().list(params.build(), account.options());
      return new PayoutPage(
          page.getData().stream().map(StripePayouts::payout).toList(),
          Boolean.TRUE.equals(page.getHasMore()));
    });
  }

  /**
   * The payouts due at the bank on or after a day.
   *
   * @param locationId the location in the current tenant
   * @param firstDay the first arrival day
   * @return the payouts, newest first; an automatic schedule makes at most one a day
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public List<Payout> arrivingFrom(UUID locationId, LocalDate firstDay) {
    StripeAccount account = clients.account(locationId);
    return withBankWhenAllowed(expandBank -> {
      PayoutListParams.Builder params =
          PayoutListParams.builder()
              .setLimit((long) PAGE)
              .setArrivalDate(
                  PayoutListParams.ArrivalDate.builder()
                      .setGte(firstDay.atStartOfDay(ZoneOffset.UTC).toEpochSecond())
                      .build());
      if (expandBank) {
        params.addExpand(LIST_DESTINATION);
      }
      List<Payout> payouts = new ArrayList<>();
      account
          .client()
          .v1()
          .payouts()
          .list(params.build(), account.options())
          .autoPagingIterable()
          .forEach(payout -> payouts.add(payout(payout)));
      return payouts;
    });
  }

  /**
   * One payout.
   *
   * @param locationId the location in the current tenant
   * @param payoutId Stripe's id for it
   * @return the payout
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the location's account
   *     has no such payout, or as {@link #list} does
   */
  public Payout get(UUID locationId, String payoutId) {
    StripeAccount account = clients.account(locationId);
    return withBankWhenAllowed(expandBank -> {
      PayoutRetrieveParams.Builder params = PayoutRetrieveParams.builder();
      if (expandBank) {
        params.addExpand(DESTINATION);
      }
      return payout(
          account.client().v1().payouts().retrieve(payoutId, params.build(), account.options()));
    });
  }

  /**
   * What an automatic payout is made of, newest first, without the payout's own movement.
   *
   * @param locationId the location in the current tenant
   * @param payoutId Stripe's id for the payout
   * @param limit the most to read; Stripe is asked once for every {@value #PAGE}
   * @return the movements, and whether there are more
   * @throws DomainException as {@link #get} does
   */
  public Entries entries(UUID locationId, String payoutId, int limit) {
    StripeAccount account = clients.account(locationId);
    List<PayoutEntry> entries = new ArrayList<>();
    String after = null;
    int read = 0;
    boolean more = true;
    while (more && read < limit) {
      StripeCollection<BalanceTransaction> page = entriesAfter(account, payoutId, after);
      List<BalanceTransaction> transactions = page.getData();
      transactions.stream()
          .filter(transaction -> !"payout".equals(transaction.getReportingCategory()))
          .map(StripePayouts::entry)
          .forEach(entries::add);
      read += transactions.size();
      more = Boolean.TRUE.equals(page.getHasMore()) && !transactions.isEmpty();
      after = more ? transactions.getLast().getId() : null;
    }
    return new Entries(entries, more);
  }

  private static StripeCollection<BalanceTransaction> entriesAfter(
      StripeAccount account, String payoutId, String after) {
    BalanceTransactionListParams.Builder params =
        BalanceTransactionListParams.builder().setPayout(payoutId).setLimit((long) PAGE);
    if (after != null) {
      params.setStartingAfter(after);
    }
    try {
      return account.client().v1().balanceTransactions().list(params.build(), account.options());
    } catch (StripeException e) {
      throw failed(e);
    }
  }

  /**
   * The location's Stripe balance.
   *
   * @param locationId the location in the current tenant
   * @return what is still processing and what is ready for the next payout, per currency
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public AccountBalance balance(UUID locationId) {
    StripeAccount account = clients.account(locationId);
    try {
      Balance balance = account.client().v1().balance().retrieve(account.options());
      return new AccountBalance(
          balance.getPending().stream()
              .map(part -> money(part.getAmount(), part.getCurrency()))
              .toList(),
          balance.getAvailable().stream()
              .map(part -> money(part.getAmount(), part.getCurrency()))
              .toList());
    } catch (StripeException e) {
      throw failed(e);
    }
  }

  /**
   * Asks for the bank with the payouts, and again without it when Stripe does not let the platform
   * read this account's bank, so the restaurant still sees its money.
   */
  private static <T> T withBankWhenAllowed(StripeRead<T> read) {
    try {
      try {
        return read.apply(true);
      } catch (PermissionException e) {
        LOG.info("Stripe does not show this account's bank (request {})", e.getRequestId());
        return read.apply(false);
      }
    } catch (StripeException e) {
      throw failed(e);
    }
  }

  private static Payout payout(com.stripe.model.Payout payout) {
    return new Payout(
        payout.getId(),
        money(payout.getAmount(), payout.getCurrency()),
        // Stripe gives the day as midnight UTC.
        LocalDate.ofInstant(Instant.ofEpochSecond(payout.getArrivalDate()), ZoneOffset.UTC),
        status(payout.getStatus()),
        bank(payout.getDestinationObject()),
        Optional.ofNullable(payout.getFailureCode()).map(PayoutFailure::explain),
        Boolean.TRUE.equals(payout.getAutomatic()));
  }

  private static PayoutStatus status(String status) {
    return switch (status) {
      case "paid" -> PayoutStatus.PAID;
      case "in_transit" -> PayoutStatus.IN_TRANSIT;
      case "failed" -> PayoutStatus.FAILED;
      case "canceled" -> PayoutStatus.CANCELED;
      default -> PayoutStatus.PENDING;
    };
  }

  private static Optional<Payout.Bank> bank(ExternalAccount destination) {
    return switch (destination) {
      case BankAccount bank -> Optional.of(new Payout.Bank(bank.getBankName(), bank.getLast4()));
      case Card card -> Optional.of(new Payout.Bank(card.getBrand(), card.getLast4()));
      case null, default -> Optional.empty();
    };
  }

  private static PayoutEntry entry(BalanceTransaction transaction) {
    return new PayoutEntry(
        transaction.getId(),
        kind(transaction.getReportingCategory()),
        Optional.ofNullable(transaction.getSource()),
        money(transaction.getAmount(), transaction.getCurrency()),
        money(transaction.getFee(), transaction.getCurrency()),
        Instant.ofEpochSecond(transaction.getCreated()));
  }

  /** Stripe's reporting categories, grouped as a restaurant reads them. */
  static PayoutEntry.Kind kind(String category) {
    return switch (category) {
      case "charge" -> PayoutEntry.Kind.SALE;
      case "refund", "refund_failure", "partial_capture_reversal" -> PayoutEntry.Kind.REFUND;
      case "dispute", "dispute_reversal" -> PayoutEntry.Kind.DISPUTE;
      case "fee", "network_cost", "tax" -> PayoutEntry.Kind.FEE;
      case null, default -> PayoutEntry.Kind.OTHER;
    };
  }

  private static Money money(Long minor, String currency) {
    return ReportedPayment.fromMinorUnits(
        minor == null ? 0 : minor, Currency.getInstance(currency.toUpperCase(Locale.ROOT)));
  }

  private static DomainException failed(StripeException e) {
    if (NOT_FOUND_CODE.equals(e.getCode())) {
      return new DomainException(PlatformErrorCode.NOT_FOUND, "There is no such payout.");
    }
    LOG.warn(
        "Stripe could not read payouts (request {}, code {})", e.getRequestId(), e.getCode(), e);
    return new DomainException(
        PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
        "The payment provider did not answer. Try again in a moment.");
  }

  /** One read from Stripe, with or without the bank. */
  @FunctionalInterface
  private interface StripeRead<T> {
    T apply(boolean expandBank) throws StripeException;
  }

  /**
   * A page of payouts.
   *
   * @param payouts the payouts, newest first
   * @param hasMore whether older ones follow
   */
  public record PayoutPage(List<Payout> payouts, boolean hasMore) {}

  /**
   * What a payout is made of.
   *
   * @param entries the movements, newest first
   * @param hasMore whether the payout holds more than were read
   */
  public record Entries(List<PayoutEntry> entries, boolean hasMore) {}

  /**
   * A Stripe balance.
   *
   * @param processing payments Stripe has not settled yet, one amount per currency
   * @param available settled money waiting for the next payout, one amount per currency
   */
  public record AccountBalance(List<Money> processing, List<Money> available) {}
}
