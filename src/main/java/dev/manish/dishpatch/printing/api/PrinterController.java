package dev.manish.dishpatch.printing.api;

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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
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
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param printers reads and changes printers
   * @param managedLocations reads the locations a staff member works at
   */
  public PrinterController(Printers printers, ManagedLocations managedLocations) {
    this.printers = printers;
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
   * Adds a printer to a location by the CPU id on its self-test page.
   *
   * @param locationId the location
   * @param request the printer
   * @return the new printer, with its address in {@code Location}
   */
  @PostMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Add a printer to a location")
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
      description = "A printer with this CPU id has already been added",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PrinterResponse> addPrinter(
      @PathVariable UUID locationId,
      @RequestBody AddPrinterRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    PrinterStatus added = printers.add(locationId, request.cpuId(), request.name(), request.role());
    URI location =
        URI.create(
            PATH.replace("{locationId}", locationId.toString()) + "/" + added.printer().getId());
    return ResponseEntity.created(location).body(PrinterResponse.from(added));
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

  /** Staff and managers act only at their own locations (BR-007). */
  private void worksAt(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }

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
   * @param online whether it was heard from recently and has not signed off
   * @param lastSeenAt when it last sent a message; absent if it never has
   * @param problems what its last status reported as wrong, in bit order; empty when it can print
   * @param connection how it was connected at its last message
   */
  public record PrinterResponse(
      UUID id,
      String cpuId,
      String name,
      PrinterRole role,
      boolean online,
      Instant lastSeenAt,
      List<PrinterState.Problem> problems,
      PrinterState.Connection connection) {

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
          status.online(),
          status.printer().getLastSeenAt().orElse(null),
          state.problems().stream().sorted().toList(),
          state.connection());
    }
  }
}
