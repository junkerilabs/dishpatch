package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.PlatformFeeTier;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves Dishpatch fee tiers, through standard JPA queries only. */
public interface PlatformFeeTierRepository extends Repository<PlatformFeeTier, UUID> {

  /**
   * Inserts a new tier or updates a loaded one, writing it now so its version is known.
   *
   * @param tier the tier
   * @return the saved tier
   */
  PlatformFeeTier saveAndFlush(PlatformFeeTier tier);

  /**
   * Deletes a tier; only a location's tier that has not taken effect is ever deleted.
   *
   * @param tier the tier
   */
  void delete(PlatformFeeTier tier);

  /** Writes pending deletes now, so new rows with the same start do not clash with them. */
  void flush();

  /**
   * Finds a tier.
   *
   * @param id the tier's id
   * @return the tier, or empty when there is none
   */
  Optional<PlatformFeeTier> findById(UUID id);

  /**
   * Lists a currency's tiers, newest start first and lowest threshold first within a start.
   *
   * @param currency the ISO 4217 code
   * @param limit how many to return
   * @return the tiers
   */
  @Query(
      """
      select t from PlatformFeeTier t
       where t.locationId is null and t.currency = :currency
       order by t.effectiveFrom desc, t.foodSubtotalFrom asc
      """)
  List<PlatformFeeTier> findPlatformTiers(@Param("currency") String currency, Limit limit);

  /**
   * Lists one location's own tiers, newest start first and lowest threshold first within a start.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param currency the ISO 4217 code
   * @param limit how many to return
   * @return the tiers
   */
  @Query(
      """
      select t from PlatformFeeTier t
       where t.tenantId = :tenantId and t.locationId = :locationId and t.currency = :currency
       order by t.effectiveFrom desc, t.foodSubtotalFrom asc
      """)
  List<PlatformFeeTier> findLocationTiers(
      @Param("tenantId") UUID tenantId,
      @Param("locationId") UUID locationId,
      @Param("currency") String currency,
      Limit limit);

  /**
   * Finds one of a location's own tiers in effect at a time: a row with its latest start at or
   * before it.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param currency the ISO 4217 code
   * @param at the time
   * @param limit how many to return; one is enough
   * @return a row of the location's schedule in effect, or empty when none has started
   */
  @Query(
      """
      select t from PlatformFeeTier t
       where t.tenantId = :tenantId and t.locationId = :locationId and t.currency = :currency
         and t.effectiveFrom <= :at
       order by t.effectiveFrom desc
      """)
  List<PlatformFeeTier> findLocationScheduleRow(
      @Param("tenantId") UUID tenantId,
      @Param("locationId") UUID locationId,
      @Param("currency") String currency,
      @Param("at") Instant at,
      Limit limit);

  /**
   * Finds one of the tiers in effect at a time: a row with the latest start at or before it.
   *
   * @param currency the ISO 4217 code
   * @param at the time
   * @param limit how many to return; one is enough
   * @return a tier of the schedule in effect, or empty when none has started
   */
  @Query(
      """
      select t from PlatformFeeTier t
       where t.locationId is null and t.currency = :currency and t.effectiveFrom <= :at
       order by t.effectiveFrom desc
      """)
  List<PlatformFeeTier> findPlatformScheduleRow(
      @Param("currency") String currency, @Param("at") Instant at, Limit limit);

  /**
   * Lists one location's schedule: its tiers with one start, lowest threshold first.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param currency the ISO 4217 code
   * @param effectiveFrom the schedule's start
   * @param limit how many to return
   * @return the tiers
   */
  @Query(
      """
      select t from PlatformFeeTier t
       where t.tenantId = :tenantId and t.locationId = :locationId and t.currency = :currency
         and t.effectiveFrom = :effectiveFrom
       order by t.foodSubtotalFrom asc
      """)
  List<PlatformFeeTier> findLocationSchedule(
      @Param("tenantId") UUID tenantId,
      @Param("locationId") UUID locationId,
      @Param("currency") String currency,
      @Param("effectiveFrom") Instant effectiveFrom,
      Limit limit);

  /**
   * Lists the platform's schedule: its tiers with one start, lowest threshold first.
   *
   * @param currency the ISO 4217 code
   * @param effectiveFrom the schedule's start
   * @param limit how many to return
   * @return the tiers
   */
  @Query(
      """
      select t from PlatformFeeTier t
       where t.locationId is null and t.currency = :currency and t.effectiveFrom = :effectiveFrom
       order by t.foodSubtotalFrom asc
      """)
  List<PlatformFeeTier> findPlatformSchedule(
      @Param("currency") String currency,
      @Param("effectiveFrom") Instant effectiveFrom,
      Limit limit);
}
