package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.PlanCatalog;
import dev.manish.dishpatch.platform.domain.Plan;
import dev.manish.dishpatch.platform.domain.PlanErrorCode;
import dev.manish.dishpatch.platform.infrastructure.PlanRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * The plans platform operators offer (KAN-162). Plans are global, so their changes go to the
 * platform audit log with the operator.
 */
public class Plans implements PlanCatalog {

  private static final String CODE_CONSTRAINT = "uq_plans_code";

  private final PlanRepository plans;
  private final ApplicationEventPublisher audit;

  /**
   * Creates the use cases.
   *
   * @param plans the plan table
   * @param audit where audit events are published
   */
  public Plans(PlanRepository plans, ApplicationEventPublisher audit) {
    this.plans = plans;
    this.audit = audit;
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
    audit(operatorId, "PLAN_CREATED", saved);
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
    audit(operatorId, "PLAN_CHANGED", saved);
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

  private void audit(UUID operatorId, String action, Plan plan) {
    audit.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, operatorId, "plan", plan.getId().toString()));
  }

  private Plan save(Plan plan) {
    return UniqueConstraints.save(
        () -> plans.saveAndFlush(plan),
        CODE_CONSTRAINT,
        () ->
            new DomainException(
                PlanErrorCode.PLAN_CODE_TAKEN,
                "Plan code %s is already used".formatted(plan.getCode())));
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
