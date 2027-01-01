package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.PhoneCall;
import dev.manish.dishpatch.order.domain.PhoneCall.NameSource;
import dev.manish.dishpatch.order.domain.PhoneCall.TakenOrder;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.persistence.SqlFilters;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

/** The calls to a location's phone line, and whether it keeps them. */
@Repository
public class PhoneCallRows {

  /**
   * How far apart two reports of the same ring come, from two tills whose clocks differ a little.
   */
  static final Duration SAME_RING = Duration.ofSeconds(15);

  /** Nobody talks longer than this, so a later report is about another call. */
  static final Duration LONGEST_CALL = Duration.ofHours(4);

  private static final String ACTIVE =
      """
      SELECT active FROM caller_id_settings
       WHERE tenant_id = :tenantId AND location_id = :locationId
      """;

  private static final String SWITCH =
      """
      INSERT INTO caller_id_settings (id, tenant_id, location_id, active)
      SELECT :id, l.tenant_id, l.id, :active
        FROM locations l WHERE l.tenant_id = :tenantId AND l.id = :locationId
      ON CONFLICT (tenant_id, location_id) DO UPDATE SET active = EXCLUDED.active
      """;

  // A caller who hung up and rang again made another call, however soon.
  private static final String SAME_CALL =
      """
      SELECT id FROM phone_calls
       WHERE tenant_id = :tenantId AND location_id = :locationId
         AND phone IS NOT DISTINCT FROM CAST(:phone AS text)
         AND line IS NOT DISTINCT FROM CAST(:line AS text)
         AND started_at BETWEEN :from AND :to
         AND (ended_at IS NULL OR ended_at > :at)
       ORDER BY started_at DESC
       FETCH FIRST 1 ROW ONLY
      """;

  // What says that a call ended may leave out whose it was.
  private static final String CALL_ON_LINE =
      """
      SELECT id FROM phone_calls
       WHERE tenant_id = :tenantId AND location_id = :locationId
         AND (CAST(:phone AS text) IS NULL OR phone = :phone)
         AND line IS NOT DISTINCT FROM CAST(:line AS text)
         AND started_at BETWEEN :from AND :to
       ORDER BY started_at DESC
       FETCH FIRST 1 ROW ONLY
      """;

  private static final String RANG =
      """
      INSERT INTO phone_calls (id, tenant_id, location_id, phone, caller_name, line, started_at)
      SELECT :id, l.tenant_id, l.id, :phone, :name, :line, :at
        FROM locations l WHERE l.tenant_id = :tenantId AND l.id = :locationId
      """;

  private static final String ANSWERED =
      """
      UPDATE phone_calls SET answered_at = :at
       WHERE tenant_id = :tenantId AND id = :id AND answered_at IS NULL AND ended_at IS NULL
      """;

  private static final String ENDED =
      """
      UPDATE phone_calls SET ended_at = :at
       WHERE tenant_id = :tenantId AND id = :id AND ended_at IS NULL
      """;

  private static final String SETTLE =
      """
      UPDATE phone_calls SET settled_at = :at
       WHERE tenant_id = :tenantId AND location_id = :locationId AND id = :id
         AND answered_at IS NULL AND ended_at IS NOT NULL AND settled_at IS NULL
      """;

  // Somebody spoke to them since, so the calls they made before need no call back.
  private static final String SETTLE_EARLIER =
      """
      UPDATE phone_calls m SET settled_at = :at
        FROM phone_calls c
       WHERE c.tenant_id = :tenantId AND c.id = :id
         AND m.tenant_id = :tenantId AND m.location_id = c.location_id AND m.phone = c.phone
         AND m.started_at <= c.started_at
         AND m.answered_at IS NULL AND m.ended_at IS NOT NULL AND m.settled_at IS NULL
      """;

  // Staff who take an order while the call is on have picked it up, whatever the line tells.
  private static final String TAKE_ORDER =
      """
      UPDATE phone_calls c
         SET order_id = o.id,
             answered_at = CASE WHEN c.ended_at IS NULL THEN COALESCE(c.answered_at, c.started_at)
                                ELSE c.answered_at END
        FROM orders o
       WHERE c.tenant_id = :tenantId AND c.location_id = :locationId AND c.id = :id
         AND o.tenant_id = :tenantId AND o.location_id = :locationId AND o.id = :orderId
      """;

  /** The calls with who made them, for {@link SqlFilters} to narrow. */
  private static final String CALLS =
      """
      SELECT * FROM (
        SELECT c.id, c.phone, c.line, c.started_at, c.answered_at, c.ended_at, c.settled_at,
               c.order_id, t.order_number, t.total, t.currency,
               (SELECT count(*) FROM orders p
                 WHERE p.tenant_id = c.tenant_id AND p.location_id = c.location_id
                   AND p.guest_phone = c.phone AND p.status <> 'CANCELLED') AS caller_orders,
               COALESCE(s.name, g.guest_name, c.caller_name) AS name,
               CASE WHEN s.name IS NOT NULL THEN 'SAVED'
                    WHEN g.guest_name IS NOT NULL THEN 'ORDER'
                    WHEN c.caller_name IS NOT NULL THEN 'PHONE_COMPANY' END AS name_source
          FROM phone_calls c
          LEFT JOIN orders t ON t.tenant_id = c.tenant_id AND t.id = c.order_id
          LEFT JOIN phone_customers s
            ON s.tenant_id = c.tenant_id AND s.location_id = c.location_id AND s.phone = c.phone
          LEFT JOIN orders g
            ON g.tenant_id = c.tenant_id
           AND g.id = (SELECT o.id FROM orders o
                        WHERE o.tenant_id = c.tenant_id AND o.location_id = c.location_id
                          AND o.guest_phone = c.phone AND o.guest_name IS NOT NULL
                        ORDER BY o.placed_at DESC
                        FETCH FIRST 1 ROW ONLY)
         WHERE c.tenant_id = :tenantId AND c.location_id = :locationId) c
       WHERE TRUE\
      """;

  private static final String NEWEST_FIRST =
      """

       ORDER BY started_at DESC, id
       FETCH FIRST :limit ROWS ONLY
      """;

  /** A call that nobody picked up and nobody called back. */
  private static final String WAITS =
      "started_at >= :missedSince AND answered_at IS NULL AND ended_at IS NOT NULL"
          + " AND settled_at IS NULL";

  private static final String COUNT_WAITING =
      "SELECT count(*) FROM phone_calls WHERE tenant_id = :tenantId AND location_id = :locationId"
          + " AND "
          + WAITS;

  private static final String NUMBERS =
      """
      SELECT DISTINCT guest_phone FROM orders
       WHERE tenant_id = :tenantId AND guest_email = :email AND guest_phone IS NOT NULL
      """;

  private static final String ERASE =
      "DELETE FROM phone_calls WHERE tenant_id = :tenantId AND phone IN (:phones)";

  private static final String LOCATION_ID = "locationId";
  private static final String PHONE = "phone";
  private static final String LINE = "line";
  private static final String AT = "at";

  private final TenantJdbc jdbc;

  PhoneCallRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Whether the location keeps its calls.
   *
   * @param locationId the location
   * @return true once a manager switched it on
   */
  public boolean active(UUID locationId) {
    return isActive(ACTIVE, locationId);
  }

  /**
   * Whether the location keeps its calls, making other reports for it wait until this one is saved.
   *
   * @param locationId the location
   * @return true once a manager switched it on
   */
  public boolean lockActive(UUID locationId) {
    return isActive(ACTIVE.concat(" FOR UPDATE"), locationId);
  }

  /**
   * Switches caller ID on or off.
   *
   * @param locationId the location
   * @param active whether the location keeps its calls
   */
  public void activate(UUID locationId, boolean active) {
    jdbc.sql(SWITCH)
        .param("id", UUID.randomUUID())
        .param(LOCATION_ID, locationId)
        .param("active", active)
        .update();
  }

  /**
   * The call that a ring belongs to, when it was reported before.
   *
   * @param ring where, who and when
   * @return the call
   */
  public Optional<UUID> sameRing(Heard ring) {
    return heard(SAME_CALL, ring, ring.at().minus(SAME_RING))
        .param(AT, time(ring.at()))
        .query(UUID.class)
        .optional();
  }

  /**
   * The latest call on a line that somebody picked up, or that ended.
   *
   * @param heard where, when, and who when known
   * @return the call, or empty when its ring was never reported
   */
  public Optional<UUID> onLine(Heard heard) {
    return heard(CALL_ON_LINE, heard, heard.at().minus(LONGEST_CALL)).query(UUID.class).optional();
  }

  /**
   * Adds a call.
   *
   * @param ring where, who and when
   * @param name what the phone company calls them
   * @return the call
   */
  public UUID add(Heard ring, Optional<String> name) {
    UUID id = UUID.randomUUID();
    jdbc.sql(RANG)
        .param("id", id)
        .param(LOCATION_ID, ring.locationId())
        .param(PHONE, ring.phone().orElse(null), Types.VARCHAR)
        .param("name", name.orElse(null), Types.VARCHAR)
        .param(LINE, ring.line().orElse(null), Types.VARCHAR)
        .param(AT, time(ring.at()))
        .update();
    return id;
  }

  /**
   * Notes that somebody picked up.
   *
   * @param id the call
   * @param at when
   * @return false when that was known, or the call is over
   */
  public boolean answered(UUID id, Instant at) {
    return jdbc.sql(ANSWERED).param("id", id).param(AT, time(at)).update() > 0;
  }

  /**
   * Notes that a call ended.
   *
   * @param id the call
   * @param at when
   * @return false when that was known
   */
  public boolean ended(UUID id, Instant at) {
    return jdbc.sql(ENDED).param("id", id).param(AT, time(at)).update() > 0;
  }

  /**
   * Notes that nobody has to call back.
   *
   * @param locationId the location
   * @param id the call
   * @param at when
   */
  public void settle(UUID locationId, UUID id, Instant at) {
    jdbc.sql(SETTLE).param(LOCATION_ID, locationId).param("id", id).param(AT, time(at)).update();
  }

  /**
   * Notes that nobody has to call back for what a caller missed up to a call, that one included.
   *
   * @param id the call
   * @param at when
   */
  public void settleUpTo(UUID id, Instant at) {
    jdbc.sql(SETTLE_EARLIER).param("id", id).param(AT, time(at)).update();
  }

  /**
   * Notes the order taken from a call.
   *
   * @param locationId the location of both
   * @param id the call
   * @param orderId the order
   * @return false when the location has no such call or order
   */
  public boolean takeOrder(UUID locationId, UUID id, UUID orderId) {
    return jdbc.sql(TAKE_ORDER)
            .param(LOCATION_ID, locationId)
            .param("id", id)
            .param("orderId", orderId)
            .update()
        > 0;
  }

  /**
   * One call.
   *
   * @param locationId the location
   * @param id the call
   * @return the call, or empty when the location has no such call
   */
  public Optional<PhoneCall> find(UUID locationId, UUID id) {
    SqlFilters filters = new SqlFilters();
    filters.add(id, "id = :id", "id");
    return list(locationId, filters, 1).stream().findFirst();
  }

  /**
   * The latest calls from a number.
   *
   * @param locationId the location
   * @param phone the number
   * @param limit the most to return
   * @return the calls, newest first
   */
  @BoundedResult("at most the limit asked for")
  public List<PhoneCall> from(UUID locationId, String phone, int limit) {
    SqlFilters filters = new SqlFilters();
    filters.add(phone, "phone = :phone", PHONE);
    return list(locationId, filters, limit);
  }

  /**
   * The latest calls.
   *
   * @param locationId the location
   * @param search which ones
   * @param limit the most to return
   * @return the calls, newest first
   */
  @BoundedResult("at most the limit asked for")
  public List<PhoneCall> latest(UUID locationId, CallSearch search, int limit) {
    SqlFilters filters = new SqlFilters();
    search.from().ifPresent(from -> filters.add(time(from), "started_at >= :from", "from"));
    search
        .before()
        .ifPresent(before -> filters.add(time(before), "started_at < :before", "before"));
    search.waitingSince().ifPresent(since -> filters.add(time(since), WAITS, "missedSince"));
    search
        .caller()
        .ifPresent(caller ->
            filters.add(
                "(lower(name) LIKE :name ESCAPE '\\' OR phone LIKE :digits)",
                Map.of("name", caller.name(), "digits", caller.digits())));
    return list(locationId, filters, limit);
  }

  /**
   * How many callers' calls wait for somebody to call back.
   *
   * @param locationId the location
   * @param since only calls from then on
   * @return the count
   */
  public int waiting(UUID locationId, Instant since) {
    return jdbc.sql(COUNT_WAITING)
        .param(LOCATION_ID, locationId)
        .param("missedSince", time(since))
        .query(Integer.class)
        .single();
  }

  /**
   * The phone numbers a customer gave with their orders.
   *
   * @param email the customer's email
   * @return the numbers
   */
  @BoundedResult("the numbers one person gave")
  public List<String> numbersOf(String email) {
    return jdbc.sql(NUMBERS).param("email", email).query(String.class).list();
  }

  /**
   * Deletes the calls from some numbers, at every location.
   *
   * @param phones the numbers, at least one
   */
  public void erase(List<String> phones) {
    jdbc.sql(ERASE).param("phones", phones).update();
  }

  private List<PhoneCall> list(UUID locationId, SqlFilters filters, int limit) {
    return jdbc.sql(CALLS + filters.where() + NEWEST_FIRST)
        .param(LOCATION_ID, locationId)
        .param("limit", limit)
        .params(filters.values())
        .query(PhoneCallRows::call)
        .list();
  }

  private boolean isActive(String sql, UUID locationId) {
    return jdbc.sql(sql)
        .param(LOCATION_ID, locationId)
        .query(Boolean.class)
        .optional()
        .orElse(false);
  }

  private StatementSpec heard(String sql, Heard heard, Instant from) {
    return jdbc.sql(sql)
        .param(LOCATION_ID, heard.locationId())
        .param(PHONE, heard.phone().orElse(null), Types.VARCHAR)
        .param(LINE, heard.line().orElse(null), Types.VARCHAR)
        .param("from", time(from))
        .param("to", time(heard.at().plus(SAME_RING)));
  }

  private static PhoneCall call(ResultSet row, int number) throws SQLException {
    String order = row.getString("order_number");
    return new PhoneCall(
        row.getObject("id", UUID.class),
        Optional.ofNullable(row.getString(PHONE)),
        Optional.ofNullable(row.getString("name")),
        Optional.ofNullable(row.getString("name_source")).map(NameSource::valueOf),
        Optional.ofNullable(row.getString(LINE)),
        row.getTimestamp("started_at").toInstant(),
        instant(row, "answered_at"),
        instant(row, "ended_at"),
        instant(row, "settled_at"),
        order == null
            ? Optional.empty()
            : Optional.of(
                new TakenOrder(
                    row.getObject("order_id", UUID.class),
                    order,
                    row.getBigDecimal("total"),
                    row.getString("currency"))),
        row.getInt("caller_orders"));
  }

  private static Optional<Instant> instant(ResultSet row, String column) throws SQLException {
    return Optional.ofNullable(row.getTimestamp(column)).map(Timestamp::toInstant);
  }

  private static OffsetDateTime time(Instant at) {
    return at.atOffset(ZoneOffset.UTC);
  }

  /**
   * Something heard on a phone line.
   *
   * @param locationId the location whose line it is
   * @param line which line, for a location with more than one
   * @param phone the caller's number in E.164 form, when known
   * @param at when
   */
  public record Heard(UUID locationId, Optional<String> line, Optional<String> phone, Instant at) {

    /** Leaves the number out of logs. */
    @Override
    public String toString() {
      return "Heard[locationId=%s, at=%s]".formatted(locationId, at);
    }
  }

  /**
   * Which calls to list.
   *
   * @param from only those from then on
   * @param before only those before then
   * @param waitingSince only missed calls since then that nobody settled
   * @param caller only those by a caller
   */
  public record CallSearch(
      Optional<Instant> from,
      Optional<Instant> before,
      Optional<Instant> waitingSince,
      Optional<CallerPattern> caller) {}

  /**
   * Whose calls to find.
   *
   * @param name a {@code LIKE} pattern for the lower-case name, {@code \} escaping
   * @param digits a {@code LIKE} pattern for the number; empty finds none by it
   */
  public record CallerPattern(String name, String digits) {

    /** Leaves what was typed out of logs. */
    @Override
    public String toString() {
      return "CallerPattern[]";
    }
  }
}
