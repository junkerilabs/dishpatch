package dev.manish.dishpatch.platform.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.platform.domain.PlatformFeeTier;
import dev.manish.dishpatch.platform.domain.ProcessingRate;
import dev.manish.dishpatch.platform.domain.ProcessingRate.LocationRef;
import dev.manish.dishpatch.platform.infrastructure.PlatformFeeTierRepository;
import dev.manish.dishpatch.platform.infrastructure.ProcessingRateRepository;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Limit;

/**
 * Records, as the system's own events, the fees that take effect on their date (KAN-163). The task
 * depends only on the fee tables, never on {@code SchedulerClient}, because db-scheduler builds its
 * scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
class FeeStarts {

  /**
   * Records one fee's start.
   *
   * @param tiers the fee tiers
   * @param rates the processing rates
   * @param events publishes audit events
   * @return the task
   */
  @Bean
  OneTimeTask<FeeStart> feeStartTask(
      PlatformFeeTierRepository tiers,
      ProcessingRateRepository rates,
      ApplicationEventPublisher events) {
    return Tasks.oneTime(FeeStart.TASK)
        .onFailure(SideEffectRetries.<FeeStart>retryThenKeep())
        .execute((instance, context) -> {
          FeeStart start = instance.getData();
          if (start.kind() == FeeStart.Kind.TIER) {
            tiers
                .findById(start.rowId())
                .filter(tier -> start.isStartOf(tier))
                .ifPresent(tier -> publish(events, tier.getLocation(), tierStarted(tier, tiers)));
          } else {
            rates
                .findById(start.rowId())
                .filter(rate -> start.isStartOf(rate))
                .ifPresent(rate -> publish(events, rate.getLocation(), rateStarted(rate)));
          }
        });
  }

  private static AuditEvent tierStarted(PlatformFeeTier tier, PlatformFeeTierRepository tiers) {
    return tier.getLocation()
        .map(location ->
            event("LOCATION_FEE_TIERS_STARTED", "location_fee_tiers", location.locationId())
                .withDetail(
                    "Now %s"
                        .formatted(
                            FeeText.table(
                                tiers
                                    .findLocationSchedule(
                                        location.tenantId(),
                                        location.locationId(),
                                        tier.getCurrency(),
                                        tier.getEffectiveFrom(),
                                        Limit.of(PlatformFees.MAX_LISTED))
                                    .stream()
                                    .flatMap(PlatformFees::asFeeTier)
                                    .toList()))))
        .orElseGet(() ->
            event("PLATFORM_FEE_TIER_STARTED", PlatformFees.TIER, tier.getId())
                .withDetail(
                    "Now %s".formatted(FeeText.table(PlatformFees.asFeeTier(tier).toList()))));
  }

  private static AuditEvent rateStarted(ProcessingRate rate) {
    return event("PROCESSING_RATE_STARTED", PlatformFees.RATE, rate.getId())
        .withDetail(
            "%s: now %s"
                .formatted(PlatformFees.appliesTo(rate), FeeText.processing(rate.getFee())));
  }

  private static AuditEvent event(String action, String targetType, Object targetId) {
    return new AuditEvent(
        action, AuditEvent.Outcome.SUCCESS, null, targetType, targetId.toString());
  }

  /** A location's fee starts in its restaurant's log, and a platform-wide one in the platform's. */
  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private static void publish(
      ApplicationEventPublisher events, Optional<LocationRef> location, AuditEvent event) {
    if (location.isEmpty()) {
      events.publishEvent(event);
      return;
    }
    try (TenantContext.Scope scope = TenantContext.open(location.get().tenantId())) {
      events.publishEvent(event);
    }
  }
}
