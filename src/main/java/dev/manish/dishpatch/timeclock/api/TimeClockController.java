package dev.manish.dishpatch.timeclock.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.timeclock.application.TimeClock;
import dev.manish.dishpatch.timeclock.application.TimeClock.Kept;
import dev.manish.dishpatch.timeclock.domain.PunchKind;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The time clock on a till (KAN-495): a person clocks in and out and takes breaks after their PIN,
 * and sees their own hours and nobody else's.
 */
@RestController
public class TimeClockController {

  private static final String CASH_TIPS =
      "The cash tips that the person got in the shift, 0 for none; only when they clock out";

  private static final String AT_TILL = "hasRole('STAFF') and principal.hasClaim('device')";

  private final TimeClock timeClock;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param timeClock the time clock
   * @param managedLocations the locations a staff member works at
   */
  public TimeClockController(TimeClock timeClock, ManagedLocations managedLocations) {
    this.timeClock = timeClock;
    this.managedLocations = managedLocations;
  }

  /**
   * The signed-in person's own clock.
   *
   * @param accessToken the token the person got for their PIN
   * @return whether they are on, and their hours
   */
  @GetMapping("/api/v1/me/time-clock")
  @PreAuthorize(AT_TILL)
  @Operation(
      operationId = "getMyTimeClock",
      summary = "Read whether you are clocked in, and your hours of this week and the last one")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = MyTimeClockResponse.class)))
  public ResponseEntity<MyTimeClockResponse> getMyTimeClock(
      @AuthenticationPrincipal Jwt accessToken) {
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(MyTimeClockResponse.of(timeClock.mine(staff(accessToken))));
  }

  /**
   * Presses the clock as the signed-in person, now.
   *
   * @param request what they press
   * @param accessToken the token the person got for their PIN
   * @return their clock afterwards
   */
  @PostMapping("/api/v1/me/time-clock/punches")
  @PreAuthorize(AT_TILL)
  @Operation(
      operationId = "pressTimeClock",
      summary = "Clock in or out, or begin or end a break",
      description =
          "The time is the server's. The id is the till's own: the same one sent again changes"
              + " nothing. Clocking out ends a break that is on.")
  @ApiResponse(
      responseCode = "201",
      description = "Recorded",
      content = @Content(schema = @Schema(implementation = MyTimeClockResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description =
          "ALREADY_CLOCKED_IN, NOT_CLOCKED_IN, ALREADY_ON_BREAK or NOT_ON_BREAK, maybe because of"
              + " another till. Read the clock again",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<MyTimeClockResponse> pressTimeClock(
      @Valid @RequestBody PunchRequest request, @AuthenticationPrincipal Jwt accessToken) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            MyTimeClockResponse.of(
                timeClock.press(
                    staff(accessToken), request.id(), request.kind(), request.cashTips())));
  }

  /**
   * Takes in what a till kept while it had no connection.
   *
   * @param request who pressed what, and when
   * @param accessToken the till's own token
   * @return an empty 204
   */
  @PostMapping("/api/v1/device/time-punches")
  @PreAuthorize("hasRole('DEVICE_TILL')")
  @Operation(
      operationId = "sendKeptTimePunch",
      summary = "Send what somebody pressed at the time clock while the till had no connection",
      description =
          "Send them one at a time in the order they were pressed, with the same id each time. The"
              + " time sheet shows that the till gave the time. One that doesn't fit the person's"
              + " shifts is kept for a manager to look at and changes no hours.")
  @ApiResponse(responseCode = "204", description = "On record, now or from an earlier try")
  @ApiResponse(
      responseCode = "409",
      description =
          "STALE_VERSION: send it again. NOT_CLOCKED_IN: a break without a shift, which is never"
              + " taken",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "NOT_ON_THE_TEAM or PUNCH_TOO_OLD: it is never taken",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> sendKeptTimePunch(
      @Valid @RequestBody KeptPunchRequest request, @AuthenticationPrincipal Jwt accessToken) {
    timeClock.takeLate(staff(accessToken), request.toKept());
    return ResponseEntity.noContent().build();
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * Something a person presses.
   *
   * @param id the till's id for it
   * @param kind what
   * @param cashTips the cash tips of the shift, from somebody who clocks out
   */
  public record PunchRequest(
      @NotNull UUID id,
      @NotNull PunchKind kind,
      @Schema(type = "string", example = "24.50", description = CASH_TIPS)
          @DecimalMin("0") @Digits(integer = 6, fraction = 2) BigDecimal cashTips) {

    /** Nobody has the tips of a shift before it ends. */
    @JsonIgnore
    @AssertTrue(
        message =
            "cashTips are what somebody got in the whole shift: send them with CLOCK_OUT only")
    public boolean isTipsLast() {
      return cashTips == null || kind == PunchKind.CLOCK_OUT;
    }
  }

  /**
   * Something a person pressed on a till without a connection.
   *
   * @param id the till's id for it
   * @param userId who
   * @param kind what
   * @param at when, by the till's clock
   * @param cashTips the cash tips of the shift, from somebody who clocks out
   */
  public record KeptPunchRequest(
      @NotNull UUID id,
      @NotNull UUID userId,
      @NotNull PunchKind kind,
      @NotNull Instant at,
      @Schema(type = "string", example = "24.50", description = CASH_TIPS)
          @DecimalMin("0") @Digits(integer = 6, fraction = 2) BigDecimal cashTips) {

    /** Nobody has the tips of a shift before it ends. */
    @JsonIgnore
    @AssertTrue(
        message =
            "cashTips are what somebody got in the whole shift: send them with CLOCK_OUT only")
    public boolean isTipsLast() {
      return cashTips == null || kind == PunchKind.CLOCK_OUT;
    }

    Kept toKept() {
      return new Kept(id, userId, kind, at, cashTips);
    }
  }
}
