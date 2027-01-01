package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;

/**
 * What the kitchen did with each order (KAN-370). Every write is safe to repeat; {@link #lock}
 * makes the writes to one ticket wait for each other.
 */
@Repository
public class KitchenTicketRows {

  private static final String LOCK =
      """
      INSERT INTO kitchen_tickets (id, tenant_id, location_id, order_id)
      SELECT :id, o.tenant_id, o.location_id, o.id
        FROM orders o
       WHERE o.tenant_id = :tenantId AND o.id = :orderId AND o.location_id = :locationId
      ON CONFLICT (tenant_id, order_id) DO UPDATE SET updated_at = now()
      """;

  private static final String STATE =
      """
      UPDATE kitchen_tickets
         SET closed_at = :closedAt, reopened = :reopened
       WHERE tenant_id = :tenantId AND order_id = :orderId
      """;

  private static final String PRIORITY =
      """
      UPDATE kitchen_tickets SET priority = :priority
       WHERE tenant_id = :tenantId AND order_id = :orderId
      """;

  private static final String MOVE =
      """
      INSERT INTO kitchen_tickets (id, tenant_id, location_id, order_id, place, placed_over)
      SELECT :id, o.tenant_id, o.location_id, o.id, :place,
             coalesce((SELECT max(i.sent_at) FROM order_items i
                        WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id
                          AND NOT i.held AND coalesce(i.change, '') <> 'REMOVED'),
                      o.kitchen_at, o.placed_at)
        FROM orders o
       WHERE o.tenant_id = :tenantId AND o.id = :orderId
      ON CONFLICT (tenant_id, order_id)
      DO UPDATE SET place = excluded.place, placed_over = excluded.placed_over
      """;

  private static final String BUMP =
      """
      INSERT INTO kitchen_bumps (id, tenant_id, order_id, station_id, bumped_at)
      SELECT :id, tenant_id, order_id, :stationId, :now
        FROM kitchen_tickets
       WHERE tenant_id = :tenantId AND order_id = :orderId
      ON CONFLICT (tenant_id, order_id, station_id) DO NOTHING
      """;

  private static final String UNBUMP =
      "DELETE FROM kitchen_bumps WHERE tenant_id = :tenantId AND order_id = :orderId";

  private static final String DONE =
      """
      INSERT INTO kitchen_done_lines (id, tenant_id, order_id, order_item_id)
      SELECT :id, tenant_id, order_id, :lineId
        FROM kitchen_tickets
       WHERE tenant_id = :tenantId AND order_id = :orderId
      ON CONFLICT (tenant_id, order_item_id) DO NOTHING
      """;

  private static final String NOT_DONE =
      "DELETE FROM kitchen_done_lines WHERE tenant_id = :tenantId AND order_item_id = :lineId";

  /**
   * The open tickets. A ticket's place is the time the kitchen starts it, or got the last course
   * that staff sent, in milliseconds, or where a cook put it; an order that got another time since
   * stands by that one, as in {@link #STATES}.
   *
   * <p>An order is on the board from when the kitchen should start it. One that was cancelled stays
   * when the kitchen may have started, and one called back shows whatever its status. An order of
   * which every dish waits for its course is not there.
   */
  private static final String OPEN =
      """
      WITH on_board AS (
        SELECT id AS order_id
          FROM orders
         WHERE tenant_id = :tenantId AND location_id = :locationId
           AND status IN ('CONFIRMED', 'PREPARING')
           AND coalesce(kitchen_at, placed_at) > :since
           AND (:later OR kitchen_at IS NULL OR kitchen_at <= :now)
        UNION
        SELECT o.id
          FROM orders o
          JOIN order_status_history h ON h.tenant_id = o.tenant_id AND h.order_id = o.id
         WHERE o.tenant_id = :tenantId AND o.location_id = :locationId
           AND o.status = 'CANCELLED' AND o.updated_at > :since
           AND h.to_status = 'CANCELLED' AND h.from_status IN ('CONFIRMED', 'PREPARING')
           AND h.changed_at >= coalesce(o.kitchen_at, o.placed_at)
        UNION
        SELECT order_id
          FROM kitchen_tickets
         WHERE tenant_id = :tenantId AND location_id = :locationId
           AND reopened AND updated_at > :since
      )
      SELECT o.id AS order_id, coalesce(t.priority, false) AS priority,
             CASE WHEN t.placed_over = s.starts_at THEN t.place
                  ELSE CAST(extract(epoch FROM s.starts_at) * 1000 AS double precision)
             END AS place
        FROM on_board c
        JOIN orders o ON o.tenant_id = :tenantId AND o.id = c.order_id
        CROSS JOIN LATERAL (
          SELECT coalesce((SELECT max(i.sent_at) FROM order_items i
                            WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id
                              AND NOT i.held AND coalesce(i.change, '') <> 'REMOVED'),
                          o.kitchen_at, o.placed_at) AS starts_at) s
        LEFT JOIN kitchen_tickets t ON t.tenant_id = o.tenant_id AND t.order_id = o.id
       WHERE t.closed_at IS NULL
         AND EXISTS (SELECT 1 FROM order_items i
                      WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id
                        AND NOT i.held AND coalesce(i.change, '') <> 'REMOVED'
                        AND (CAST(:stationId AS uuid) IS NULL
                             OR i.station_id = CAST(:stationId AS uuid)))
         AND (CAST(:stationId AS uuid) IS NULL
              OR NOT EXISTS (SELECT 1 FROM kitchen_bumps b
                              WHERE b.tenant_id = o.tenant_id AND b.order_id = o.id
                                AND b.station_id = CAST(:stationId AS uuid)))
       ORDER BY 2 DESC, 3, 1
       FETCH FIRST :limit ROWS ONLY
      """;

  private static final String BUMPED =
      """
      SELECT t.order_id AS id
        FROM kitchen_tickets t
        LEFT JOIN kitchen_bumps b ON b.tenant_id = t.tenant_id AND b.order_id = t.order_id
                                 AND b.station_id = CAST(:stationId AS uuid)
       WHERE t.tenant_id = :tenantId AND t.location_id = :locationId AND t.updated_at > :since
         AND (t.closed_at IS NOT NULL OR b.id IS NOT NULL)
         AND (CAST(:stationId AS uuid) IS NULL
              OR EXISTS (SELECT 1 FROM order_items i
                          WHERE i.tenant_id = t.tenant_id AND i.order_id = t.order_id
                            AND i.station_id = CAST(:stationId AS uuid) AND NOT i.held
                            AND coalesce(i.change, '') <> 'REMOVED'))
       ORDER BY coalesce(b.bumped_at, t.closed_at) DESC, t.order_id
       FETCH FIRST :limit ROWS ONLY
      """;

  /** The number in another till comes with an order from outside, or with what was put in there. */
  private static final String STATES =
      """
      SELECT o.id AS order_id, t.closed_at, coalesce(t.priority, false) AS priority,
             CASE WHEN t.placed_over = s.starts_at THEN t.place
                  ELSE CAST(extract(epoch FROM s.starts_at) * 1000 AS double precision)
             END AS place, coalesce(o.other_till_number, e.other_number) AS other_till_number
        FROM orders o
        CROSS JOIN LATERAL (
          SELECT coalesce((SELECT max(i.sent_at) FROM order_items i
                            WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id
                              AND NOT i.held AND coalesce(i.change, '') <> 'REMOVED'),
                          o.kitchen_at, o.placed_at) AS starts_at) s
        LEFT JOIN kitchen_tickets t ON t.tenant_id = o.tenant_id AND t.order_id = o.id
        LEFT JOIN other_till_entries e ON e.tenant_id = o.tenant_id AND e.order_id = o.id
       WHERE o.tenant_id = :tenantId AND o.id IN (:orderIds)
      """;

  private static final String BUMPS =
      """
      SELECT order_id, station_id, bumped_at FROM kitchen_bumps
       WHERE tenant_id = :tenantId AND order_id IN (:orderIds)
      """;

  private static final String DONE_LINES =
      """
      SELECT order_item_id FROM kitchen_done_lines
       WHERE tenant_id = :tenantId AND order_id IN (:orderIds)
      """;

  private static final String CANCELLED =
      """
      SELECT order_id, max(changed_at) AS cancelled_at FROM order_status_history
       WHERE tenant_id = :tenantId AND order_id IN (:orderIds) AND to_status = 'CANCELLED'
       GROUP BY order_id
      """;

  private static final String ORDER_ID = "orderId";
  private static final String ORDER_IDS = "orderIds";
  private static final String STATION_ID = "stationId";
  private static final String LINE_ID = "lineId";

  private final TenantJdbc jdbc;

  /**
   * Creates the rows.
   *
   * @param jdbc SQL for the current tenant
   */
  KitchenTicketRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Holds an order's ticket until the transaction ends, and records that it changed.
   *
   * @param locationId the location
   * @param orderId the order
   * @return false when the location has no such order
   */
  public boolean lock(UUID locationId, UUID orderId) {
    return jdbc.sql(LOCK)
            .param("id", UUID.randomUUID())
            .param("locationId", locationId)
            .param(ORDER_ID, orderId)
            .update()
        == 1;
  }

  /**
   * Clears a ticket off every screen.
   *
   * @param orderId the order
   * @param now the time
   */
  public void close(UUID orderId, Instant now) {
    state(orderId, Timestamp.from(now), false);
  }

  /**
   * Puts a ticket back.
   *
   * @param orderId the order
   * @param offTheBoard whether it has to show although the order is no longer the kitchen's
   */
  public void reopen(UUID orderId, boolean offTheBoard) {
    state(orderId, null, offTheBoard);
  }

  private void state(UUID orderId, Timestamp closedAt, boolean reopened) {
    jdbc.sql(STATE)
        .param(ORDER_ID, orderId)
        .param("closedAt", closedAt, Types.TIMESTAMP)
        .param("reopened", reopened)
        .update();
  }

  /**
   * Puts a ticket above the others on every screen, or back in its place.
   *
   * @param orderId the order
   * @param priority whether it comes first
   */
  public void prioritize(UUID orderId, boolean priority) {
    jdbc.sql(PRIORITY).param(ORDER_ID, orderId).param("priority", priority).update();
  }

  /**
   * Puts a ticket somewhere else on the board.
   *
   * @param orderId the order
   * @param place where it stands from now on, until the order gets another time
   */
  public void move(UUID orderId, double place) {
    jdbc.sql(MOVE)
        .param("id", UUID.randomUUID())
        .param(ORDER_ID, orderId)
        .param("place", place)
        .update();
  }

  /**
   * Records that a station finished its part. A second time changes nothing.
   *
   * @param orderId the order
   * @param stationId the station
   * @param now the time
   */
  public void bump(UUID orderId, UUID stationId, Instant now) {
    jdbc.sql(BUMP)
        .param("id", UUID.randomUUID())
        .param(ORDER_ID, orderId)
        .param(STATION_ID, stationId)
        .param("now", Timestamp.from(now))
        .update();
  }

  /**
   * Takes back that a station finished.
   *
   * @param orderId the order
   * @param stationId the station, or empty for every one
   */
  public void unbump(UUID orderId, Optional<UUID> stationId) {
    if (stationId.isEmpty()) {
      jdbc.sql(UNBUMP).param(ORDER_ID, orderId).update();
    } else {
      jdbc.sql("%s AND station_id = :stationId".formatted(UNBUMP))
          .param(ORDER_ID, orderId)
          .param(STATION_ID, stationId.get())
          .update();
    }
  }

  /**
   * Marks a line done, or not done.
   *
   * @param orderId the order
   * @param lineId one of its lines
   * @param done whether it is done
   */
  public void mark(UUID orderId, UUID lineId, boolean done) {
    if (done) {
      jdbc.sql(DONE)
          .param("id", UUID.randomUUID())
          .param(ORDER_ID, orderId)
          .param(LINE_ID, lineId)
          .update();
    } else {
      jdbc.sql(NOT_DONE).param(LINE_ID, lineId).update();
    }
  }

  /**
   * The orders on a screen, the one to start first at the top, after those a cook put first.
   *
   * @param board which screen
   * @param later whether to include orders whose kitchen time has not come
   * @param now the time
   * @param limit the most to return
   * @return where each ticket stands
   */
  @BoundedResult("at most the limit asked for")
  public List<Standing> open(Board board, boolean later, Instant now, int limit) {
    return jdbc.sql(OPEN)
        .param("locationId", board.locationId())
        .param(STATION_ID, board.stationId().orElse(null), Types.OTHER)
        .param("since", Timestamp.from(board.since()))
        .param("later", later)
        .param("now", Timestamp.from(now))
        .param("limit", limit)
        .query(KitchenTicketRows::standing)
        .list();
  }

  /**
   * The orders a screen finished, the latest first.
   *
   * @param board which screen
   * @param limit the most to return
   * @return the order ids
   */
  @BoundedResult("at most the limit asked for")
  public List<UUID> bumped(Board board, int limit) {
    return jdbc.sql(BUMPED)
        .param("locationId", board.locationId())
        .param(STATION_ID, board.stationId().orElse(null), Types.OTHER)
        .param("since", Timestamp.from(board.since()))
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  /**
   * What happened to some orders in the kitchen.
   *
   * @param orderIds the orders, at least one
   * @return the marks
   */
  public Marks marks(Collection<UUID> orderIds) {
    List<Ticket> tickets =
        jdbc.sql(STATES).param(ORDER_IDS, orderIds).query(KitchenTicketRows::ticket).list();
    List<Bump> bumps =
        jdbc.sql(BUMPS).param(ORDER_IDS, orderIds).query(KitchenTicketRows::bumpOf).list();
    Set<UUID> done =
        new HashSet<>(jdbc.sql(DONE_LINES).param(ORDER_IDS, orderIds).query(UUID.class).list());
    Map<UUID, Instant> cancelled =
        jdbc
            .sql(CANCELLED)
            .param(ORDER_IDS, orderIds)
            .query(KitchenTicketRows::cancellation)
            .list()
            .stream()
            .collect(Collectors.toMap(Cancellation::orderId, Cancellation::at));
    return new Marks(tickets, bumps, done, cancelled);
  }

  private static Ticket ticket(ResultSet row, int number) throws SQLException {
    return new Ticket(
        row.getObject("order_id", UUID.class),
        Optional.ofNullable(row.getTimestamp("closed_at")).map(Timestamp::toInstant),
        row.getBoolean("priority"),
        row.getDouble("place"),
        Optional.ofNullable(row.getString("other_till_number")));
  }

  private static Standing standing(ResultSet row, int number) throws SQLException {
    return new Standing(
        row.getObject("order_id", UUID.class), row.getBoolean("priority"), row.getDouble("place"));
  }

  private static Cancellation cancellation(ResultSet row, int number) throws SQLException {
    return new Cancellation(
        row.getObject("order_id", UUID.class), row.getTimestamp("cancelled_at").toInstant());
  }

  private static Bump bumpOf(ResultSet row, int number) throws SQLException {
    return new Bump(
        row.getObject("order_id", UUID.class),
        row.getObject("station_id", UUID.class),
        row.getTimestamp("bumped_at").toInstant());
  }

  /**
   * One screen in the kitchen.
   *
   * @param locationId the location
   * @param stationId its station, or empty for expo, which sees every ticket
   * @param since how far back it looks
   */
  public record Board(UUID locationId, Optional<UUID> stationId, Instant since) {}

  /**
   * An order's ticket.
   *
   * @param orderId the order
   * @param closedAt when expo cleared it, or empty while it is on the board
   * @param priority whether a cook put it first
   * @param place where it stands among the others, lowest first
   * @param otherTillNumber its number in another till it was copied to
   */
  public record Ticket(
      UUID orderId,
      Optional<Instant> closedAt,
      boolean priority,
      double place,
      Optional<String> otherTillNumber) {}

  /**
   * Where a ticket stands on the board.
   *
   * @param orderId the order
   * @param priority whether a cook put it first, above all that are not
   * @param place where it stands among those, lowest first
   */
  public record Standing(UUID orderId, boolean priority, double place) {}

  /**
   * A station that finished its part of an order.
   *
   * @param orderId the order
   * @param stationId the station
   * @param at when
   */
  public record Bump(UUID orderId, UUID stationId, Instant at) {}

  private record Cancellation(UUID orderId, Instant at) {}

  /**
   * What happened to some orders in the kitchen.
   *
   * @param tickets the state of each order's ticket, also of one that nobody touched
   * @param bumps the stations that finished
   * @param doneLines the lines marked done
   * @param cancelledAt when each cancelled order was cancelled
   */
  public record Marks(
      List<Ticket> tickets, List<Bump> bumps, Set<UUID> doneLines, Map<UUID, Instant> cancelledAt) {

    /** Copies the lists. */
    public Marks {
      tickets = List.copyOf(tickets);
      bumps = List.copyOf(bumps);
      doneLines = Set.copyOf(doneLines);
      cancelledAt = Map.copyOf(cancelledAt);
    }
  }
}
