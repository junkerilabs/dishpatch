package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.GiftCardEntryKind;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** Adds up what gift cards moved (KAN-500), for the report and for a till's drawer. */
@Repository
public class GiftCardQueries {

  private static final String MOVED =
      """
      SELECT c.currency, e.kind, sum(abs(e.amount)) AS amount, count(*) AS times
        FROM gift_card_entries e
        JOIN gift_cards c ON c.tenant_id = e.tenant_id AND c.id = e.gift_card_id
       WHERE e.tenant_id = :tenantId
         AND e.location_id IN (:locationIds)
         AND e.created_at >= :from
         AND e.created_at < :until
       GROUP BY c.currency, e.kind
      """;

  private static final String OPEN =
      """
      SELECT currency, sum(balance) AS amount, count(*) AS times
        FROM gift_cards
       WHERE tenant_id = :tenantId AND balance > 0
       GROUP BY currency
      """;

  // Cash belongs to the session whose drawer it went through; the card machine to the till.
  private static final String AT_TILL =
      """
      SELECT way,
             coalesce(sum(amount) FILTER (WHERE amount > 0), 0) AS taken,
             count(*) FILTER (WHERE amount > 0) AS sales,
             coalesce(-sum(amount) FILTER (WHERE amount < 0), 0) AS given,
             count(*) FILTER (WHERE amount < 0) AS returns
        FROM gift_card_entries
       WHERE tenant_id = :tenantId
         AND (drawer_session_id = :sessionId
              OR (way = 'CARD_MACHINE'
                  AND device_id = :deviceId
                  AND created_at >= :from
                  AND created_at < :until))
       GROUP BY way
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the current tenant
   */
  GiftCardQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * What moved the balances in a time.
   *
   * @param locationIds where
   * @param from from when
   * @param until until before when
   * @return one sum for each currency and kind
   */
  @BoundedResult("one for each currency and kind")
  public List<Moved> moved(List<UUID> locationIds, Instant from, Instant until) {
    return jdbc.sql(MOVED)
        .param("locationIds", locationIds)
        .param("from", Timestamp.from(from))
        .param("until", Timestamp.from(until))
        .query((row, index) ->
            new Moved(
                row.getString("currency"),
                GiftCardEntryKind.valueOf(row.getString("kind")),
                row.getBigDecimal("amount"),
                row.getInt("times")))
        .list();
  }

  /**
   * What guests can still spend, on all the restaurant's cards, the blocked ones too.
   *
   * @return one sum for each currency
   */
  @BoundedResult("one for each currency")
  public List<Open> open() {
    return jdbc.sql(OPEN)
        .query((row, index) ->
            new Open(row.getString("currency"), row.getBigDecimal("amount"), row.getInt("times")))
        .list();
  }

  /**
   * What a till took for cards and gave back on them while its drawer was open.
   *
   * @param sessionId the drawer's session
   * @param deviceId the till
   * @param from when the drawer was opened
   * @param until when it was closed, or now
   * @return one for cash and one for the card machine, where there was any
   */
  @BoundedResult("cash and the card machine")
  public List<AtTill> atTill(UUID sessionId, UUID deviceId, Instant from, Instant until) {
    return jdbc.sql(AT_TILL)
        .param("sessionId", sessionId)
        .param("deviceId", deviceId)
        .param("from", Timestamp.from(from))
        .param("until", Timestamp.from(until))
        .query((row, index) ->
            new AtTill(
                PaymentProvider.valueOf(row.getString("way")),
                row.getBigDecimal("taken"),
                row.getInt("sales"),
                row.getBigDecimal("given"),
                row.getInt("returns")))
        .list();
  }

  /**
   * One kind of change.
   *
   * @param currency the currency's code
   * @param kind what happened
   * @param amount what it came to, never negative
   * @param times how often
   */
  public record Moved(String currency, GiftCardEntryKind kind, BigDecimal amount, int times) {}

  /**
   * What is still on cards.
   *
   * @param currency the currency's code
   * @param amount what it comes to
   * @param times on how many cards
   */
  public record Open(String currency, BigDecimal amount, int times) {}

  /**
   * What a till took and gave back for cards in one way.
   *
   * @param way cash or the card machine
   * @param taken what guests paid
   * @param sales how often
   * @param given what went back to them
   * @param returns how often
   */
  public record AtTill(
      PaymentProvider way, BigDecimal taken, int sales, BigDecimal given, int returns) {}
}
