package dev.manish.dishpatch.location.infrastructure;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Platform switches and rules for the fee-payer setting (KAN-228, KAN-238).
 *
 * @param creditCardSurchargeEnabled whether an operator may set option 3, where the customer pays
 *     the service fee and a credit card surcharge. Off by default. Turning it off again changes no
 *     location already on it.
 * @param surcharge the card-network and state rules the surcharge follows
 */
@Validated
@ConfigurationProperties("dishpatch.location.fees")
public record FeeProperties(
    @DefaultValue("false") boolean creditCardSurchargeEnabled,
    @Valid @NotNull @DefaultValue Surcharge surcharge) {

  /**
   * Where and how much a credit card surcharge may be (KAN-238). Values are configuration, not
   * code, so a rule change needs no release.
   *
   * @param networkCap the card networks' cap, as a fraction (3% is {@code 0.03})
   * @param blockedRegions states, territories or countries where surcharging is not allowed, by
   *     their address code, such as {@code MA} or {@code PR}
   * @param regionCaps a lower cap for a state, such as {@code OK: 0.02}
   */
  public record Surcharge(
      @NotNull @DecimalMin("0") @DecimalMax("0.1") @DefaultValue("0.03") BigDecimal networkCap,
      @NotNull @DefaultValue({"CT", "ME", "MA", "CO", "KS", "NY", "PR"}) Set<String> blockedRegions,
      @NotNull @DefaultValue Map<String, BigDecimal> regionCaps) {

    /**
     * Whether a location may surcharge, from its address.
     *
     * @param region its state or region code
     * @param countryCode its country code
     * @return {@code false} where surcharging is blocked
     */
    public boolean allowedIn(String region, String countryCode) {
      return !blocked(region) && !blocked(countryCode);
    }

    /**
     * The state's own cap, if it has one.
     *
     * @param region the state or region code
     * @return the cap as a fraction, or empty
     */
    public Optional<BigDecimal> regionCap(String region) {
      return region == null
          ? Optional.empty()
          : Optional.ofNullable(regionCaps.get(region.toUpperCase(Locale.ROOT)));
    }

    private boolean blocked(String code) {
      return code != null
          && blockedRegions.stream().anyMatch(blocked -> blocked.equalsIgnoreCase(code));
    }
  }
}
