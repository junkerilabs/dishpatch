package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.identity.AuditTrail;
import dev.manish.dishpatch.identity.domain.AuditEntry;
import dev.manish.dishpatch.identity.infrastructure.AuditEntryRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;

/** Reads the current tenant's security audit log for its admins and for other modules. */
public class AuditLog implements AuditTrail {

  /** Newest first, with the id breaking ties between entries written in the same instant. */
  private static final Sort NEWEST_FIRST =
      Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

  private static final Instant EARLIEST = Instant.EPOCH;
  private static final Instant LATEST = Instant.parse("9999-01-01T00:00:00Z");

  /** What an operator does inside a restaurant (KAN-349). */
  private static final String OPERATOR_ACCESS_PREFIX = "OPERATOR_ACCESS_";

  private final AuditEntryRepository entries;
  private final AccountNames names;

  /**
   * Creates the reader.
   *
   * @param entries the audit table
   * @param names the operators' names
   */
  public AuditLog(AuditEntryRepository entries, AccountNames names) {
    this.entries = entries;
    this.names = names;
  }

  /**
   * Who an operator was and what they noted, for an entry about their work inside the restaurant.
   * The owner reads both there; an operator's other entries keep to the operator's id (KAN-311).
   *
   * @param entry an entry of the current tenant
   * @return the name and the note, or empty for any other entry
   */
  @Transactional(readOnly = true)
  public Optional<OperatorNote> operatorNote(AuditEntry entry) {
    if (!entry.getAction().startsWith(OPERATOR_ACCESS_PREFIX)) {
      return Optional.empty();
    }
    String name = entry.getActorId().flatMap(names::ofOperator).orElse(null);
    return Optional.of(new OperatorNote(name, entry.getDetail().orElse(null)));
  }

  /**
   * Pages the tenant's entries, newest first. The page's own sort is ignored, because the log is
   * only read in time order and the index serves that order.
   *
   * @param filter which entries to include
   * @param pageable the page number and size
   * @return one page of entries
   */
  @Transactional(readOnly = true)
  public Page<AuditEntry> search(Filter filter, Pageable pageable) {
    return entries.search(
        filter.action(),
        filter.actorId(),
        filter.from() != null ? filter.from() : EARLIEST,
        filter.to() != null ? filter.to() : LATEST,
        PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), NEWEST_FIRST));
  }

  @Override
  @Transactional(readOnly = true)
  public List<Entry> recent(String action, String targetType, String targetIdPrefix, int limit) {
    return entries
        .findForTargets(
            action, targetType, likePrefix(targetIdPrefix), PageRequest.of(0, limit, NEWEST_FIRST))
        .map(entry ->
            new Entry(entry.getCreatedAt(), entry.getActorId(), entry.getTargetId().orElseThrow()))
        .getContent();
  }

  /** A {@code like} pattern that matches the prefix literally, then anything after it. */
  static String likePrefix(String prefix) {
    return prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
  }

  /**
   * An operator's work inside the restaurant, as its owner reads it.
   *
   * @param operatorName who it was, or {@code null} when unknown
   * @param note why they came or how they left, or {@code null}
   */
  public record OperatorNote(@Nullable String operatorName, @Nullable String note) {}

  /**
   * Which entries to include. Every part is optional.
   *
   * @param action only this action, or {@code null}
   * @param actorId only entries by this user, or {@code null}
   * @param from only entries at or after this time, or {@code null}
   * @param to only entries before this time, or {@code null}
   */
  public record Filter(String action, UUID actorId, Instant from, Instant to) {}
}
