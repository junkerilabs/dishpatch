package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.PairedPrograms;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps when each paired program last said that it runs (KAN-440). Like {@link KitchenLinkTimes} it
 * goes past the {@code Device} entity, which such a frequent write must not hold up.
 */
@Service
public class ProgramCheckIns implements PairedPrograms {

  /** A program paired again this soon goes on where the one before it stopped. */
  static final Duration PAIRED_AGAIN = Duration.ofHours(24);

  private static final String CHECK_IN =
      """
      UPDATE devices
         SET checked_in_at = :now, linked_at = coalesce(linked_at, :now), problem = :problem,
             problem_since = CASE WHEN CAST(:problem AS text) IS NULL THEN NULL
                                  ELSE coalesce(problem_since, :now) END,
             takes_orders = :takesOrders, orders_since = :ordersSince
       WHERE tenant_id = :tenantId AND id = :id AND unpaired_at IS NULL
      """;

  private static final String ALL =
      """
      SELECT id, location_id, name, kind, coalesce(checked_in_at, created_at) AS heard_at,
             problem, problem_since, warned_at
        FROM devices
       WHERE tenant_id = :tenantId AND unpaired_at IS NULL
         AND (kind IN ('TILL_LINK', 'ORDER_READER') OR checked_in_at IS NOT NULL)
       ORDER BY location_id, kind
      """;

  /**
   * One that is paired as a till came as an update of a program that kept its own list. What that
   * one left in its last hour is still to go in, or known to the program.
   */
  private static final String LINKED_SINCE =
      """
      SELECT greatest(d.orders_since,
             coalesce((SELECT max(before.unpaired_at) FROM devices before
                        WHERE before.tenant_id = d.tenant_id
                          AND before.location_id = d.location_id
                          AND (before.kind = 'TILL_LINK'
                               OR (before.kind = 'TILL' AND before.linked_at IS NOT NULL))
                          AND before.unpaired_at BETWEEN d.created_at - CAST(:again AS interval)
                                                     AND d.created_at),
                      CASE WHEN d.kind = 'TILL_LINK' THEN d.created_at
                           ELSE d.linked_at - INTERVAL '1 hour' END))
        FROM devices d
       WHERE d.tenant_id = :tenantId AND d.location_id = :locationId AND d.unpaired_at IS NULL
         AND (d.kind = 'TILL_LINK' OR (d.kind = 'TILL' AND d.linked_at IS NOT NULL))
         AND d.takes_orders IS DISTINCT FROM false
       ORDER BY d.created_at FETCH FIRST ROW ONLY
      """;

  private static final String WARNED =
      "UPDATE devices SET warned_at = :at WHERE tenant_id = :tenantId AND id = :id";

  private final TenantJdbc jdbc;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param jdbc the device table
   * @param clock when the programs are heard
   */
  public ProgramCheckIns(TenantJdbc jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /**
   * Notes that a program runs.
   *
   * @param programId the program
   * @param problem what keeps it from working, or null when nothing does
   * @param takesOrders whether it takes the location's orders, or null for yes
   * @param ordersSince from when on, or null for since it was paired
   * @throws DomainException with {@code DEVICE_NOT_PAIRED} when it was unpaired
   */
  @Transactional
  public void checkIn(
      UUID programId,
      @Nullable String problem,
      @Nullable Boolean takesOrders,
      @Nullable Instant ordersSince) {
    String text = problem == null || problem.isBlank() ? null : problem.strip();
    int noted =
        jdbc.sql(CHECK_IN)
            .param("id", programId)
            .param("now", clock.instant().atOffset(ZoneOffset.UTC))
            .param("problem", text, Types.VARCHAR)
            .param("takesOrders", !Boolean.FALSE.equals(takesOrders))
            .param(
                "ordersSince",
                ordersSince == null ? null : ordersSince.atOffset(ZoneOffset.UTC),
                Types.TIMESTAMP_WITH_TIMEZONE)
            .update();
    if (noted == 0) {
      throw Devices.notPaired();
    }
  }

  @Override
  @BoundedResult("at most two for each of a restaurant's locations")
  @Transactional(readOnly = true)
  public List<PairedProgram> all() {
    return jdbc.sql(ALL).query(ProgramCheckIns::program).list();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<Instant> linkedSince(UUID locationId) {
    return jdbc.sql(LINKED_SINCE)
        .param("locationId", locationId)
        .param("again", PAIRED_AGAIN.toHours() + " hours")
        .query(OffsetDateTime.class)
        .optional()
        .map(OffsetDateTime::toInstant);
  }

  @Override
  @Transactional
  public void warned(UUID programId, Instant at) {
    jdbc.sql(WARNED).param("id", programId).param("at", at.atOffset(ZoneOffset.UTC)).update();
  }

  private static PairedProgram program(ResultSet row, int number) throws SQLException {
    Instant since = instant(row, "problem_since");
    return new PairedProgram(
        row.getObject("id", UUID.class),
        row.getObject("location_id", UUID.class),
        row.getString("name"),
        DeviceKind.valueOf(row.getString("kind")),
        row.getObject("heard_at", OffsetDateTime.class).toInstant(),
        since == null
            ? Optional.empty()
            : Optional.of(new Problem(row.getString("problem"), since)),
        Optional.ofNullable(instant(row, "warned_at")));
  }

  private static @Nullable Instant instant(ResultSet row, String column) throws SQLException {
    OffsetDateTime at = row.getObject(column, OffsetDateTime.class);
    return at == null ? null : at.toInstant();
  }
}
