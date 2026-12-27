package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.ActivityEntry;
import dev.manish.dishpatch.platform.domain.ActivityFilter;
import dev.manish.dishpatch.platform.infrastructure.ActivityLogRows;
import dev.manish.dishpatch.shared.persistence.ReportTransaction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The console's activity log (KAN-163): what operators, restaurants' people and the system did,
 * across every restaurant, as pages and as an export that is itself in the log.
 */
@Service
public class ActivityLog {

  /** The most events an export holds. */
  public static final int EXPORT_ROWS = 50_000;

  private final ActivityLogRows rows;
  private final ApplicationEventPublisher events;

  /**
   * Creates the reader.
   *
   * @param rows reads both audit logs
   * @param events records exports
   */
  public ActivityLog(ActivityLogRows rows, ApplicationEventPublisher events) {
    this.rows = rows;
    this.events = events;
  }

  /**
   * The newest events.
   *
   * @param filter which events
   * @param limit the most to return
   * @return the events, newest first
   */
  @Transactional(readOnly = true)
  public List<ActivityEntry> newest(ActivityFilter filter, int limit) {
    return rows.newest(filter, limit);
  }

  /**
   * The events that follow the last one of a page, going back in time.
   *
   * @param filter which events
   * @param at that event's time
   * @param id that event
   * @param limit the most to return
   * @return the events, newest first
   */
  @Transactional(readOnly = true)
  public List<ActivityEntry> after(ActivityFilter filter, Instant at, UUID id, int limit) {
    return rows.after(filter, at, id, limit);
  }

  /**
   * Records an export before any of it is written, with the filters it was made with.
   *
   * @param filter which events it holds
   */
  @Transactional
  public void beginExport(ActivityFilter filter) {
    events.publishEvent(
        new AuditEvent(
            "ACTIVITY_LOG_EXPORTED",
            AuditEvent.Outcome.SUCCESS,
            null,
            "activity_log",
            null,
            filter.tenantId(),
            describe(filter)));
  }

  /**
   * Hands an export's events to a consumer, newest first: at most {@value #EXPORT_ROWS} and one
   * more, which tells the caller that some are left out.
   *
   * @param filter which events
   * @param entries takes each event
   */
  @ReportTransaction
  public void eachForExport(ActivityFilter filter, Consumer<ActivityEntry> entries) {
    rows.each(filter, EXPORT_ROWS + 1, entries);
  }

  private static String describe(ActivityFilter filter) {
    String used =
        Stream.of(
                part("person", filter.actorId()),
                part("done by", filter.actorKind()),
                part("action", filter.action()),
                part("from", filter.from()),
                part("to", filter.to()),
                part("text", filter.text()))
            .filter(Objects::nonNull)
            .collect(Collectors.joining(", "));
    return used.isEmpty() ? "Everything" : "Only %s".formatted(used);
  }

  private static String part(String name, Object value) {
    return value == null ? null : "%s %s".formatted(name, value);
  }
}
