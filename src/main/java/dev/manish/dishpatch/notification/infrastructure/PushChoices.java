package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.QuietHours;
import dev.manish.dishpatch.notification.domain.StaffChoice;
import dev.manish.dishpatch.notification.domain.StaffEvent;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** What each person on the team wants to hear about, and when their phones stay quiet (KAN-371). */
@Repository
public class PushChoices {

  private final TenantJdbc jdbc;

  /**
   * Creates the store.
   *
   * @param jdbc runs statements for the bound tenant
   */
  public PushChoices(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Everything a person wants to hear about.
   *
   * @param userId the person
   * @return the choices, by location
   */
  @BoundedResult("six events for each location of one restaurant")
  public List<StaffChoice> of(UUID userId) {
    return jdbc.sql(
            """
            select location_id, event from push_choices
             where tenant_id = :tenantId and user_id = :userId
             order by location_id, event
            """)
        .param("userId", userId)
        .query((row, number) ->
            new StaffChoice(
                row.getObject("location_id", UUID.class),
                StaffEvent.valueOf(row.getString("event"))))
        .list();
  }

  /**
   * Replaces everything a person wants to hear about.
   *
   * @param userId the person
   * @param choices the new choices
   */
  public void replace(UUID userId, Collection<StaffChoice> choices) {
    jdbc.sql("delete from push_choices where tenant_id = :tenantId and user_id = :userId")
        .param("userId", userId)
        .update();
    jdbc.batchUpdate(
        """
        insert into push_choices (id, tenant_id, user_id, location_id, event)
        select :id, l.tenant_id, :userId, l.id, :event
          from locations l
         where l.tenant_id = :tenantId and l.id = :locationId
        on conflict do nothing
        """,
        choices.stream()
            .map(choice ->
                Map.of(
                    "id", UUID.randomUUID(),
                    "userId", userId,
                    "locationId", choice.locationId(),
                    "event", choice.event().name()))
            .toList());
  }

  /**
   * Who wants to hear about something at a location.
   *
   * @param locationId the location
   * @param event what happened
   * @return the people
   */
  @BoundedResult("the people on one location's team")
  public List<UUID> followersOf(UUID locationId, StaffEvent event) {
    return jdbc.sql(
            """
            select user_id from push_choices
             where tenant_id = :tenantId and location_id = :locationId and event = :event
             order by user_id
            """)
        .param("locationId", locationId)
        .param("event", event.name())
        .query(UUID.class)
        .list();
  }

  /**
   * When a person's phones stay quiet.
   *
   * @param userId the person
   * @return the hours, or empty when they never do
   */
  public Optional<QuietHours> quietHoursOf(UUID userId) {
    return jdbc.sql(
            """
            select starts_at, ends_at, time_zone from push_quiet_hours
             where tenant_id = :tenantId and user_id = :userId
            """)
        .param("userId", userId)
        .query((row, number) ->
            new QuietHours(
                row.getObject("starts_at", LocalTime.class),
                row.getObject("ends_at", LocalTime.class),
                ZoneId.of(row.getString("time_zone"))))
        .optional();
  }

  /**
   * Sets when a person's phones stay quiet.
   *
   * @param userId the person
   * @param hours the hours, or empty for never
   */
  public void quieten(UUID userId, Optional<QuietHours> hours) {
    if (hours.isEmpty()) {
      jdbc.sql("delete from push_quiet_hours where tenant_id = :tenantId and user_id = :userId")
          .param("userId", userId)
          .update();
      return;
    }
    jdbc.sql(
            """
            insert into push_quiet_hours (id, tenant_id, user_id, starts_at, ends_at, time_zone)
            select :id, u.tenant_id, u.user_id, :startsAt, :endsAt, :timeZone
              from identity_user_directory u
             where u.tenant_id = :tenantId and u.user_id = :userId
            on conflict (tenant_id, user_id)
            do update set starts_at = excluded.starts_at, ends_at = excluded.ends_at,
                          time_zone = excluded.time_zone
            """)
        .param("id", UUID.randomUUID())
        .param("userId", userId)
        .param("startsAt", hours.get().startsAt())
        .param("endsAt", hours.get().endsAt())
        .param("timeZone", hours.get().timeZone().getId())
        .update();
  }
}
