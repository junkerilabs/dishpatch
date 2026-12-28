package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.FeeSplits;
import dev.manish.dishpatch.payment.application.FeeSplits.FeeSplit;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Shows managers and owners where an order's money goes (KAN-356). */
@RestController
public class FeeSplitController {

  private final FeeSplits splits;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param splits works out each split
   * @param managedLocations which locations each manager runs
   */
  public FeeSplitController(FeeSplits splits, ManagedLocations managedLocations) {
    this.splits = splits;
    this.managedLocations = managedLocations;
  }

  /**
   * What the platform and the card processor take from an order, and what the restaurant receives.
   *
   * @param orderId the order
   * @param accessToken the signed-in manager or owner
   * @return the split
   */
  @GetMapping("/api/v1/orders/{orderId}/fee-split")
  @PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
  @Operation(
      operationId = "getOrderFeeSplit",
      summary = "Read what an order's fees are and what the restaurant receives",
      description =
          "Before any refund. A refund takes its amount back from the restaurant and returns the"
              + " same share of the platform fee.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No such order at the caller's locations",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public FeeSplitResponse getOrderFeeSplit(
      @PathVariable UUID orderId, @AuthenticationPrincipal Jwt accessToken) {
    return FeeSplitResponse.of(
        splits.of(orderId, StaffMember.signedIn(accessToken, managedLocations)));
  }

  /**
   * Where an order's money goes.
   *
   * @param currency the currency of every amount
   * @param total what the customer pays
   * @param platformFee what the platform takes
   * @param processingFee what card processing costs
   * @param processingFeeEstimated whether the processor has not reported its fee yet
   * @param restaurantReceives what is left for the restaurant
   */
  public record FeeSplitResponse(
      String currency,
      BigDecimal total,
      BigDecimal platformFee,
      BigDecimal processingFee,
      boolean processingFeeEstimated,
      BigDecimal restaurantReceives) {

    static FeeSplitResponse of(FeeSplit split) {
      return new FeeSplitResponse(
          split.total().currency().getCurrencyCode(),
          split.total().amount(),
          split.platformFee().amount(),
          split.processingFee().amount(),
          split.estimated(),
          split.restaurantReceives().amount());
    }
  }
}
