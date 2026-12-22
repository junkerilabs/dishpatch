package dev.manish.dishpatch.loyalty.api;

import dev.manish.dishpatch.loyalty.application.LoyaltyAdjustments;
import dev.manish.dishpatch.loyalty.application.LoyaltyAdjustments.Pending;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Manager point adjustments that wait for an owner (KAN-261): a manager's adjustment over what one
 * adjustment may move, or over what they may add in 24 hours, is kept here. Owners only: they list
 * what waits, oldest first, and approve one, which posts its points, or decline it. Nobody approves
 * an adjustment of their own points.
 */
@RestController
@Validated
@RequestMapping(LoyaltyPendingAdjustmentController.PATH)
public class LoyaltyPendingAdjustmentController {

  /** Where waiting adjustments live. */
  static final String PATH = LoyaltySettingsController.PATH + "/pending-adjustments";

  static final int DEFAULT_SIZE = 50;
  static final int MAX_SIZE = 100;

  private final LoyaltyAdjustments adjustments;

  /**
   * Creates the controller.
   *
   * @param adjustments lists and decides waiting adjustments
   */
  public LoyaltyPendingAdjustmentController(LoyaltyAdjustments adjustments) {
    this.adjustments = adjustments;
  }

  /**
   * The adjustments waiting for an owner, oldest first.
   *
   * @param size the most to return
   * @return the requests
   */
  @GetMapping
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(
      operationId = "listPendingLoyaltyAdjustments",
      summary = "List manager adjustments waiting for an owner")
  public List<Pending> waiting(
      @RequestParam(defaultValue = "" + DEFAULT_SIZE) @Min(1) @Max(MAX_SIZE) int size) {
    return adjustments.waiting(size);
  }

  /**
   * Posts a waiting adjustment's points.
   *
   * @param id the request
   * @param authentication the owner
   * @return the request, approved, with the ledger row it posted
   */
  @PostMapping("/{id}/approve")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(
      operationId = "approvePendingLoyaltyAdjustment",
      summary = "Approve a manager's adjustment")
  @ApiResponse(responseCode = "200", description = "Approved and posted")
  @ApiResponse(
      responseCode = "404",
      description = "No such request",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Already approved or declined",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The owner's own points, or more than the balance now",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public Pending approve(@PathVariable UUID id, Authentication authentication) {
    return adjustments.approve(id, UUID.fromString(authentication.getName()));
  }

  /**
   * Refuses a waiting adjustment; nothing is posted.
   *
   * @param id the request
   * @param authentication the owner
   * @return the request, declined
   */
  @PostMapping("/{id}/decline")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(
      operationId = "declinePendingLoyaltyAdjustment",
      summary = "Decline a manager's adjustment")
  @ApiResponse(responseCode = "200", description = "Declined")
  @ApiResponse(
      responseCode = "404",
      description = "No such request",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Already approved or declined",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public Pending decline(@PathVariable UUID id, Authentication authentication) {
    return adjustments.decline(id, UUID.fromString(authentication.getName()));
  }
}
