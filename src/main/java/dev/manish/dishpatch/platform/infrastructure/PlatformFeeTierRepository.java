package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.PlatformFeeTier;
import java.math.BigDecimal;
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
  List<PlatformFeeTier> findByCurrencyOrderByEffectiveFromDescFoodSubtotalFromAsc(
      String currency, Limit limit);

  /**
   * Finds one of the tiers in effect at a time: a row with the latest start at or before it.
   *
   * @param currency the ISO 4217 code
   * @param at the time
   * @return a tier of the schedule in effect, or empty when none has started
   */
  Optional<PlatformFeeTier>
      findFirstByCurrencyAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
          String currency, Instant at);

  /**
   * Lists the tiers of one schedule that cover a food subtotal, the highest threshold at or below
   * it first.
   *
   * @param currency the ISO 4217 code
   * @param effectiveFrom the schedule's start
   * @param foodSubtotal the food subtotal after discounts
   * @param limit how many to return
   * @return the covering tiers; empty when the subtotal is below every threshold
   */
  @Query(
      """
      select t from PlatformFeeTier t
       where t.currency = :currency
         and t.effectiveFrom = :effectiveFrom
         and t.foodSubtotalFrom <= :foodSubtotal
       order by t.foodSubtotalFrom desc
      """)
  List<PlatformFeeTier> findCovering(
      @Param("currency") String currency,
      @Param("effectiveFrom") Instant effectiveFrom,
      @Param("foodSubtotal") BigDecimal foodSubtotal,
      Limit limit);
}
