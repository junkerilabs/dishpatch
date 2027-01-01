package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.StripeException;
import com.stripe.model.PaymentMethodConfiguration;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentMethodConfigurationUpdateParams;
import com.stripe.param.PaymentMethodConfigurationUpdateParams.ApplePay;
import com.stripe.param.PaymentMethodConfigurationUpdateParams.GooglePay;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Apple Pay and Google Pay in a connected account's payment method settings. Checkout shows a
 * wallet only where it is switched on there, also when it asks for cards alone.
 */
@Component
public class StripeWallets {

  private static final Logger LOG = LoggerFactory.getLogger(StripeWallets.class);

  /** Stripe's word for a method that the account's owner never switched on or off. */
  private static final String NEVER_CHOSEN = "none";

  private static final String OFF = "off";

  private final StripePlatform platform;

  /**
   * Creates the adapter.
   *
   * @param platform the platform's client
   */
  public StripeWallets(StripePlatform platform) {
    this.platform = platform;
  }

  /**
   * Switches on the wallets that are off only because nobody chose. One that the owner switched off
   * at Stripe stays off, and so do the settings for the owner's own websites: only those for this
   * platform are changed. Card payments work without it, so a failure is logged and not raised.
   *
   * @param accountId Stripe's id for the connected account
   * @return whether anything was switched on
   */
  public boolean turnOn(String accountId) {
    RequestOptions onAccount = RequestOptions.builder().setStripeAccount(accountId).build();
    boolean changed = false;
    try {
      for (PaymentMethodConfiguration settings :
          platform
              .client()
              .v1()
              .paymentMethodConfigurations()
              .list(onAccount)
              .autoPagingIterable()) {
        boolean apple = applePayNeverChosen(settings);
        boolean google = googlePayNeverChosen(settings);
        if (settings.getParent() == null || !(apple || google)) {
          continue;
        }
        platform
            .client()
            .v1()
            .paymentMethodConfigurations()
            .update(settings.getId(), on(apple, google), onAccount);
        changed = true;
      }
    } catch (StripeException e) {
      LOG.warn(
          "Stripe did not switch the wallets on for account {} (request {}, code {})",
          accountId,
          e.getRequestId(),
          e.getCode(),
          e);
    }
    return changed;
  }

  private static boolean applePayNeverChosen(PaymentMethodConfiguration settings) {
    if (settings.getApplePay() == null) {
      return false;
    }
    PaymentMethodConfiguration.ApplePay.DisplayPreference shown =
        settings.getApplePay().getDisplayPreference();
    return shown != null && neverChosen(shown.getPreference(), shown.getValue());
  }

  private static boolean googlePayNeverChosen(PaymentMethodConfiguration settings) {
    if (settings.getGooglePay() == null) {
      return false;
    }
    PaymentMethodConfiguration.GooglePay.DisplayPreference shown =
        settings.getGooglePay().getDisplayPreference();
    return shown != null && neverChosen(shown.getPreference(), shown.getValue());
  }

  private static boolean neverChosen(String preference, String value) {
    return NEVER_CHOSEN.equals(preference) && OFF.equals(value);
  }

  private static PaymentMethodConfigurationUpdateParams on(boolean apple, boolean google) {
    PaymentMethodConfigurationUpdateParams.Builder params =
        PaymentMethodConfigurationUpdateParams.builder();
    if (apple) {
      params.setApplePay(
          ApplePay.builder()
              .setDisplayPreference(
                  ApplePay.DisplayPreference.builder()
                      .setPreference(ApplePay.DisplayPreference.Preference.ON)
                      .build())
              .build());
    }
    if (google) {
      params.setGooglePay(
          GooglePay.builder()
              .setDisplayPreference(
                  GooglePay.DisplayPreference.builder()
                      .setPreference(GooglePay.DisplayPreference.Preference.ON)
                      .build())
              .build());
    }
    return params.build();
  }
}
