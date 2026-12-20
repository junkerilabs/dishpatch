package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.PlanCatalog;
import dev.manish.dishpatch.platform.domain.Plan;
import dev.manish.dishpatch.platform.domain.PlanErrorCode;
import dev.manish.dishpatch.platform.infrastructure.PlanRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

/**
 * The plans platform operators offer (KAN-162). Plans are global, so their changes go to the
 * application log with the operator; the operator audit log comes with the operator accounts.
 */
public class Plans implements PlanCatalog {

  private static final Logger LOG = LoggerFactory.getLogger(Plans.class);

  private static final String CODE_CONSTRAINT = "uq_plans_code";

  private final PlanRepository plans;

  /**
   * Creates the use cases.
   *
   * @param plans the plan table
   */
  public Plans(PlanRepository plans) {
    this.plans = plans;
  }

  /**
   * Every plan, offered or not.
   *
   * @return the plans by code
   */
  @Transactional(readOnly = true)
  public List<Plan> list() {
    return plans.findAllByOrderByCode();
  }

  /**
   * Adds a plan.
   *
   * @param operatorId the operator
   * @param code the plan's fixed name
   * @param terms its name, price and trial
   * @return the plan
   * @throws DomainException with {@code PLAN_CODE_TAKEN} when the code is used
   */
  @Transactional
  public Plan create(UUID operatorId, String code, Plan.Terms terms) {
    Plan saved = save(new Plan(code, terms));
    LOG.info("Operator {} created plan {}", operatorId, saved.getCode());
    return saved;
  }

  /**
   * Changes a plan's terms and whether it is offered.
   *
   * @param operatorId the operator
   * @param id the plan
   * @param precondition the version the operator read
   * @param terms the new terms
   * @param active whether it is offered
   * @return the plan after the change
   */
  @Transactional
  public Plan update(
      UUID operatorId, UUID id, IfMatch precondition, Plan.Terms terms, boolean active) {
    Plan plan = load(id);
    precondition.check(plan.getVersion());
    plan.change(terms);
    plan.offer(active);
    Plan saved = save(plan);
    LOG.info("Operator {} changed plan {}", operatorId, saved.getCode());
    return saved;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<PlanSummary> find(UUID id) {
    return plans.findById(id).map(Plans::summary);
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, PlanSummary> findAll(Collection<UUID> ids) {
    if (ids.isEmpty()) {
      return Map.of();
    }
    return plans.findByIdIn(ids).stream()
        .map(Plans::summary)
        .collect(Collectors.toMap(PlanSummary::id, Function.identity()));
  }

  private Plan load(UUID id) {
    return plans
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No plan %s".formatted(id)));
  }

  private Plan save(Plan plan) {
    try {
      return plans.saveAndFlush(plan);
    } catch (DataIntegrityViolationException e) {
      if (String.valueOf(e.getMessage()).contains(CODE_CONSTRAINT)) {
        throw new DomainException(
            PlanErrorCode.PLAN_CODE_TAKEN,
            "Plan code %s is already used".formatted(plan.getCode()));
      }
      throw e;
    }
  }

  private static PlanSummary summary(Plan plan) {
    return new PlanSummary(
        plan.getId(),
        plan.getCode(),
        plan.getTerms().name(),
        plan.getTerms().trialDays(),
        plan.isActive());
  }
}
