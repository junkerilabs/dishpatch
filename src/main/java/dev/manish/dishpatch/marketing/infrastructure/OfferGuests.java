package dev.manish.dishpatch.marketing.infrastructure;

import dev.manish.dishpatch.marketing.domain.AutomaticEmailSend.Guest;
import dev.manish.dishpatch.marketing.domain.EmailKind;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Finds the guests whose turn for an automatic email has come, among those who want offers
 * (KAN-515). It reads the order, loyalty and notification modules' published views (ADR 0002).
 * Online and till orders count alike; cancelled and never paid ones don't.
 */
@Component
public class OfferGuests {

  /** The orders of guests who want offers, each with its number in the guest's own row. */
  private static final String NUMBERED =
      """
      SELECT o.email, o.order_id, o.location_id, o.placed_at,
             ROW_NUMBER() OVER (PARTITION BY o.email ORDER BY o.placed_at, o.order_id) AS number,
             COUNT(*) OVER (PARTITION BY o.email) AS orders
        FROM order_guest_orders o
        JOIN notification_offer_readers r
          ON r.tenant_id = o.tenant_id
         AND r.email = o.email
       WHERE o.tenant_id = :tenantId
      """;

  /** Leaves out who got this email for the same occasion, or any offer a short while ago. */
  private static final String NOT_LATELY =
      """
      NOT EXISTS (SELECT 1
                    FROM automatic_email_sends s
                   WHERE s.tenant_id = :tenantId
                     AND s.email = g.email
                     AND ((s.kind = :kind AND s.occasion = %s)
                          OR (s.status <> 'DROPPED' AND s.planned_at > :anySince)
                          OR (s.status <> 'DROPPED' AND s.kind = :kind AND s.planned_at > :sameSince)))
      """;

  private static final String QUIET =
      """
      SELECT g.email, CAST(g.order_id AS text) AS occasion, g.location_id
        FROM (%s) AS g
       WHERE g.number = g.orders
         AND g.placed_at >= :from
         AND g.placed_at < :before
         AND %s
       ORDER BY g.placed_at DESC, g.email
       FETCH FIRST :limit ROWS ONLY
      """
          .formatted(NUMBERED, NOT_LATELY.formatted("CAST(g.order_id AS text)"));

  private static final String FIRST_ORDER =
      """
      SELECT g.email, 'first' AS occasion, g.location_id
        FROM (%s) AS g
       WHERE g.orders = 1
         AND g.placed_at >= :from
         AND g.placed_at < :before
         AND %s
       ORDER BY g.placed_at, g.email
       FETCH FIRST :limit ROWS ONLY
      """
          .formatted(NUMBERED, NOT_LATELY.formatted("'first'"));

  private static final String EVERY_FEW =
      """
      SELECT g.email, CAST(g.number AS text) AS occasion, g.location_id
        FROM (%s) AS g
       WHERE MOD(g.number, :every) = 0
         AND g.orders - g.number < :every
         AND g.placed_at >= :from
         AND g.placed_at < :before
         AND %s
       ORDER BY g.placed_at, g.email
       FETCH FIRST :limit ROWS ONLY
      """
          .formatted(NUMBERED, NOT_LATELY.formatted("CAST(g.number AS text)"));

  private static final String BIRTHDAYS =
      """
      SELECT b.email, b.birth_month, b.birth_day, b.birthday_set_at,
             (SELECT o.location_id
                FROM order_guest_orders o
               WHERE o.tenant_id = :tenantId
                 AND o.email = b.email
               ORDER BY o.placed_at DESC, o.order_id DESC
               FETCH FIRST 1 ROW ONLY) AS location_id
        FROM loyalty_birthdays b
        JOIN notification_offer_readers r
          ON r.tenant_id = b.tenant_id
         AND r.email = b.email
       WHERE b.tenant_id = :tenantId
         AND b.birth_month * 100 + b.birth_day IN (:days)
         AND b.birthday_set_at < :setBefore
         AND NOT EXISTS (SELECT 1
                           FROM automatic_email_sends s
                          WHERE s.tenant_id = :tenantId
                            AND s.email = b.email
                            AND s.kind = 'BIRTHDAY'
                            AND s.occasion = :year)
       ORDER BY b.email
       FETCH FIRST :limit ROWS ONLY
      """;

  private static final String LAST_ORDER =
      """
      SELECT CAST(o.order_id AS text)
        FROM order_guest_orders o
       WHERE o.tenant_id = :tenantId
         AND o.email = :email
       ORDER BY o.placed_at DESC, o.order_id DESC
       FETCH FIRST 1 ROW ONLY
      """;

  private static final String ENDING =
      """
      SELECT s.id
        FROM automatic_email_sends s
       WHERE s.tenant_id = :tenantId
         AND s.status = 'SENT'
         AND s.kind IN (:kinds)
         AND s.reminded_at IS NULL
         AND s.offer_ends > :now
         AND s.offer_ends < :before
         AND s.sent_at < :sentBefore
         AND NOT EXISTS (SELECT 1
                           FROM order_guest_orders o
                          WHERE o.tenant_id = :tenantId
                            AND o.coupon_id = s.coupon_id)
       ORDER BY s.offer_ends, s.id
       FETCH FIRST :limit ROWS ONLY
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc runs the SQL in the current tenant
   */
  OfferGuests(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Guests whose last order lies in a stretch of time.
   *
   * @param from the earliest last order
   * @param before the latest, not included
   * @param pause who got an offer lately
   * @param limit the most to return
   * @return the guests, the latest to order first; the occasion is their last order
   */
  public List<Guest> quietSince(Instant from, Instant before, Pause pause, int limit) {
    return guests(QUIET, EmailKind.WIN_BACK, from, before, pause, limit);
  }

  /**
   * Guests whose only order lies in a stretch of time.
   *
   * @param from the earliest order
   * @param before the latest, not included
   * @param pause who got an offer lately
   * @param limit the most to return
   * @return the guests
   */
  public List<Guest> newSince(Instant from, Instant before, Pause pause, int limit) {
    return guests(FIRST_ORDER, EmailKind.WELCOME, from, before, pause, limit);
  }

  /**
   * Guests who placed every so many orders.
   *
   * @param every how many orders
   * @param from the earliest of those orders
   * @param before the latest, not included
   * @param pause who got an offer lately
   * @param limit the most to return
   * @return the guests; the occasion is the number of orders
   */
  public List<Guest> regulars(int every, Instant from, Instant before, Pause pause, int limit) {
    return pausing(jdbc.sql(EVERY_FEW).param("every", every), EmailKind.THANK_YOU, pause)
        .param("from", Timestamp.from(from))
        .param("before", Timestamp.from(before))
        .param("limit", limit)
        .query(OfferGuests::guest)
        .list();
  }

  /**
   * Guests who have their birthday on a day and got no treat for it.
   *
   * @param day the day
   * @param entered the birthdays that are kept on it, as guests entered them
   * @param setBefore the latest time a counted birthday was entered, not included
   * @param limit the most to return
   * @return the guests; the occasion is the year
   */
  public List<Guest> birthdays(
      LocalDate day, Collection<MonthDay> entered, Instant setBefore, int limit) {
    String occasion = Integer.toString(day.getYear());
    return jdbc.sql(BIRTHDAYS)
        .param(
            "days",
            entered.stream().map(one -> one.getMonthValue() * 100 + one.getDayOfMonth()).toList())
        .param("year", occasion)
        .param("setBefore", Timestamp.from(setBefore))
        .param("limit", limit)
        .query((row, n) ->
            new Guest(
                row.getString("email"), occasion, row.getObject("location_id", UUID.class), day))
        .list();
  }

  /**
   * Whether an order is still a guest's last one.
   *
   * @param email the guest's address in lower case
   * @param orderId the order
   * @return false once they ordered again, or the order no longer counts
   */
  public boolean isLastOrder(String email, String orderId) {
    return jdbc.sql(LAST_ORDER)
        .param("email", email)
        .query(String.class)
        .optional()
        .filter(orderId::equals)
        .isPresent();
  }

  /**
   * Sends whose code ends soon and wasn't used.
   *
   * @param kinds the emails whose guests are reminded
   * @param now the codes that ended before this are left alone
   * @param before the codes that end later, or at this time, wait
   * @param sentBefore an email that went out later than this is fresh enough
   * @param limit the most to return
   * @return the sends, the first to end first
   */
  public List<UUID> withUnusedCode(
      Collection<EmailKind> kinds, Instant now, Instant before, Instant sentBefore, int limit) {
    return jdbc.sql(ENDING)
        .param("kinds", kinds.stream().map(Enum::name).toList())
        .param("now", Timestamp.from(now))
        .param("before", Timestamp.from(before))
        .param("sentBefore", Timestamp.from(sentBefore))
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  /**
   * Whether an order uses a code.
   *
   * @param couponId the code's coupon
   * @return true when an order that counts has it
   */
  public boolean isUsed(UUID couponId) {
    return jdbc.sql(
                """
                SELECT COUNT(*)
                  FROM order_guest_orders o
                 WHERE o.tenant_id = :tenantId
                   AND o.coupon_id = :couponId
                """)
            .param("couponId", couponId)
            .query(Long.class)
            .single()
        > 0;
  }

  private List<Guest> guests(
      String sql, EmailKind kind, Instant from, Instant before, Pause pause, int limit) {
    return pausing(jdbc.sql(sql), kind, pause)
        .param("from", Timestamp.from(from))
        .param("before", Timestamp.from(before))
        .param("limit", limit)
        .query(OfferGuests::guest)
        .list();
  }

  private static Guest guest(ResultSet row, int number) throws SQLException {
    return new Guest(
        row.getString("email"),
        row.getString("occasion"),
        row.getObject("location_id", UUID.class),
        null);
  }

  private static JdbcClient.StatementSpec pausing(
      JdbcClient.StatementSpec sql, EmailKind kind, Pause pause) {
    return sql.param("kind", kind.name())
        .param("anySince", Timestamp.from(pause.anySince()))
        .param("sameSince", Timestamp.from(pause.sameSince()));
  }

  /**
   * Who is left alone for now.
   *
   * @param anySince nobody who got any automatic email after this
   * @param sameSince nobody who got the same kind of email after this
   */
  public record Pause(Instant anySince, Instant sameSince) {}
}
