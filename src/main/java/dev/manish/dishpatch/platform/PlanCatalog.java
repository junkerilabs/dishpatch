package dev.manish.dishpatch.platform;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The platform's plans, as other modules read them (KAN-162). */
public interface PlanCatalog {

  /**
   * A plan.
   *
   * @param id the plan's id
   * @return the plan, or empty when there is none
   */
  Optional<PlanSummary> find(UUID id);

  /**
   * Several plans at once.
   *
   * @param ids the plans' ids
   * @return the plans found, by id
   */
  Map<UUID, PlanSummary> findAll(Collection<UUID> ids);

  /**
   * What another module may know of a plan.
   *
   * @param id the plan's id
   * @param code its fixed name
   * @param name its name people read
   * @param trialDays how long a new location's free trial lasts
   * @param active whether locations may be put on it
   * @param waivesDishpatchFee whether locations on it pay no Dishpatch fee (KAN-233)
   */
  record PlanSummary(
      UUID id,
      String code,
      String name,
      int trialDays,
      boolean active,
      boolean waivesDishpatchFee) {}
}
