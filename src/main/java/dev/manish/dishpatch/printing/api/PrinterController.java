package dev.manish.dishpatch.printing.api;

import dev.manish.dishpatch.printing.application.PrinterLogins;
import dev.manish.dishpatch.printing.application.PrinterLogins.PrinterLogin;
import dev.manish.dishpatch.printing.application.Printers;
import dev.manish.dishpatch.printing.application.Printers.PrinterStatus;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.PrinterState;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The cloud printers at a location and whether each can print (KAN-139). Staff see them; managers
 * and owners add and remove them.
 */
@RestController
@RequestMapping(PrinterController.PATH)
public class PrinterController {

  static final String PATH = "/api/v1/locations/{locationId}/printers";

  private static final SortAllowlist SORTS = SortAllowlist.of();

  private final Printers printers;
  private final PrinterLogins logins;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param printers reads and changes printers
   * @param logins gives printers their broker logins
   * @param managedLocations reads the locations a staff member works at
   */
  public PrinterController(
      Printers printers, PrinterLogins logins, ManagedLocations managedLocations) {
    this.printers = printers;
    this.logins = logins;
    this.managedLocations = managedLocations;
  }

  /**
   * Pages a location's printers with their status.
   *
   * @param locationId the location
   * @param pageable the page number and size
   * @return one page of printers
   */
  @GetMapping
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Page a location's printers and whether each can print")
  // Listing any response replaces the 200 springdoc infers; with no content it is read from the
  // return type.
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The tenant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public PagedModel<PrinterResponse> listPrinters(
      @PathVariable UUID locationId,
      @ParameterObject Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return new PagedModel<>(
        printers.list(locationId, SORTS.apply(pageable)).map(PrinterResponse::from));
  }

  /**
   * Reads one of a location's printers with its status.
   *
   * @param locationId the location
   * @param printerId the printer
   * @return the printer
   */
  @GetMapping("/{printerId}")
  @PreAuthorize("hasRole('STAFF')")
  @Operation(summary = "Read a printer and whether it can print")
  // Listing any response replaces the 200 springdoc infers; with no content it is read from the
  // return type.
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such printer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public PrinterResponse getPrinter(
      @PathVariable UUID locationId,
      @PathVariable UUID printerId,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return PrinterResponse.from(printers.get(locationId, printerId));
  }

  /**
   * Adds a printer to a location by the CPU id on its self-test page. The printer prints a code,
   * and stays unclaimed, with no orders and no status, until a manager types the code in with
   * {@code POST .../claim} (KAN-269).
   *
   * @param locationId the location
   * @param request the printer
   * @return the new printer, with its address in {@code Location}
   */
  @PostMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Add a printer to a location; it prints a code to claim it with")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.LOCATION, description = "The new printer"),
      content = @Content(schema = @Schema(implementation = PrinterResponse.class)))
  @ApiResponse(
      responseCode = "400",
      description = "A detail is missing or malformed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The tenant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "This restaurant has already added a printer with this CPU id",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PrinterResponse> addPrinter(
      @PathVariable UUID locationId,
      @RequestBody AddPrinterRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember manager = worksAt(accessToken, locationId);
    PrinterStatus added =
        printers.add(locationId, request.cpuId(), request.name(), request.role(), manager.userId());
    URI location =
        URI.create(
            PATH.replace("{locationId}", locationId.toString()) + "/" + added.printer().getId());
    return ResponseEntity.created(location).body(PrinterResponse.from(added));
  }

  /**
   * Chooses the kitchen stations a printer prints for (KAN-389). It then prints only what they make
   * of an order; without any it prints whole orders.
   *
   * @param locationId the location
   * @param printerId a kitchen printer
   * @param request the stations
   * @param accessToken the caller
   * @return the printer
   */
  @PutMapping("/{printerId}/stations")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "assignPrinterStations",
      summary = "Choose the kitchen stations a printer prints for",
      description =
          "The printer then prints only what these stations make of an order. With no stations it"
              + " prints whole orders, as a printer for expo does. While none of the location's"
              + " kitchen printers prints whole orders, each adds the dishes that would be on no"
              + " ticket: those of a station without a printer, under NO PRINTER with its name, and"
              + " those that no station makes, under NO STATION.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such printer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The printer prints receipts, or the location's kitchen has no such station",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public PrinterResponse assignStations(
      @PathVariable UUID locationId,
      @PathVariable UUID printerId,
      @Valid @RequestBody PrinterStationsRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember manager = worksAt(accessToken, locationId);
    return PrinterResponse.from(
        printers.assignStations(
            locationId, printerId, new HashSet<>(request.stationIds()), manager.userId()));
  }

  /**
   * Removes a printer from a location.
   *
   * @param locationId the location
   * @param printerId the printer
   * @return an empty 204
   */
  @DeleteMapping("/{printerId}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Remove a printer from a location")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such printer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> removePrinter(
      @PathVariable UUID locationId,
      @PathVariable UUID printerId,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    printers.remove(locationId, printerId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Prints a new claim code on a printer that has not been claimed yet, for when the last one was
   * lost, expired or tried too often (KAN-269).
   *
   * @param locationId the location
   * @param printerId the printer
   * @param accessToken the caller
   * @return an empty 202
   */
  @PostMapping("/{printerId}/claim-code")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Print a new claim code on an unclaimed printer")
  @ApiResponse(responseCode = "202", description = "Accepted: the code prints in the background")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such printer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The printer has already been claimed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> printClaimCode(
      @PathVariable UUID locationId,
      @PathVariable UUID printerId,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember manager = worksAt(accessToken, locationId);
    printers.printNewClaimCode(locationId, printerId, manager.userId());
    return ResponseEntity.accepted().build();
  }

  /**
   * Gives a printer a new password for the broker, to type into the printer's settings (KAN-293).
   * The old password stops working at once, and the new one is shown only in this answer. Only a
   * claimed printer gets one here: a new printer's first login comes from support, who check whose
   * printer it is, since its CPU id proves nothing. A login from {@code MQTT_PRINTER_ACCOUNTS} is
   * the broker's own and keeps working until it is removed there.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param accessToken the caller
   * @return the broker's address, the printer's user name and its new password
   */
  @PostMapping("/{printerId}/broker-login")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Give a printer a new broker password")
  @ApiResponse(
      responseCode = "200",
      description = "The new login; shown once, so type it into the printer now")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such printer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Printing is turned off, or the printer is not claimed yet",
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
  public ResponseEntity<PrinterLoginResponse> issueBrokerLogin(
      @PathVariable UUID locationId,
      @PathVariable UUID printerId,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember manager = worksAt(accessToken, locationId);
    PrinterLogin login = logins.issue(locationId, printerId, manager.userId());
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(PrinterLoginResponse.from(login));
  }

  /**
   * Claims a printer with the code it printed, which proves the caller can see the printer
   * (KAN-269). Only claimed printers get orders and show their status.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param request the code
   * @param accessToken the caller
   * @return the claimed printer
   */
  @PostMapping("/{printerId}/claim")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Claim a printer with the code it printed")
  @ApiResponse(responseCode = "200", description = "OK: the printer is claimed")
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such printer",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The printer has already been claimed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The code is wrong, expired or tried too often, or the printer can't be claimed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PrinterResponse> claimPrinter(
      @PathVariable UUID locationId,
      @PathVariable UUID printerId,
      @RequestBody ClaimPrinterRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember manager = worksAt(accessToken, locationId);
    return ResponseEntity.ok(
        PrinterResponse.from(
            printers.claim(locationId, printerId, request.code(), manager.userId())));
  }

  /**
   * Says which till's cash drawer is plugged into a printer (KAN-377), for a till that can't open
   * it itself. The printer opens it whenever cash goes in or out at that till.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param request the till, or none
   * @param accessToken the caller
   * @return the printer
   */
  @PutMapping("/{printerId}/drawer")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "connectPrinterDrawer",
      summary = "Say which till's cash drawer is plugged into a printer")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = PrinterResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The location has no such printer, or the restaurant no such till",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public PrinterResponse connectDrawer(
      @PathVariable UUID locationId,
      @PathVariable UUID printerId,
      @RequestBody ConnectDrawerRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember manager = worksAt(accessToken, locationId);
    return PrinterResponse.from(
        printers.connectDrawer(locationId, printerId, request.deviceId(), manager.userId()));
  }

  /** Staff and managers act only at their own locations (BR-007). */
  private StaffMember worksAt(Jwt accessToken, UUID locationId) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    staff.requireWorksAt(locationId);
    return staff;
  }

  /**
   * The code a printer printed when it was added. The constraints document the format; the body is
   * not validated before method security, and a missing or malformed code fails like any wrong
   * code, with the same answer and as one of the tries.
   *
   * @param code the eight digits on the page
   */
  public record ClaimPrinterRequest(
      @NotNull @Pattern(regexp = "[0-9]{8}") @Schema(example = "48201937") String code) {}

  /**
   * The stations a printer prints for.
   *
   * @param stationIds the stations of the location's kitchen, or none for whole orders
   */
  public record PrinterStationsRequest(@NotNull @Size(max = 30) List<@NotNull UUID> stationIds) {}

  /**
   * The cash drawer plugged into a printer.
   *
   * @param deviceId the paired till it belongs to; leave it out when no drawer is plugged in
   */
  public record ConnectDrawerRequest(
      @Schema(description = "The paired till; leave it out when no drawer is plugged in")
          UUID deviceId) {}

  /**
   * A printer to add. The constraints document the rules; {@link
   * dev.manish.dishpatch.printing.domain.Printer} checks them once the caller is known to be
   * allowed, because Spring validates a {@code @Valid} body before method security runs.
   *
   * @param cpuId the CPU id on the printer's self-test page
   * @param name what staff call it
   * @param role what it prints
   */
  public record AddPrinterRequest(
      @NotNull @Pattern(regexp = Printer.CPU_ID_PATTERN) @Schema(example = "60A44C3B0F12")
          String cpuId,
      @NotBlank @Size(max = Printer.MAX_NAME_LENGTH) @Schema(example = "Kitchen") String name,
      @NotNull PrinterRole role) {}

  /**
   * A printer and its status.
   *
   * @param id the printer id
   * @param cpuId the CPU id on its self-test page
   * @param name what staff call it
   * @param role what it prints
   * @param claimed whether someone typed in the code it printed; until then it gets no orders and
   *     shows no status
   * @param online whether it was heard from recently and has not signed off
   * @param lastSeenAt when it last sent a message; absent if it never has
   * @param problems what its last status reported as wrong, in bit order; empty when it can print
   * @param connection how it was connected at its last message
   * @param drawerDeviceId the till whose cash drawer it opens; absent for none
   * @param stationIds the kitchen stations it prints for; empty when it prints whole orders
   */
  public record PrinterResponse(
      UUID id,
      String cpuId,
      String name,
      PrinterRole role,
      boolean claimed,
      boolean online,
      Instant lastSeenAt,
      List<PrinterState.Problem> problems,
      PrinterState.Connection connection,
      UUID drawerDeviceId,
      @Schema(description = "The kitchen stations it prints for; empty when it prints whole orders")
          List<UUID> stationIds) {

    /**
     * Copies a printer for the response.
     *
     * @param status the printer and whether it is online
     * @return the response
     */
    static PrinterResponse from(PrinterStatus status) {
      PrinterState state = status.printer().state();
      return new PrinterResponse(
          status.printer().getId(),
          status.printer().getCpuId(),
          status.printer().getName(),
          status.printer().getRole(),
          status.printer().isClaimed(),
          status.online(),
          status.printer().getLastSeenAt().orElse(null),
          state.problems().stream().sorted().toList(),
          state.connection(),
          status.printer().getDrawerDeviceId().orElse(null),
          status.stationIds());
    }
  }

  /**
   * What to type into the printer's MQTT settings.
   *
   * @param host the broker's address
   * @param port the broker's port
   * @param tls whether to turn on TLS
   * @param username the printer's user name, its CPU id
   * @param password the new password, shown only this once
   */
  @Schema(name = "PrinterBrokerLogin")
  public record PrinterLoginResponse(
      String host, int port, boolean tls, String username, String password) {

    static PrinterLoginResponse from(PrinterLogin login) {
      return new PrinterLoginResponse(
          login.host(), login.port(), login.tls(), login.username(), login.password());
    }

    @Override
    public String toString() {
      return "PrinterLoginResponse[host=%s, port=%d, tls=%s, username=%s]"
          .formatted(host, port, tls, username);
    }
  }
}
