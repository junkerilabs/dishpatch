package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.StripeException;
import com.stripe.model.Account;
import com.stripe.net.RequestOptions;
import com.stripe.param.v2.core.AccountCreateParams;
import com.stripe.param.v2.core.AccountLinkCreateParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.OnboardingLink;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.shared.error.DomainException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Creates and reads locations' Stripe connected accounts through the platform account (KAN-214, ADR
 * 0019). Accounts are v2 accounts with the merchant configuration, Stripe as fee and loss collector
 * and the full Stripe Dashboard, which Stripe fixes once the account exists.
 */
@Component
public class StripeConnectAccounts {

  private static final Logger LOG = LoggerFactory.getLogger(StripeConnectAccounts.class);

  /** The configuration a restaurant needs to take its own customers' card payments. */
  private static final String MERCHANT_CONFIGURATION = "merchant";

  /** The Account Link parameter that names the configurations onboarding collects for. */
  private static final String CONFIGURATIONS_PARAM = "configurations";

  /** Metadata keys that tie an account back to its location. */
  static final String TENANT_ID_KEY = "tenant_id";

  static final String LOCATION_ID_KEY = "location_id";

  private final StripePlatform platform;

  /**
   * Creates the gateway.
   *
   * @param platform the platform's Stripe client
   */
  public StripeConnectAccounts(StripePlatform platform) {
    this.platform = platform;
  }

  /**
   * Creates a location's connected account, or returns the one an earlier call with the same
   * location created: the idempotency key is the location's, so a retry never makes a second one.
   *
   * @param account who the account is for
   * @return Stripe's id for it, such as {@code acct_123}
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public String create(NewAccount account) {
    AccountCreateParams params =
        AccountCreateParams.builder()
            .setDisplayName(account.displayName())
            .setDashboard(AccountCreateParams.Dashboard.FULL)
            .setIdentity(
                AccountCreateParams.Identity.builder()
                    .setCountry(account.countryCode().toLowerCase(Locale.ROOT))
                    .build())
            .setConfiguration(
                AccountCreateParams.Configuration.builder()
                    .setMerchant(
                        AccountCreateParams.Configuration.Merchant.builder()
                            .setCapabilities(
                                AccountCreateParams.Configuration.Merchant.Capabilities.builder()
                                    .setCardPayments(
                                        AccountCreateParams.Configuration.Merchant.Capabilities
                                            .CardPayments.builder()
                                            .setRequested(true)
                                            .build())
                                    .build())
                            .build())
                    .build())
            .setDefaults(
                AccountCreateParams.Defaults.builder()
                    .setCurrency(account.currencyCode().toLowerCase(Locale.ROOT))
                    .setResponsibilities(
                        AccountCreateParams.Defaults.Responsibilities.builder()
                            .setFeesCollector(
                                AccountCreateParams.Defaults.Responsibilities.FeesCollector.STRIPE)
                            .setLossesCollector(
                                AccountCreateParams.Defaults.Responsibilities.LossesCollector
                                    .STRIPE)
                            .build())
                    .build())
            .putMetadata(TENANT_ID_KEY, account.tenantId().toString())
            .putMetadata(LOCATION_ID_KEY, account.locationId().toString())
            .build();
    RequestOptions options =
        RequestOptions.builder()
            .setIdempotencyKey("location-%s-connect-account".formatted(account.locationId()))
            .build();
    try {
      return platform.client().v2().core().accounts().create(params, options).getId();
    } catch (StripeException e) {
      throw failed(
          "create the connected account of location %s".formatted(account.locationId()), e);
    }
  }

  /**
   * A new single-use link to Stripe's hosted onboarding for an account. Each call makes a new one,
   * since a link works once and expires within minutes.
   *
   * @param accountId Stripe's id for the account
   * @param returnUrl where Stripe sends the owner when they leave onboarding; arriving there does
   *     not mean onboarding is finished
   * @param refreshUrl where Stripe sends the owner when the link has expired or was used
   * @return the link
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public OnboardingLink onboardingLink(String accountId, URI returnUrl, URI refreshUrl) {
    AccountLinkCreateParams params =
        AccountLinkCreateParams.builder()
            .setAccount(accountId)
            .setUseCase(
                AccountLinkCreateParams.UseCase.builder()
                    .setType(AccountLinkCreateParams.UseCase.Type.ACCOUNT_ONBOARDING)
                    .setAccountOnboarding(
                        AccountLinkCreateParams.UseCase.AccountOnboarding.builder()
                            .setReturnUrl(returnUrl.toString())
                            .setRefreshUrl(refreshUrl.toString())
                            // The SDK has no setter for this list yet; Stripe requires it.
                            .putExtraParam(CONFIGURATIONS_PARAM, List.of(MERCHANT_CONFIGURATION))
                            .build())
                    .build())
            .build();
    try {
      com.stripe.model.v2.core.AccountLink link =
          platform.client().v2().core().accountLinks().create(params);
      return new OnboardingLink(URI.create(link.getUrl()), link.getExpiresAt());
    } catch (StripeException e) {
      throw failed("start onboarding for account %s".formatted(accountId), e);
    }
  }

  /**
   * What Stripe says about an account now.
   *
   * @param accountId Stripe's id for the account
   * @return its status
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public AccountStatus status(String accountId) {
    try {
      return status(platform.client().v1().accounts().retrieve(accountId));
    } catch (StripeException e) {
      throw failed("read account %s".formatted(accountId), e);
    }
  }

  /**
   * A v1 account, from the API or an {@code account.updated} event, as this application needs it.
   * Stripe keeps v1 account events for v2 accounts, so one mapping serves both.
   *
   * @param account the account
   * @return its status
   */
  public static AccountStatus status(Account account) {
    List<String> due = new ArrayList<>();
    if (account.getRequirements() != null) {
      addAll(due, account.getRequirements().getPastDue());
      addAll(due, account.getRequirements().getCurrentlyDue());
    }
    return new AccountStatus(
        Boolean.TRUE.equals(account.getChargesEnabled()),
        Boolean.TRUE.equals(account.getPayoutsEnabled()),
        Boolean.TRUE.equals(account.getDetailsSubmitted()),
        due);
  }

  private static void addAll(List<String> due, List<String> more) {
    if (more != null) {
      more.stream().filter(field -> !due.contains(field)).forEach(due::add);
    }
  }

  private static DomainException failed(String what, StripeException e) {
    LOG.warn("Stripe could not {} (request {}, code {})", what, e.getRequestId(), e.getCode(), e);
    return new DomainException(
        PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
        "The payment provider did not answer. Please try again in a moment.");
  }

  /**
   * Who a new connected account is for. The owner fills in everything else on Stripe's pages.
   *
   * @param tenantId the restaurant
   * @param locationId the location
   * @param displayName the location's name
   * @param countryCode the location's ISO 3166-1 alpha-2 country
   * @param currencyCode the location's ISO 4217 currency
   */
  public record NewAccount(
      UUID tenantId,
      UUID locationId,
      String displayName,
      String countryCode,
      String currencyCode) {}
}
