package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.ProcessingRate;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves processing rates, through standard JPA queries only. */
public interface ProcessingRateRepository extends Repository<ProcessingRate, UUID> {

  /**
   * Inserts a new rate or updates a loaded one, writing it now so its version is known.
   *
   * @param rate the rate
   * @return the saved rate
   */
  ProcessingRate saveAndFlush(ProcessingRate rate);

  /**
   * Finds a rate.
   *
   * @param id the rate's id
   * @return the rate, or empty when there is none
   */
  Optional<ProcessingRate> findById(UUID id);

  /**
   * Lists a currency's rates, newest start first.
   *
   * @param currency the ISO 4217 code
   * @param limit how many to return
   * @return the rates
   */
  List<ProcessingRate> findByCurrencyOrderByEffectiveFromDesc(String currency, Limit limit);

  /**
   * Lists the rates in effect at a time that apply to a payment at a location, the one that wins
   * first: the location's own before the platform's, a rate for the payment's method before one for
   * every method, and the latest start among equals.
   *
   * @param currency the ISO 4217 code
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param paymentMethod the payment method, such as {@code card}
   * @param at the time
   * @param limit how many to return
   * @return the applicable rates, the one that wins first
   */
  @Query(
      """
      select r from ProcessingRate r
       where r.currency = :currency
         and r.effectiveFrom <= :at
         and (r.locationId is null or (r.tenantId = :tenantId and r.locationId = :locationId))
         and (r.paymentMethod is null or r.paymentMethod = :paymentMethod)
       order by case when r.locationId is null then 0 else 2 end
                + case when r.paymentMethod is null then 0 else 1 end desc,
                r.effectiveFrom desc
      """)
  List<ProcessingRate> findApplicable(
      @Param("currency") String currency,
      @Param("tenantId") UUID tenantId,
      @Param("locationId") UUID locationId,
      @Param("paymentMethod") String paymentMethod,
      @Param("at") Instant at,
      Limit limit);
}
