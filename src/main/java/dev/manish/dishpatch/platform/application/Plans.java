package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.PlanCatalog;
import dev.manish.dishpatch.platform.domain.Plan;
import dev.manish.dishpatch.platform.domain.PlanErrorCode;
import dev.manish.dishpatch.platform.infrastructure.PlanRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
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
 * platform's audit log.
 */
public class Plans implements PlanCatalog {

  private static final String CODE_CONSTRAINT = "uq_plans_code";

  private final PlanRepository plans;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use cases.
   *
   * @param plans the plan table
   * @param events where audit events are published
   */
  public Plans(PlanRepository plans, ApplicationEventPublisher events) {
    this.plans = plans;
    this.events = events;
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
   * @param waivesDishpatchFee whether locations on it pay no Dishpatch fee
   * @return the plan
   * @throws DomainException with {@code PLAN_CODE_TAKEN} when the code is used
   */
  @Transactional
  public Plan create(
      UUID operatorId, String code, Plan.Terms terms, boolean waivesDishpatchFee) {
    Plan saved = save(new Plan(code, terms, waivesDishpatchFee));
    audit(
        "PLAN_CREATED",
        operatorId,
        saved,
        "%s: %s%s"
            .formatted(
                saved.getTerms().name(),
                shown(saved.getTerms()),
                waivesDishpatchFee ? ", no Dishpatch fee" : ""));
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
    Plan.Terms before = plan.getTerms();
    boolean offered = plan.isActive();
    plan.change(terms);
    plan.offer(active);
    Plan saved = save(plan);
    audit(
        "PLAN_CHANGED",
        operatorId,
        saved,
        new ChangeSummary()
            .add("Name", before.name(), saved.getTerms().name())
            .add("Price and trial", shown(before), shown(saved.getTerms()))
            .add("Offered", offered, active)
            .text());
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

  private static String shown(Plan.Terms terms) {
    return "%s %s, %d trial days"
        .formatted(terms.price().toPlainString(), terms.currency(), terms.trialDays());
  }

  private void audit(String action, UUID operatorId, Plan plan, String detail) {
    events.publishEvent(
        new AuditEvent(
                action, AuditEvent.Outcome.SUCCESS, operatorId, "plan", plan.getId().toString())
            .withDetail(detail));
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
        plan.isActive(),
        plan.waivesDishpatchFee());
  }
}
