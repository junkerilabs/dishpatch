package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.timeclock.application.Days;
import dev.manish.dishpatch.timeclock.application.LaborCosts;
import dev.manish.dishpatch.timeclock.application.PayRates;
import dev.manish.dishpatch.timeclock.application.TimeSheets;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What people earn by the hour, and what that comes to beside the sales (KAN-513): for the owners,
 * and for managers whom an owner allows it. Nothing else the API answers says what anyone earns.
 */
@RestController
@PreAuthorize("hasRole('MANAGER')")
public class PayController {

  private static final String RATES = "/api/v1/admin/users/{userId}/pay-rates";

  private final PayRates pay;
  private final LaborCosts costs;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param pay reads and sets what people earn
   * @param costs adds up what shifts cost
   * @param managedLocations the locations a manager manages
   */
  public PayController(PayRates pay, LaborCosts costs, ManagedLocations managedLocations) {
    this.pay = pay;
    this.costs = costs;
    this.managedLocations = managedLocations;
  }

  /**
   * What a person earns and earned.
   *
   * @param userId the person
   * @param accessToken an owner's token, or that of a manager whom an owner allows it
   * @return every rate, with who set it and when
   */
  @GetMapping(RATES)
  @Operation(
      operationId = "getPayRates",
      summary = "Read what a person earns by the hour, with every change",
      description =
          "For an owner, and for a manager whom an owner allows it; anyone else gets 403"
              + " PAY_NOT_ALLOWED.")
  @ApiResponse(responseCode = "200", description = "OK")
  public PayRatesResponse getPayRates(
      @PathVariable UUID userId, @AuthenticationPrincipal Jwt accessToken) {
    return PayRatesResponse.of(pay.of(staff(accessToken), userId));
  }

  /**
   * Sets what a person earns from a day on.
   *
   * @param userId the person
   * @param request the day and the rate
   * @param accessToken an owner's token, or that of a manager whom an owner allows it
   * @return every rate after the change
   */
  @PostMapping(RATES)
  @Operation(
      operationId = "setPayRate",
      summary = "Set what a person earns by the hour from a day on",
      description =
          "Days before it keep their rate. One that begins on the same day makes way for it and"
              + " stays on record. A manager whom an owner allows it sets that of staff who work"
              + " only at the manager's locations, never their own.")
  @ApiResponse(responseCode = "200", description = "OK")
  public PayRatesResponse setPayRate(
      @PathVariable UUID userId,
      @Valid @RequestBody SetPayRateRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return PayRatesResponse.of(
        pay.set(staff(accessToken), userId, request.startsOn(), request.hourlyRate()));
  }

  /**
   * Takes a rate back.
   *
   * @param userId the person
   * @param rateId the rate
   * @param accessToken an owner's token, or that of a manager whom an owner allows it
   * @return every rate after the change
   */
  @DeleteMapping(RATES + "/{rateId}")
  @Operation(
      operationId = "removePayRate",
      summary = "Take a rate back, as if it had never been set",
      description = "The one before it counts on. It stays on record with who took it back.")
  @ApiResponse(responseCode = "200", description = "OK")
  public PayRatesResponse removePayRate(
      @PathVariable UUID userId,
      @PathVariable UUID rateId,
      @AuthenticationPrincipal Jwt accessToken) {
    return PayRatesResponse.of(pay.remove(staff(accessToken), userId, rateId));
  }

  /**
   * The labor cost of some days beside the sales.
   *
   * @param locationId the location
   * @param from the first day, or any day of the first week
   * @param to the last day, or null for whole weeks
   * @param weeks how many weeks, without a last day
   * @param everyLocation whether the caller's other locations are in it too
   * @param accessToken an owner's token, or that of a manager whom an owner allows it
   * @return the cost by person, day and location
   */
  @GetMapping("/api/v1/admin/locations/{locationId}/labor-cost")
  @Operation(
      operationId = "getLaborCost",
      summary = "Read what a location's hours cost beside what it sold",
      description =
          "An estimate by the hours and the hourly rates, and no payroll run: it has no taxes and"
              + " no tips. The days are those of the time sheet. An hour over the location's limit"
              + " of a week costs one and a half. For an owner, and for a manager whom an owner"
              + " allows it; anyone else gets 403 PAY_NOT_ALLOWED.")
  @ApiResponse(responseCode = "200", description = "OK")
  public LaborCostResponse getLaborCost(
      @PathVariable UUID locationId,
      @Parameter(description = TimeSheetController.FIRST_DAY) @RequestParam(required = false)
          LocalDate from,
      @Parameter(description = TimeSheetController.LAST_DAY) @RequestParam(required = false)
          LocalDate to,
      @Parameter(description = TimeSheetController.WEEKS)
          @RequestParam(defaultValue = "1")
          @Min(1) @Max(TimeSheets.MAX_WEEKS) int weeks,
      @Parameter(
              description =
                  "Whether the caller's other locations are compared: an owner's are all, a"
                      + " manager's those they manage")
          @RequestParam(defaultValue = "false")
          boolean everyLocation,
      @AuthenticationPrincipal Jwt accessToken) {
    return LaborCostResponse.of(
        costs.of(staff(accessToken), locationId, new Days.Asked(from, to, weeks), everyLocation));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * What a person earns from a day on.
   *
   * @param startsOn the first day, which may have passed
   * @param hourlyRate the amount for an hour, in the currency of where they work
   */
  public record SetPayRateRequest(
      @NotNull LocalDate startsOn,
      @Schema(type = "string", example = "16.50")
          @NotNull @Positive @Digits(integer = 4, fraction = 2) BigDecimal hourlyRate) {}
}
