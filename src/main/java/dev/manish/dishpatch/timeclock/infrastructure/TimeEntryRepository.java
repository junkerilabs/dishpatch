package dev.manish.dishpatch.timeclock.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** The shifts people worked, in the bound tenant. */
public interface TimeEntryRepository extends Repository<TimeEntry, UUID> {

  /**
   * Saves a shift and writes it at once, so a second open one of the same person fails here.
   *
   * @param entry the shift
   * @return the saved row
   */
  TimeEntry saveAndFlush(TimeEntry entry);

  /**
   * One shift.
   *
   * @param id the shift
   * @return the shift, or empty when there is none
   */
  Optional<TimeEntry> findById(UUID id);

  /**
   * The shift a person has not ended, wherever they work.
   *
   * @param userId the person
   * @return the shift, or empty when they are not on the clock
   */
  @Query(
      """
      select e from TimeEntry e
      where e.userId = :userId and e.clockedOutAt is null and e.leftOpen = false
        and e.removedAt is null
      """)
  Optional<TimeEntry> findOpen(@Param("userId") UUID userId);

  /**
   * A person's shifts that count, by when they began.
   *
   * @param userId the person
   * @param from the earliest beginning
   * @param to the end, which is not included
   * @return the shifts, earliest first
   */
  @BoundedResult("one person's shifts within a few weeks")
  @Query(
      """
      select e from TimeEntry e
      where e.userId = :userId and e.startedAt >= :from and e.startedAt < :to
        and e.removedAt is null
      order by e.startedAt, e.id
      """)
  List<TimeEntry> findOfPerson(
      @Param("userId") UUID userId, @Param("from") Instant from, @Param("to") Instant to);

  /**
   * A location's shifts, removed ones too, by when they began.
   *
   * @param locationId the location
   * @param from the earliest beginning
   * @param to the end, which is not included
   * @return the shifts, earliest first
   */
  @BoundedResult("the shifts of one location's team within a year and the weeks it cuts")
  List<TimeEntry> findByLocationIdAndStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAt(
      UUID locationId, Instant from, Instant to);

  /**
   * The locations where somebody worked.
   *
   * @param from the earliest beginning of a shift
   * @param to the end, which is not included
   * @return the locations
   */
  @BoundedResult("one restaurant's locations")
  @Query(
      """
      select distinct e.locationId from TimeEntry e
      where e.startedAt >= :from and e.startedAt < :to
      """)
  List<UUID> findLocations(@Param("from") Instant from, @Param("to") Instant to);

  /**
   * The shifts of a location that nobody ended, those of people at work now among them.
   *
   * @param locationId the location
   * @return the shifts, earliest first
   */
  @BoundedResult("at most one for each person of the team")
  @Query(
      """
      select e from TimeEntry e
      where e.locationId = :locationId and e.clockedOutAt is null and e.leftOpen = false
        and e.removedAt is null
      order by e.startedAt, e.id
      """)
  List<TimeEntry> findOpenAt(@Param("locationId") UUID locationId);

  /**
   * The shifts of a location in which a time is missing or something doesn't fit. A shift that is
   * open may be one that somebody works now.
   *
   * @param locationId the location
   * @param limit the most to return
   * @return the shifts, latest first
   */
  @Query(
      """
      select e from TimeEntry e
      where e.locationId = :locationId and e.removedAt is null
        and (e.clockedOutAt is null or e.clockedInAt is null or e.unmatchedPunch = true)
      order by e.startedAt desc, e.id
      """)
  List<TimeEntry> findUnclearAt(@Param("locationId") UUID locationId, Limit limit);

  /**
   * A person's latest shift at a location.
   *
   * @param userId the person
   * @param locationId the location
   * @return the shift, or empty when they never worked there
   */
  Optional<TimeEntry> findFirstByUserIdAndLocationIdOrderByStartedAtDesc(
      UUID userId, UUID locationId);
}
