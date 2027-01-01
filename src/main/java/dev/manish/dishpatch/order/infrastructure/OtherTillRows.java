package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.OtherTillEntry;
import dev.manish.dishpatch.order.domain.OtherTillEntry.Answer;
import dev.manish.dishpatch.order.domain.OtherTillEntry.Known;
import dev.manish.dishpatch.order.domain.OtherTillEntry.Report;
import dev.manish.dishpatch.order.domain.OtherTillEntry.State;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/** How far each order came on its way into the till that is not ours (KAN-439). */
@Repository
public class OtherTillRows {

  /**
   * The orders that are for that till. One that was brought here from it, or by a program beside
   * it, is in there already.
   */
  private static final String FOR_THAT_TILL =
      """
        FROM orders o
        LEFT JOIN other_till_entries e ON e.tenant_id = o.tenant_id AND e.order_id = o.id
       WHERE o.tenant_id = :tenantId AND o.location_id = :locationId AND o.placed_at >= :since
         AND o.channel <> 'OTHER_TILL'
         AND NOT EXISTS (SELECT 1 FROM devices d
                          WHERE d.tenant_id = o.tenant_id AND d.id = o.device_id
                            AND (d.kind = 'TILL_LINK' OR (d.kind = 'TILL' AND d.linked_at IS NOT NULL)))
         AND e.answer IS DISTINCT FROM 'RANG_IN'
      """;

  /**
   * Accepted by the restaurant, and paid if it was to be paid online or its guests sit at a table:
   * what they order changes until then.
   */
  private static final String TAKEN =
      """
      o.status NOT IN ('PENDING', 'CANCELLED')
           AND ((o.payment_method <> 'ONLINE' AND o.table_id IS NULL)
                OR o.payment_status NOT IN ('PENDING', 'FAILED'))
      """;

  /** From when an order can go in. Guests at a table sit for a while before they pay. */
  private static final String SINCE_WHEN =
      "(CASE WHEN o.table_id IS NULL THEN o.placed_at ELSE o.updated_at END)";

  private static final String FOR_PROGRAM =
      """
      SELECT o.id, o.version, e.state, e.other_number, e.reason, e.reported_at,
             coalesce(e.answer = 'SEND', false) AS checked
      %s
         AND (((e.order_id IS NULL AND %s > :late OR e.answer = 'SEND') AND %s)
              OR (e.state IN ('IN', 'FOLLOW_UP') AND e.order_version <> o.version))
       ORDER BY o.placed_at, o.id
       FETCH FIRST :limit ROWS ONLY
      """
          .formatted(FOR_THAT_TILL, SINCE_WHEN, TAKEN);

  private static final String FOR_PERSON =
      """
      SELECT o.id, o.version, e.state, e.other_number, e.reason, e.reported_at, false AS checked
      %s
         AND e.answer IS NULL
         AND (e.state = 'FOLLOW_UP'
              OR ((e.state IN ('FAILED', 'HELD') OR (e.order_id IS NULL AND %s <= :late))
                  AND %s))
       ORDER BY o.placed_at, o.id
       FETCH FIRST :limit ROWS ONLY
      """
          .formatted(FOR_THAT_TILL, SINCE_WHEN, TAKEN);

  private static final String KNOWN =
      """
      SELECT e.state, e.other_number, e.answer
        FROM orders o
        LEFT JOIN other_till_entries e ON e.tenant_id = o.tenant_id AND e.order_id = o.id
       WHERE o.tenant_id = :tenantId AND o.location_id = :locationId AND o.id = :orderId
      """;

  // Two writers of one order's row take turns here, before either reads it.
  private static final String TURN =
      """
      SELECT id FROM orders
       WHERE tenant_id = :tenantId AND location_id = :locationId AND id = :orderId
         FOR NO KEY UPDATE
      """;

  private static final String REPORT =
      """
      INSERT INTO other_till_entries
             (id, tenant_id, location_id, order_id, state, other_number, reason, order_version,
              reported_at)
      VALUES (:id, :tenantId, :locationId, :orderId, :state, :otherNumber, :reason, :version, :now)
      ON CONFLICT (tenant_id, order_id) DO UPDATE
         SET state = excluded.state,
             other_number = coalesce(excluded.other_number, other_till_entries.other_number),
             reason = excluded.reason, order_version = excluded.order_version,
             reported_at = excluded.reported_at,
             answer = NULL, answered_by = NULL, answered_at = NULL
       WHERE other_till_entries.tenant_id = :tenantId
      """;

  private static final String ANSWER =
      """
      INSERT INTO other_till_entries
             (id, tenant_id, location_id, order_id, answer, answered_by, answered_at)
      VALUES (:id, :tenantId, :locationId, :orderId, :answer, :answeredBy, :now)
      ON CONFLICT (tenant_id, order_id) DO UPDATE
         SET answer = excluded.answer, answered_by = excluded.answered_by,
             answered_at = excluded.answered_at
       WHERE other_till_entries.tenant_id = :tenantId
      """;

  private static final String DONE =
      """
      UPDATE other_till_entries SET state = 'IN', reason = NULL
       WHERE tenant_id = :tenantId AND location_id = :locationId AND order_id = :orderId
         AND state = 'FOLLOW_UP'
      """;

  private static final String LOCATION_ID = "locationId";
  private static final String ORDER_ID = "orderId";

  private final TenantJdbc jdbc;

  /**
   * Creates the rows.
   *
   * @param jdbc SQL for the current tenant
   */
  OtherTillRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The orders that still have to go in, or that changed since they did, the oldest first.
   *
   * @param locationId the location
   * @param times what is too old to go in, and what is not looked at
   * @param limit the most to return
   * @return the orders
   */
  @BoundedResult("at most the limit asked for")
  public List<OtherTillEntry> forProgram(UUID locationId, Times times, int limit) {
    return jdbc.sql(FOR_PROGRAM)
        .param(LOCATION_ID, locationId)
        .param("since", times.since().atOffset(ZoneOffset.UTC))
        .param("late", times.late().atOffset(ZoneOffset.UTC))
        .param("limit", limit)
        .query(OtherTillRows::entry)
        .list();
  }

  /**
   * The orders that wait for a person, the oldest first.
   *
   * @param locationId the location
   * @param times what is too old to go in by itself, and what is not looked at
   * @param limit the most to return
   * @return the orders
   */
  @BoundedResult("at most the limit asked for")
  public List<OtherTillEntry> forPerson(UUID locationId, Times times, int limit) {
    return jdbc.sql(FOR_PERSON)
        .param(LOCATION_ID, locationId)
        .param("since", times.since().atOffset(ZoneOffset.UTC))
        .param("late", times.late().atOffset(ZoneOffset.UTC))
        .param("limit", limit)
        .query(OtherTillRows::entry)
        .list();
  }

  /**
   * An order's row as it is, held until the transaction ends.
   *
   * @param locationId the location
   * @param orderId the order
   * @return the row, with nothing known when there is none yet, or empty for no such order
   */
  public Optional<Known> lock(UUID locationId, UUID orderId) {
    jdbc.sql(TURN)
        .param(LOCATION_ID, locationId)
        .param(ORDER_ID, orderId)
        .query(UUID.class)
        .optional();
    return jdbc.sql(KNOWN)
        .param(LOCATION_ID, locationId)
        .param(ORDER_ID, orderId)
        .query((row, number) ->
            new Known(
                state(row),
                Optional.ofNullable(row.getString("other_number")),
                Optional.ofNullable(row.getString("answer")).map(Answer::valueOf)))
        .optional();
  }

  /**
   * Keeps what the program said of an order. It ends what a person had answered before.
   *
   * @param locationId the location
   * @param orderId the order
   * @param report what it said
   * @param now the time
   */
  public void report(UUID locationId, UUID orderId, Report report, Instant now) {
    jdbc.sql(REPORT)
        .param("id", UUID.randomUUID())
        .param(LOCATION_ID, locationId)
        .param(ORDER_ID, orderId)
        .param("state", report.state().name())
        .param("otherNumber", report.otherNumber().orElse(null), Types.VARCHAR)
        .param("reason", report.reason().orElse(null), Types.VARCHAR)
        .param("version", report.version())
        .param("now", now.atOffset(ZoneOffset.UTC))
        .update();
  }

  /**
   * Keeps what a person answered.
   *
   * @param locationId the location
   * @param orderId the order
   * @param answer the answer
   * @param answeredBy who, or null for whoever is beside the other till
   * @param now the time
   */
  public void answer(
      UUID locationId, UUID orderId, Answer answer, @Nullable UUID answeredBy, Instant now) {
    jdbc.sql(ANSWER)
        .param("id", UUID.randomUUID())
        .param(LOCATION_ID, locationId)
        .param(ORDER_ID, orderId)
        .param("answer", answer.name())
        .param("answeredBy", answeredBy, Types.OTHER)
        .param("now", now.atOffset(ZoneOffset.UTC))
        .update();
  }

  /**
   * Keeps that a person did what was left to do in that till. The order is in there as before, so a
   * later change is news again.
   *
   * @param locationId the location
   * @param orderId the order
   */
  public void done(UUID locationId, UUID orderId) {
    jdbc.sql(DONE).param(LOCATION_ID, locationId).param(ORDER_ID, orderId).update();
  }

  private static OtherTillEntry entry(ResultSet row, int number) throws SQLException {
    OffsetDateTime reportedAt = row.getObject("reported_at", OffsetDateTime.class);
    return new OtherTillEntry(
        row.getObject("id", UUID.class),
        row.getLong("version"),
        state(row),
        Optional.ofNullable(row.getString("other_number")),
        Optional.ofNullable(row.getString("reason")),
        Optional.ofNullable(reportedAt).map(OffsetDateTime::toInstant),
        row.getBoolean("checked"));
  }

  private static Optional<State> state(ResultSet row) throws SQLException {
    return Optional.ofNullable(row.getString("state")).map(State::valueOf);
  }

  /**
   * Which orders count.
   *
   * @param since an order placed earlier is not looked at
   * @param late an order placed by then waits for a person instead of going in by itself
   */
  public record Times(Instant since, Instant late) {}
}
