package dev.manish.dishpatch.platform.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A restaurant in the console's list (KAN-320), with what an operator looks for first.
 *
 * @param id the tenant id
 * @param slug the fixed short name
 * @param name the name people read
 * @param status whether its requests are served
 * @param createdAt when it was opened
 * @param updatedAt when it last changed
 * @param locations how many open locations it has
 * @param plans the plans its open locations are on, by name; empty when none has one
 * @param locationsWithoutPlan how many open locations have no plan
 * @param mainDomain its main domain, or nothing while it has none; read it with {@link #domain()}
 * @param locationsWithoutPayouts how many open locations cannot be paid out
 * @param ordersLast30Days the orders its locations took in the last 30 days, archived locations'
 *     included, without cancelled ones and online ones that were never paid
 */
public record RestaurantSummary(
    UUID id,
    String slug,
    String name,
    TenantStatus status,
    Instant createdAt,
    Instant updatedAt,
    int locations,
    List<PlanName> plans,
    int locationsWithoutPlan,
    List<MainDomain> mainDomain,
    int locationsWithoutPayouts,
    long ordersLast30Days) {

  /** Copies the lists. */
  public RestaurantSummary {
    plans = List.copyOf(plans);
    mainDomain = List.copyOf(mainDomain);
  }

  /**
   * Its main domain.
   *
   * @return the domain, or empty when it has none
   */
  public Optional<MainDomain> domain() {
    return mainDomain.stream().findFirst();
  }

  /**
   * Whether its open locations differ in their plan, a location without one included.
   *
   * @return true when one plan cannot speak for the restaurant
   */
  public boolean mixedPlans() {
    return plans.size() > 1 || (plans.size() == 1 && locationsWithoutPlan > 0);
  }

  /**
   * Whether every open location can be paid out.
   *
   * @return false while one cannot, or while there is none
   */
  public boolean payoutsEnabled() {
    return locations > 0 && locationsWithoutPayouts == 0;
  }

  /**
   * A plan.
   *
   * @param id the plan
   * @param name its name
   */
  public record PlanName(UUID id, String name) {}

  /**
   * The domain that speaks for a restaurant: its oldest verified one, or else its oldest one.
   *
   * @param name the host name
   * @param verified whether it routes requests
   */
  public record MainDomain(String name, boolean verified) {}
}
