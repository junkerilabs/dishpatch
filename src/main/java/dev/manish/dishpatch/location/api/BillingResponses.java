package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.LocationBilling;
import dev.manish.dishpatch.platform.BillingState;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The bodies the billing endpoints answer with (KAN-162). */
final class BillingResponses {

  private BillingResponses() {}

  /**
   * What billing means for a location now.
   *
   * @param state where billing stands
   * @param warning what to tell the owner, left out when nothing needs attention
   * @param daysLeft days left in a trial or paid period, negative once past, or left out
   */
  @Schema(name = "BillingState")
  record StateResponse(BillingState.State state, String warning, Integer daysLeft) {

    static StateResponse of(BillingState state) {
      return new StateResponse(state.state(), state.warning(), state.daysLeft());
    }
  }

  /**
   * A location's billing and latest changes, as an operator sees it.
   *
   * @param locationId the location
   * @param planId the plan, left out when it has no billing record
   * @param planName the plan's name
   * @param status where billing stands, as the operator set it
   * @param trialEndsAt when the trial ends
   * @param paidThrough when the paid period ends
   * @param canceledAt when it was canceled
   * @param note the operator's note
   * @param state what it means for the restaurant now
   * @param history up to 20 changes, newest first
   */
  @Schema(name = "LocationBilling")
  record BillingResponse(
      UUID locationId,
      UUID planId,
      String planName,
      SubscriptionStatus status,
      Instant trialEndsAt,
      Instant paidThrough,
      Instant canceledAt,
      String note,
      StateResponse state,
      List<ChangeResponse> history) {

    static BillingResponse of(LocationBilling.BillingView view) {
      var billing = view.billing();
      return new BillingResponse(
          view.locationId(),
          billing == null ? null : billing.planId(),
          view.planName(),
          billing == null ? null : billing.status(),
          billing == null ? null : billing.trialEndsAt(),
          billing == null ? null : billing.paidThrough(),
          view.canceledAt(),
          billing == null ? null : billing.note(),
          StateResponse.of(view.state()),
          view.history().stream().map(ChangeResponse::of).toList());
    }
  }

  /**
   * One change to a location's billing.
   *
   * @param fromStatus the status before, left out for the first change
   * @param toStatus the status after
   * @param fromPlan the plan's name before
   * @param toPlan the plan's name after
   * @param note the operator's note
   * @param by the operator who made it, left out when their account is gone
   * @param at when it was made
   */
  @Schema(name = "BillingChange")
  record ChangeResponse(
      SubscriptionStatus fromStatus,
      SubscriptionStatus toStatus,
      String fromPlan,
      String toPlan,
      String note,
      String by,
      Instant at) {

    static ChangeResponse of(LocationBilling.BillingView.Change change) {
      return new ChangeResponse(
          change.fromStatus(),
          change.toStatus(),
          change.fromPlan(),
          change.toPlan(),
          change.note(),
          change.by(),
          change.at());
    }
  }

  /**
   * One location's plan and billing state, as its staff see it.
   *
   * @param locationId the location
   * @param name the location's name
   * @param plan the plan's name, left out when it has none
   * @param state what billing means for it now
   */
  @Schema(name = "LocationPlanStatus")
  record PlanStatusResponse(UUID locationId, String name, String plan, StateResponse state) {

    static PlanStatusResponse of(LocationBilling.LocationPlanStatus status) {
      return new PlanStatusResponse(
          status.locationId(), status.name(), status.plan(), StateResponse.of(status.state()));
    }
  }
}
