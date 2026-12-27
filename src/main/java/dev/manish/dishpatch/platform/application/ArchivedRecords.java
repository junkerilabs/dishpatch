package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.ArchivedRecord;
import dev.manish.dishpatch.platform.domain.TenantErrorCode;
import dev.manish.dishpatch.platform.infrastructure.ArchivedRecordRows;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Operators find a restaurant's archived records and put one back for a while (KAN-188). */
@Service
public class ArchivedRecords {

  private static final Logger LOG = LoggerFactory.getLogger(ArchivedRecords.class);

  private final TenantLifecycle tenants;
  private final ArchivedRecordRows rows;
  private final RecordArchiveProperties properties;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param tenants loads restaurants for operators
   * @param rows the archive
   * @param properties how long a restored record stays
   * @param events where audit events are published
   * @param clock the current time
   */
  public ArchivedRecords(
      TenantLifecycle tenants,
      ArchivedRecordRows rows,
      RecordArchiveProperties properties,
      ApplicationEventPublisher events,
      Clock clock) {
    this.tenants = tenants;
    this.rows = rows;
    this.properties = properties;
    this.events = events;
    this.clock = clock;
  }

  /**
   * A restaurant's archived records, newest first.
   *
   * @param tenantId the restaurant
   * @param filter which records
   * @param limit the most to return
   * @return the records
   * @throws DomainException with {@code NOT_FOUND} when there is no such restaurant
   */
  @Transactional(readOnly = true)
  public List<ArchivedRecord> list(UUID tenantId, ArchivedRecord.Filter filter, int limit) {
    return rows.list(tenants.load(tenantId).getId(), filter, limit);
  }

  /**
   * Puts a record back into the live tables, where the usual pages and reports find it until it is
   * archived again. A record that is back already stays longer.
   *
   * @param tenantId the restaurant
   * @param id the record
   * @return the record, with until when it is back
   * @throws DomainException with {@code NOT_FOUND} when the restaurant has no such record, or
   *     {@code ARCHIVED_RECORD_NOT_RESTORABLE} when something it names no longer exists
   */
  @Transactional
  public ArchivedRecord restore(UUID tenantId, UUID id) {
    ArchivedRecord archived = find(tenantId, id);
    try {
      rows.restore(tenantId, id, clock.instant().plus(properties.restoredFor()));
    } catch (DataIntegrityViolationException exception) {
      LOG.atWarn()
          .setMessage("Archived record not restored")
          .addKeyValue("archivedRecordId", id)
          .addKeyValue("reason", withoutData(exception))
          .log();
      throw new DomainException(
          TenantErrorCode.ARCHIVED_RECORD_NOT_RESTORABLE,
          "Something the record names, such as its customer or location, no longer exists");
    }
    events.publishEvent(
        new AuditEvent(
            "ARCHIVED_RECORD_RESTORED",
            AuditEvent.Outcome.SUCCESS,
            null,
            archived.kind().name().toLowerCase(Locale.ROOT),
            id.toString(),
            tenantId,
            archived.reference()));
    return find(tenantId, id);
  }

  private ArchivedRecord find(UUID tenantId, UUID id) {
    return rows.find(tenantId, id)
        .orElseThrow(() ->
            new DomainException(
                PlatformErrorCode.NOT_FOUND, "No archived record %s".formatted(id)));
  }

  /** PostgreSQL's first line names the rule that was broken; the next ones can quote the order. */
  private static String withoutData(DataIntegrityViolationException exception) {
    return String.valueOf(exception.getMostSpecificCause().getMessage())
        .lines()
        .findFirst()
        .orElse("");
  }
}
