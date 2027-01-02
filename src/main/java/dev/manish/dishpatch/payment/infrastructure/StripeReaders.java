package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.terminal.Reader;
import com.stripe.param.terminal.ConfigurationCreateParams;
import com.stripe.param.terminal.LocationCreateParams;
import com.stripe.param.terminal.ReaderCancelActionParams;
import com.stripe.param.terminal.ReaderCreateParams;
import com.stripe.param.terminal.ReaderListParams;
import com.stripe.param.terminal.ReaderProcessPaymentIntentParams;
import com.stripe.param.terminal.ReaderRetrieveParams;
import com.stripe.service.terminal.ReaderService;
import dev.manish.dishpatch.location.LocationProfiles.Address;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.CardReader;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The card readers of each location's connected account (KAN-374), driven from the server as Stripe
 * recommends for its smart readers: Stripe passes each step on to the reader over the internet, so
 * a till needs neither Stripe's SDK nor a key.
 */
@Component
public class StripeReaders {

  /** The tips the reader suggests, in percent. */
  private static final List<Long> TIPS = List.of(15L, 20L, 25L);

  /** More than any counter has. */
  private static final long MOST = 100L;

  /** Stripe's error code for an object its account does not have. */
  private static final String RESOURCE_MISSING = "resource_missing";

  private static final Logger LOG = LoggerFactory.getLogger(StripeReaders.class);

  private final StripeClients clients;

  /**
   * Creates the gateway.
   *
   * @param clients each location's Stripe client
   */
  public StripeReaders(StripeClients clients) {
    this.clients = clients;
  }

  /**
   * Makes the place that the location's readers stand at, with the tips they suggest. Asking again
   * gives the same one.
   *
   * @param location the location, whose name and address the readers and the card networks use
   * @return Stripe's id for the place
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public String open(LocationProfile location) {
    StripeAccount account = clients.chargingAccount(location.id());
    String key = "terminal-%s".formatted(location.id());
    Address address = location.address();
    LocationCreateParams.Address.Builder stands =
        LocationCreateParams.Address.builder()
            .setLine1(address.line1())
            .setCity(address.city())
            .setState(address.region())
            .setPostalCode(address.postalCode())
            .setCountry(address.countryCode());
    if (!address.line2().isBlank()) {
      stands.setLine2(address.line2());
    }
    try {
      String tips =
          account
              .client()
              .v1()
              .terminal()
              .configurations()
              .create(
                  ConfigurationCreateParams.builder()
                      .setName(location.name())
                      .setTipping(
                          ConfigurationCreateParams.Tipping.builder()
                              .setUsd(
                                  ConfigurationCreateParams.Tipping.Usd.builder()
                                      .addAllPercentage(TIPS)
                                      .build())
                              .build())
                      .build(),
                  account.options(key + "-tips"))
              .getId();
      return account
          .client()
          .v1()
          .terminal()
          .locations()
          .create(
              LocationCreateParams.builder()
                  .setDisplayName(location.name())
                  .setAddress(stands.build())
                  .setConfigurationOverrides(tips)
                  .build(),
              account.options(key))
          .getId();
    } catch (StripeException e) {
      throw failed("open a place for card readers", e);
    }
  }

  /**
   * The readers of a location.
   *
   * @param locationId the location
   * @param standsAt Stripe's id for where they stand
   * @return the readers, as Stripe lists them
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public List<CardReader> list(UUID locationId, String standsAt) {
    StripeAccount account = clients.account(locationId);
    try {
      return readers(account)
          .list(
              ReaderListParams.builder().setLocation(standsAt).setLimit(MOST).build(),
              account.options())
          .getData()
          .stream()
          .map(StripeReaders::view)
          .toList();
    } catch (StripeException e) {
      throw failed("list the card readers", e);
    }
  }

  /**
   * Pairs a reader that shows a code.
   *
   * @param locationId the location
   * @param standsAt Stripe's id for where it stands
   * @param code the code on its screen
   * @param label what staff call it
   * @return the reader
   * @throws DomainException with {@link PaymentErrorCode#CARD_READER_CODE_REFUSED}, {@link
   *     PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public CardReader register(UUID locationId, String standsAt, String code, String label) {
    StripeAccount account = clients.chargingAccount(locationId);
    try {
      return view(
          readers(account)
              .create(
                  ReaderCreateParams.builder()
                      .setRegistrationCode(code)
                      .setLabel(label)
                      .setLocation(standsAt)
                      .build(),
                  account.options()));
    } catch (InvalidRequestException e) {
      LOG.info("Stripe refused a card reader's code (code {})", e.getCode());
      throw new DomainException(
          PaymentErrorCode.CARD_READER_CODE_REFUSED,
          "No reader shows this code. Look at the reader's screen again: the code changes.");
    } catch (StripeException e) {
      throw failed("pair a card reader", e);
    }
  }

  /**
   * Takes a reader away from a location. One that is gone already stays so.
   *
   * @param locationId the location
   * @param readerId the reader
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public void remove(UUID locationId, String readerId) {
    StripeAccount account = clients.account(locationId);
    try {
      readers(account).delete(readerId, account.options());
    } catch (StripeException e) {
      if (!RESOURCE_MISSING.equals(e.getCode())) {
        throw failed("remove card reader %s".formatted(readerId), e);
      }
    }
  }

  /**
   * A reader and what it is doing.
   *
   * @param locationId the location
   * @param readerId the reader
   * @return the reader, or empty when the location's account has none with this id
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Optional<CardReader> find(UUID locationId, String readerId) {
    StripeAccount account = clients.account(locationId);
    try {
      Reader reader =
          readers(account)
              .retrieve(readerId, ReaderRetrieveParams.builder().build(), account.options());
      return Boolean.TRUE.equals(reader.getDeleted())
          ? Optional.empty()
          : Optional.of(view(reader));
    } catch (StripeException e) {
      if (RESOURCE_MISSING.equals(e.getCode())) {
        return Optional.empty();
      }
      throw failed("read card reader %s".formatted(readerId), e);
    }
  }

  /**
   * Asks the guest for their card. The same payment can be asked for again after a declined card.
   * When nobody knows whether the reader heard this, no error comes: what the reader is doing
   * tells.
   *
   * @param locationId the location
   * @param readerId the reader
   * @param intentId the payment
   * @param askTip whether the guest is asked for a tip first
   * @throws DomainException with {@link PaymentErrorCode#CARD_READER_OFFLINE}, {@link
   *     PaymentErrorCode#CARD_READER_BUSY}, {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or
   *     {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public void ask(UUID locationId, String readerId, String intentId, boolean askTip) {
    StripeAccount account = clients.chargingAccount(locationId);
    try {
      readers(account)
          .processPaymentIntent(
              readerId,
              ReaderProcessPaymentIntentParams.builder()
                  .setPaymentIntent(intentId)
                  .setProcessConfig(
                      ReaderProcessPaymentIntentParams.ProcessConfig.builder()
                          .setEnableCustomerCancellation(true)
                          .setSkipTipping(!askTip)
                          .build())
                  .build(),
              account.options());
    } catch (ApiConnectionException e) {
      // Nobody knows whether Stripe got it. What the reader does next tells.
      LOG.warn("No answer for payment {} on reader {}", intentId, readerId, e);
    } catch (StripeException e) {
      switch (Objects.toString(e.getCode(), "")) {
        case "terminal_reader_offline" ->
            throw new DomainException(
                PaymentErrorCode.CARD_READER_OFFLINE,
                "The card reader is offline. Check its power and its internet.");
        case "terminal_reader_busy" -> throw busy();
        // The reader may have it all the same, and the payment may be through already.
        case "terminal_reader_timeout", "intent_invalid_state" ->
            LOG.info("Payment {} may be on reader {} ({})", intentId, readerId, e.getCode());
        default -> throw failed("send payment %s to a card reader".formatted(intentId), e);
      }
    }
  }

  /**
   * Takes the question for a card off the reader. One that is offline, or charging a card at this
   * moment, can't be stopped: whoever asked ends the payment itself, and Stripe says whether it
   * went through.
   *
   * @param locationId the location
   * @param readerId the reader
   */
  public void stop(UUID locationId, String readerId) {
    StripeAccount account = clients.account(locationId);
    try {
      readers(account)
          .cancelAction(readerId, ReaderCancelActionParams.builder().build(), account.options());
    } catch (StripeException e) {
      LOG.info("Reader {} was not stopped ({})", readerId, e.getCode());
    }
  }

  /**
   * Says that a reader takes one payment at a time.
   *
   * @return the error
   */
  public static DomainException busy() {
    return new DomainException(
        PaymentErrorCode.CARD_READER_BUSY,
        "The card reader is taking another payment. Wait for it, or use another reader.");
  }

  private static ReaderService readers(StripeAccount account) {
    return account.client().v1().terminal().readers();
  }

  private static CardReader view(Reader reader) {
    Reader.Action action = reader.getAction();
    return new CardReader(
        reader.getId(),
        Objects.toString(reader.getLabel(), reader.getId()),
        reader.getDeviceType(),
        Objects.toString(reader.getSerialNumber(), ""),
        "online".equals(reader.getStatus()),
        Objects.toString(reader.getLocation(), ""),
        action == null || action.getProcessPaymentIntent() == null
            ? Optional.empty()
            : Optional.of(
                new CardReader.Asking(
                    action.getProcessPaymentIntent().getPaymentIntent(),
                    CardReader.Progress.fromStripe(action.getStatus()),
                    Objects.toString(action.getFailureCode(), ""),
                    Objects.toString(action.getFailureMessage(), ""))));
  }

  private static DomainException failed(String what, StripeException e) {
    LOG.warn("Stripe could not {} (request {}, code {})", what, e.getRequestId(), e.getCode(), e);
    return new DomainException(
        PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
        "The payment provider did not answer. Please try again in a moment.");
  }
}
