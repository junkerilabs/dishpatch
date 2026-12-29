package dev.manish.dishpatch.printing.api;

import dev.manish.dishpatch.printing.api.PrinterController.PrinterLoginResponse;
import dev.manish.dishpatch.printing.application.PrinterLogins;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A new printer's first broker login, given by a platform operator who has checked whose printer it
 * is (KAN-293). Its CPU id is printed on it and proves nothing, so a restaurant can't get the first
 * login itself; once it has claimed the printer, its managers give it new ones. Any operator may
 * give it, since operators install the printers, with an authenticator code entered within the last
 * few minutes, because it replaces any login the printer had.
 */
@RestController
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformPrinterLoginController {

  private final PrinterLogins logins;

  PlatformPrinterLoginController(PrinterLogins logins) {
    this.logins = logins;
  }

  /**
   * Gives the printer with this CPU id a broker login, replacing any it had.
   *
   * @param cpuId the printer's CPU id
   * @param accessToken the operator
   * @return the broker's address, the printer's user name and its password
   */
  @PostMapping("/api/v1/platform/printers/{cpuId}/broker-login")
  @Operation(
      operationId = "issueFirstPrinterBrokerLogin",
      summary = "Give a new printer its first broker login")
  @ApiResponse(
      responseCode = "200",
      description = "The login; shown once, so pass it on to whoever sets up the printer")
  @ApiResponse(
      responseCode = "404",
      description = "No restaurant has added a printer with this CPU id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Printing is turned off, or a restaurant has already claimed the printer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "503",
      description = "The broker can't be reached",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PrinterLoginResponse> issueFirstPrinterBrokerLogin(
      @PathVariable @Pattern(regexp = Printer.CPU_ID_PATTERN) String cpuId,
      @AuthenticationPrincipal Jwt accessToken) {
    UUID operator = UUID.fromString(accessToken.getSubject());
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(PrinterLoginResponse.from(logins.issueFirst(cpuId, operator)));
  }
}
