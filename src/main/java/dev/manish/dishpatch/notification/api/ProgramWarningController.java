package dev.manish.dishpatch.notification.api;

import dev.manish.dishpatch.notification.application.ProgramWarnings;
import dev.manish.dishpatch.notification.application.ProgramWarnings.Stopped;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.TokenAudience;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Tells a location's screens that a program which brings them orders stopped (KAN-440). */
@RestController
public class ProgramWarningController {

  private final ProgramWarnings warnings;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param warnings finds the programs that stopped
   * @param managedLocations which locations each staff member works at
   */
  public ProgramWarningController(ProgramWarnings warnings, ManagedLocations managedLocations) {
    this.warnings = warnings;
    this.managedLocations = managedLocations;
  }

  /**
   * The programs that stopped at a location.
   *
   * @param locationId the location
   * @param accessToken the caller's token, a screen's own included
   * @return the warnings to show
   */
  @GetMapping("/api/v1/locations/{locationId}/program-warnings")
  @PreAuthorize("hasAnyRole('STAFF', 'DEVICE_TILL', 'DEVICE_KITCHEN')")
  @Operation(
      operationId = "listProgramWarnings",
      summary = "List the paired programs that stopped",
      description =
          "The program beside a till that is not ours, and the one that reads order emails, while"
              + " they have been silent or in trouble for five minutes during opening hours. Ask"
              + " every minute: a warning goes away by itself once the program works again, the"
              + " location closes or someone unpairs it.")
  @ApiResponse(responseCode = "200", description = "OK")
  public ProgramWarningsResponse listProgramWarnings(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    // A device's own location was checked with its token already.
    if (!TokenAudience.DEVICE.isFor(accessToken)) {
      StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
    }
    return new ProgramWarningsResponse(
        warnings.at(locationId).stream().map(ProgramWarning::of).toList());
  }

  /**
   * What to warn about.
   *
   * @param warnings the programs that stopped
   */
  public record ProgramWarningsResponse(List<ProgramWarning> warnings) {}

  /**
   * A program that stopped.
   *
   * @param name what the restaurant calls it
   * @param kind what it does
   * @param since when it was last heard, or when it first said that something was wrong
   * @param problem what it said
   */
  public record ProgramWarning(
      @Schema(example = "Old POS link") String name,
      @Schema(
              description =
                  "ORDER_READER reads the order emails; any other passes orders to and from the"
                      + " till that is not ours")
          DeviceKind kind,
      Instant since,
      @Schema(description = "What it said is wrong; absent when it is silent") String problem) {

    static ProgramWarning of(Stopped stop) {
      return new ProgramWarning(
          stop.program().name(), stop.program().kind(), stop.since(), stop.problem().orElse(null));
    }
  }
}
