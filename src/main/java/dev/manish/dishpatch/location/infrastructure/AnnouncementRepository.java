package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.Announcement;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves location announcements in the current tenant. */
public interface AnnouncementRepository extends Repository<Announcement, UUID> {

  /**
   * Saves a new or changed announcement and writes it now.
   *
   * @param announcement the announcement
   * @return the saved announcement with its new version
   */
  Announcement saveAndFlush(Announcement announcement);

  /**
   * One announcement of a location.
   *
   * @param id the announcement id
   * @param locationId the location, so an announcement is only reached through its own location
   * @return the announcement, or empty when the location has no such announcement
   */
  Optional<Announcement> findByIdAndLocationId(UUID id, UUID locationId);

  /**
   * A location's announcements, highest priority first, then newest.
   *
   * @param locationId the location
   * @return every announcement, shown or not
   */
  @BoundedResult("a location has at most Announcement.MAX_PER_LOCATION announcements")
  List<Announcement> findByLocationIdOrderByPriorityDescCreatedAtDesc(UUID locationId);

  /**
   * The announcements inside their start and end times at a time, highest priority first, then
   * newest. The days of the week are left to the caller, because they follow the location's time
   * zone.
   *
   * @param locationId the location
   * @param now the time
   * @return the published announcements inside their start and end times
   */
  @BoundedResult("a location has at most Announcement.MAX_PER_LOCATION announcements")
  @Query(
      """
      select a from Announcement a
      where a.locationId = :locationId
        and a.published = true
        and (a.startsAt is null or a.startsAt <= :now)
        and (a.endsAt is null or a.endsAt > :now)
      order by a.priority desc, a.createdAt desc
      """)
  List<Announcement> findShownAt(@Param("locationId") UUID locationId, @Param("now") Instant now);

  /**
   * How many announcements a location has.
   *
   * @param locationId the location
   * @return the count
   */
  long countByLocationId(UUID locationId);

  /**
   * Removes an announcement.
   *
   * @param announcement the announcement
   */
  void delete(Announcement announcement);
}
