package dev.manish.dishpatch.order.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.order.domain.OrderSaved;
import dev.manish.dishpatch.order.infrastructure.SalesDayQueries;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Follows changes to orders of days that are over, such as a refund the next morning (KAN-186): the
 * day's summary is stale from the same transaction on, so reports read the orders until a task has
 * added the day up again. Today has no summary, so its orders cost nothing here.
 */
@Component
class SalesDayChanges {

  private final SalesDayQueries days;
  private final ReportRanges ranges;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the listener.
   *
   * @param days keeps the summaries
   * @param ranges knows each location's zone
   * @param scheduler schedules adding the day up again
   * @param clock decides which days are over
   */
  SalesDayChanges(
      SalesDayQueries days, ReportRanges ranges, SchedulerClient scheduler, Clock clock) {
    this.days = days;
    this.ranges = ranges;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Makes the order's day stale when it is over.
   *
   * @param order the saved order
   */
  @EventListener
  void onSaved(OrderSaved order) {
    Instant now = clock.instant();
    ZoneId zone = ranges.zoneOf(order.locationId());
    LocalDate day = order.placedAt().atZone(zone).toLocalDate();
    if (!day.isBefore(now.atZone(zone).toLocalDate())) {
      return;
    }
    days.lockAsStale(order.locationId(), zone, day);
    SalesDayTask task = SalesDayTask.of(order.locationId(), day);
    scheduler.scheduleIfNotExists(
        SalesDayTask.TASK.instance(task.instanceId()).data(task).scheduledTo(now));
  }
}
