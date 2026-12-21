package dev.manish.dishpatch.loyalty.api;

import dev.manish.dishpatch.loyalty.application.LoyaltyProgram;
import dev.manish.dishpatch.loyalty.application.LoyaltyProgram.ProgramCampaign;
import dev.manish.dishpatch.loyalty.application.LoyaltyProgram.ProgramReward;
import dev.manish.dishpatch.loyalty.application.LoyaltyProgram.ProgramTier;
import dev.manish.dishpatch.loyalty.application.LoyaltyProgram.PublicProgram;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The loyalty program as the storefront shows it before anyone signs in (KAN-122): how points are
 * earned and spent, the tiers, the rewards on offer and the campaigns running now. The server
 * caches it per restaurant and evicts it on every change; browsers may reuse a response for a
 * minute.
 */
@RestController
@RequestMapping(LoyaltySettingsController.PATH)
@PermitAll
public class LoyaltyProgramController {

  /** How long browsers and proxies may reuse a response. */
  static final CacheControl CACHE = CacheControl.maxAge(Duration.ofMinutes(1)).cachePublic();

  /** The header that names the restaurant; loyalty may not use the platform module's constant. */
  static final String TENANT_HEADER = "X-Tenant";

  private final LoyaltyProgram program;

  /**
   * Creates the controller.
   *
   * @param program reads the public program
   */
  public LoyaltyProgramController(LoyaltyProgram program) {
    this.program = program;
  }

  /**
   * Reads the program.
   *
   * @return the program; its lists are empty while it is off
   */
  @GetMapping("/program")
  @Operation(operationId = "getLoyaltyProgram", summary = "Read the loyalty program")
  @ApiResponse(responseCode = "200", description = "OK")
  public ResponseEntity<ProgramResponse> get() {
    // The tenant comes from a header, so a shared cache must keep one copy per tenant.
    return ResponseEntity.ok()
        .cacheControl(CACHE)
        .varyBy(TENANT_HEADER)
        .body(ProgramResponse.from(program.get()));
  }

  /**
   * The program as anyone may see it.
   *
   * @param enabled whether the program is on
   * @param pointsPerDollar points per whole currency unit paid, before any tier
   * @param pointsDiscountEnabled whether members may pay with points
   * @param redeemPoints the points in one pay-with-points block
   * @param redeemValue what one block takes off
   * @param minRedeemPoints the fewest points one redemption may use
   * @param maxRedeemPercent the largest share of the subtotal after the coupon points may pay
   * @param signupBonus the points paid once with a member's first earning order
   * @param tiersEnabled whether tiers apply
   * @param tierWindowMonths the months of earning that count toward a tier; 0 for all time
   * @param expiryEnabled whether points expire
   * @param expiryMonths the months without activity after which the balance expires
   * @param locationIds the locations the program runs at; empty for every location
   * @param tiers the tiers members can reach, lowest first; empty while tiers are off
   * @param rewards the rewards on offer, in display order
   * @param campaigns the campaigns running now
   */
  public record ProgramResponse(
      boolean enabled,
      BigDecimal pointsPerDollar,
      boolean pointsDiscountEnabled,
      int redeemPoints,
      BigDecimal redeemValue,
      int minRedeemPoints,
      int maxRedeemPercent,
      int signupBonus,
      boolean tiersEnabled,
      int tierWindowMonths,
      boolean expiryEnabled,
      int expiryMonths,
      List<UUID> locationIds,
      List<ProgramTier> tiers,
      List<ProgramReward> rewards,
      List<ProgramCampaign> campaigns) {

    static ProgramResponse from(PublicProgram program) {
      ProgramTerms terms = program.terms();
      // skipcq: JAVA-W1035 a record with many fields, not a class of static members
      return new ProgramResponse(
          program.enabled(),
          terms.pointsPerDollar(),
          terms.pointsDiscountEnabled(),
          terms.redeemPoints(),
          terms.redeemValue(),
          terms.minRedeemPoints(),
          terms.maxRedeemPercent(),
          program.signupBonus(),
          terms.tiersEnabled(),
          terms.tierWindowMonths(),
          terms.expiryEnabled(),
          terms.expiryMonths(),
          program.locationIds(),
          program.tiers(),
          program.rewards(),
          program.campaigns());
    }
  }
}
