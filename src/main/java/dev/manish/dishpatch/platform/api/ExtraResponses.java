package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.BillingState;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.platform.application.Extras;
import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.platform.domain.ExtraOffer;
import dev.manish.dishpatch.platform.domain.ExtraSubscription;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The bodies the extras endpoints answer with (KAN-412). */
final class ExtraResponses {

  private ExtraResponses() {}

  /**
   * What an extra costs a restaurant that adds it now.
   *
   * @param extra the extra
   * @param monthlyPrice the price of each month
   * @param setupFee what is paid once, when it is first turned on
   * @param currency the currency of both
   * @param trialDays how many days a free trial lasts unless the operator says otherwise
   */
  @Schema(name = "ExtraOffer")
  record OfferResponse(
      Extra extra,
      @Schema(type = "string", example = "149.00") BigDecimal monthlyPrice,
      @Schema(type = "string", example = "199.00") BigDecimal setupFee,
      String currency,
      int trialDays) {

    static OfferResponse of(ExtraOffer offer) {
      return of(offer.getExtra(), offer.getTerms());
    }

    static OfferResponse of(Extra extra, ExtraOffer.Terms terms) {
      return new OfferResponse(
          extra,
          terms.monthlyPrice(),
          terms.setupFee(),
          terms.currency().getCurrencyCode(),
          terms.trialDays());
    }
  }

  /**
   * An extra of the restaurant, as its owner sees it.
   *
   * @param extra the extra
   * @param locationId the location it belongs to, left out when it covers the whole restaurant
   * @param on whether the restaurant may use it now
   * @param state where billing stands
   * @param warning what needs the owner's attention, left out when nothing does
   * @param daysLeft days left in a trial or paid period, negative once past, or left out
   * @param paidThrough when the paid period ends, left out when it has no end
   * @param monthlyPrice the price of each month
   * @param setupFee what was to be paid once, when it was first turned on
   * @param currency the currency of both
   */
  @Schema(name = "RestaurantExtra")
  record OwnedResponse(
      Extra extra,
      UUID locationId,
      boolean on,
      BillingState.State state,
      String warning,
      Integer daysLeft,
      Instant paidThrough,
      @Schema(type = "string", example = "149.00") BigDecimal monthlyPrice,
      @Schema(type = "string", example = "199.00") BigDecimal setupFee,
      String currency) {

    static OwnedResponse of(Extras.ExtraView view) {
      ExtraSubscription.Change billing = view.subscription().getBilling();
      return new OwnedResponse(
          view.extra(),
          view.locationId(),
          view.runs(),
          view.state().state(),
          view.state().warning(),
          view.state().daysLeft(),
          billing.paidThrough(),
          billing.monthlyPrice(),
          view.subscription().getSetupFee(),
          view.subscription().getCurrency().getCurrencyCode());
    }
  }

  /**
   * An extra of a restaurant or location with its latest changes, as an operator sees it.
   *
   * @param extra the extra
   * @param locationId the location it belongs to, left out when it covers the whole restaurant
   * @param on whether the restaurant may use it now
   * @param offer what it costs a restaurant that adds it now
   * @param status where billing stands, as the operator set it; left out when it was never on
   * @param trialEndsAt when the trial ends
   * @param paidThrough when the paid period ends
   * @param canceledAt when it was canceled
   * @param monthlyPrice the restaurant's own price of each month
   * @param setupFee what was to be paid once, when it was first turned on
   * @param setupFeeAt when that was
   * @param currency the currency of both
   * @param note the operator's note
   * @param state what the billing means for the restaurant now
   * @param warning what the owner is told, left out when nothing needs attention
   * @param daysLeft days left in a trial or paid period, negative once past, or left out
   * @param history up to 20 changes, newest first
   */
  @Schema(name = "TenantExtra")
  record ManagedResponse(
      Extra extra,
      UUID locationId,
      boolean on,
      OfferResponse offer,
      SubscriptionStatus status,
      Instant trialEndsAt,
      Instant paidThrough,
      Instant canceledAt,
      @Schema(type = "string", example = "149.00") BigDecimal monthlyPrice,
      @Schema(type = "string", example = "199.00") BigDecimal setupFee,
      Instant setupFeeAt,
      String currency,
      String note,
      BillingState.State state,
      String warning,
      Integer daysLeft,
      List<ChangeResponse> history) {

    static ManagedResponse of(Extras.ExtraView view) {
      Optional<ExtraSubscription> has = Optional.ofNullable(view.subscription());
      Optional<ExtraSubscription.Change> billing = has.map(ExtraSubscription::getBilling);
      return new ManagedResponse(
          view.extra(),
          view.locationId(),
          view.runs(),
          OfferResponse.of(view.extra(), view.offer()),
          billing.map(ExtraSubscription.Change::status).orElse(null),
          billing.map(ExtraSubscription.Change::trialEndsAt).orElse(null),
          billing.map(ExtraSubscription.Change::paidThrough).orElse(null),
          has.flatMap(ExtraSubscription::getCanceledAt).orElse(null),
          billing.map(ExtraSubscription.Change::monthlyPrice).orElse(null),
          has.map(ExtraSubscription::getSetupFee).orElse(null),
          has.map(ExtraSubscription::getCreatedAt).orElse(null),
          has.map(extra -> extra.getCurrency().getCurrencyCode()).orElse(null),
          billing.map(ExtraSubscription.Change::note).orElse(null),
          view.state().state(),
          view.state().warning(),
          view.state().daysLeft(),
          view.history().stream().map(ChangeResponse::of).toList());
    }
  }

  /**
   * One change to an extra.
   *
   * @param fromStatus the status before, left out for the first change
   * @param toStatus the status after
   * @param fromMonthlyPrice the price of each month before, left out for the first change
   * @param toMonthlyPrice the price of each month after
   * @param note the operator's note
   * @param by the operator who made it
   * @param at when it was made
   */
  @Schema(name = "ExtraChange")
  record ChangeResponse(
      SubscriptionStatus fromStatus,
      SubscriptionStatus toStatus,
      @Schema(type = "string", example = "149.00") BigDecimal fromMonthlyPrice,
      @Schema(type = "string", example = "129.00") BigDecimal toMonthlyPrice,
      String note,
      String by,
      Instant at) {

    static ChangeResponse of(Extras.Change change) {
      var event = change.event();
      return new ChangeResponse(
          event.getFromStatus(),
          event.getToStatus(),
          event.getFromMonthlyPrice(),
          event.getToMonthlyPrice(),
          event.getNote(),
          change.by(),
          event.getCreatedAt());
    }
  }
}
