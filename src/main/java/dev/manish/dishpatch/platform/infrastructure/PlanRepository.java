package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.Plan;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** The platform's plans. */
public interface PlanRepository extends Repository<Plan, UUID> {

  /**
   * Saves a plan and writes it now, so its version is known.
   *
   * @param plan the plan
   * @return the saved plan
   */
  Plan saveAndFlush(Plan plan);

  /**
   * Finds a plan.
   *
   * @param id the plan's id
   * @return the plan, or empty
   */
  Optional<Plan> findById(UUID id);

  /**
   * Every plan, by code.
   *
   * @return the plans
   */
  @BoundedResult("the platform offers a handful of plans, created by operators")
  List<Plan> findAllByOrderByCode();

  /**
   * The plans with the given ids.
   *
   * @param ids the ids
   * @return the plans found
   */
  @BoundedResult("at most one plan per id asked for, and callers ask for one page's worth")
  List<Plan> findByIdIn(Collection<UUID> ids);
}
