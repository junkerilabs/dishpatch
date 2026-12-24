package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.RestaurantSummary;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant.ReasonKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The console's restaurant lists as operators see them (KAN-320). */
final class RestaurantResponses {

  private RestaurantResponses() {}

  /**
   * A restaurant in the list.
   *
   * @param id the tenant id
   * @param slug the fixed short name
   * @param name the name people read
   * @param status whether its requests are served
   * @param createdAt when it was opened
   * @param updatedAt when it last changed
   * @param locations how many open locations it has
   * @param plans the plans its open locations are on, by name; empty when none has one
   * @param mixedPlans whether its open locations differ in their plan, one without a plan included
   * @param domain its main domain: the oldest verified one, or else the oldest; absent for none
   * @param payoutsEnabled whether every open location can be paid out
   * @param ordersLast30Days its orders in the last 30 days, without cancelled ones and online ones
   *     that were never paid
   */
  record TenantSummaryResponse(
      UUID id,
      String slug,
      String name,
      TenantStatus status,
      Instant createdAt,
      Instant updatedAt,
      int locations,
      List<TenantPlanResponse> plans,
      boolean mixedPlans,
      MainDomainResponse domain,
      boolean payoutsEnabled,
      long ordersLast30Days) {

    static TenantSummaryResponse of(RestaurantSummary restaurant) {
      return new TenantSummaryResponse(
          restaurant.id(),
          restaurant.slug(),
          restaurant.name(),
          restaurant.status(),
          restaurant.createdAt(),
          restaurant.updatedAt(),
          restaurant.locations(),
          restaurant.plans().stream()
              .map(plan -> new TenantPlanResponse(plan.id(), plan.name()))
              .toList(),
          restaurant.mixedPlans(),
          restaurant
              .domain()
              .map(domain -> new MainDomainResponse(domain.name(), domain.verified()))
              .orElse(null),
          restaurant.payoutsEnabled(),
          restaurant.ordersLast30Days());
    }
  }

  /**
   * A plan one of the restaurant's locations is on.
   *
   * @param id the plan
   * @param name its name
   */
  record TenantPlanResponse(UUID id, String name) {}

  /**
   * A restaurant's main domain.
   *
   * @param name the host name
   * @param verified whether it routes requests
   */
  record MainDomainResponse(String name, boolean verified) {}

  /**
   * A restaurant that needs an operator.
   *
   * @param id the tenant id
   * @param slug the fixed short name
   * @param name the name people read
   * @param waitingSince when its oldest reason began
   * @param reasons what it waits for, oldest first
   */
  record WaitingTenantResponse(
      UUID id,
      String slug,
      String name,
      Instant waitingSince,
      List<WaitingReasonResponse> reasons) {

    static WaitingTenantResponse of(WaitingRestaurant restaurant) {
      return new WaitingTenantResponse(
          restaurant.id(),
          restaurant.slug(),
          restaurant.name(),
          restaurant.waitingSince(),
          restaurant.reasons().stream()
              .map(reason ->
                  new WaitingReasonResponse(reason.kind(), reason.since(), reason.subject()))
              .toList());
    }
  }

  /**
   * One thing a restaurant waits for.
   *
   * @param reason why
   * @param since when it began
   * @param subject the domain, the location's name, or the owner who sent the design request
   */
  record WaitingReasonResponse(ReasonKind reason, Instant since, String subject) {}
}
