package dev.manish.dishpatch.printing.api;

import dev.manish.dishpatch.printing.application.PrintSettings;
import dev.manish.dishpatch.printing.application.PrintSettings.Saved;
import dev.manish.dishpatch.printing.domain.AutoPrint;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.domain.ReceiptCharset;
import dev.manish.dishpatch.printing.domain.ReceiptOptions;
import dev.manish.dishpatch.printing.domain.ReceiptSection;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** How a location prints its orders (KAN-140), for its managers and owners. */
@RestController
@RequestMapping("/api/v1/locations/{locationId}/printer-settings")
@PreAuthorize("hasRole('MANAGER')")
public class PrinterSettingsController {

  private final PrintSettings settings;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param settings reads and replaces print settings
   * @param managedLocations reads the locations a manager works at
   */
  public PrinterSettingsController(PrintSettings settings, ManagedLocations managedLocations) {
    this.settings = settings;
    this.managedLocations = managedLocations;
  }

  /**
   * Reads a location's print settings, the defaults when it changed none, with the {@code ETag} a
   * change must send.
   *
   * @param locationId the location
   * @return the settings
   */
  @GetMapping
  @Operation(summary = "Read a location's print settings")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = PrinterSettingsDocument.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The tenant has no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PrinterSettingsDocument> getPrinterSettings(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return respond(settings.get(locationId));
  }

  /**
   * Replaces a location's print settings. A location that still prints with the defaults sends
   * {@code If-Match: "0"}.
   *
   * @param locationId the location
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param document every setting
   * @return the saved settings, with the new {@code ETag}
   */
  @PutMapping
  @Operation(summary = "Replace a location's print settings")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = PrinterSettingsDocument.class)))
  @ApiResponse(
      responseCode = "400",
      description = "A setting is missing or out of range",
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
      responseCode = "412",
      description = "The settings changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "428",
      description = "The If-Match header is missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PrinterSettingsDocument> replacePrinterSettings(
      @PathVariable UUID locationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestBody PrinterSettingsDocument document,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return respond(settings.replace(locationId, IfMatch.require(ifMatch), document.toOptions()));
  }

  /** Managers act only at their own locations (BR-007). */
  private void worksAt(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }

  /** The settings with their {@code ETag}. */
  private static ResponseEntity<PrinterSettingsDocument> respond(Saved saved) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(saved.version()).formattedTag())
        .body(PrinterSettingsDocument.from(saved.options()));
  }

  /**
   * A location's print settings. The constraints document the rules; {@link PrintOptions} checks
   * them once the caller is known to be allowed, because Spring validates a {@code @Valid} body
   * before method security runs.
   *
   * @param autoPrint when orders print on their own
   * @param customerCopies customer receipts per order; 0 prints none
   * @param kitchenCopies kitchen tickets per order; 0 prints none
   * @param charset how text becomes printer bytes; Windows-1252 keeps Western European accents
   * @param codeTable the printer's ESC t table number for Windows-1252
   * @param receipt what the location changes about its customer receipt
   */
  public record PrinterSettingsDocument(
      @NotNull AutoPrint autoPrint,
      @NotNull @Min(0) @Max(PrintOptions.MAX_COPIES) @Schema(example = "1") Integer customerCopies,
      @NotNull @Min(0) @Max(PrintOptions.MAX_COPIES) @Schema(example = "1") Integer kitchenCopies,
      @NotNull ReceiptCharset charset,
      @NotNull @Min(0) @Max(255) @Schema(example = "16") Integer codeTable,
      @NotNull ReceiptDocument receipt) {

    /** The options these settings describe; {@link PrintOptions} refuses bad values. */
    PrintOptions toOptions() {
      return new PrintOptions(
          autoPrint,
          customerCopies,
          kitchenCopies,
          charset,
          codeTable,
          receipt == null ? null : receipt.toOptions());
    }

    /** The settings as stored options describe them. */
    static PrinterSettingsDocument from(PrintOptions options) {
      return new PrinterSettingsDocument(
          options.autoPrint(),
          options.customerCopies(),
          options.kitchenCopies(),
          options.charset(),
          options.codeTable(),
          ReceiptDocument.from(options.receipt()));
    }
  }

  /**
   * What a location changes about its customer receipt.
   *
   * @param headerText an extra line under the location's details, or empty
   * @param footerText the last line, such as a thank-you, or empty for none
   * @param fullCustomerName print the customer's full name instead of first name and initial
   * @param largeItems print item lines at double height
   * @param hiddenSections the sections to leave out, in their print order
   */
  public record ReceiptDocument(
      @Size(max = PrintOptions.MAX_RECEIPT_TEXT_LENGTH) String headerText,
      @Size(max = PrintOptions.MAX_RECEIPT_TEXT_LENGTH) String footerText,
      boolean fullCustomerName,
      boolean largeItems,
      List<ReceiptSection> hiddenSections) {

    /** The receipt options; missing texts and sections mean none. */
    ReceiptOptions toOptions() {
      return new ReceiptOptions(
          Objects.requireNonNullElse(headerText, ""),
          Objects.requireNonNullElse(footerText, ""),
          fullCustomerName,
          largeItems,
          hiddenSections == null
              ? Set.of()
              : hiddenSections.stream().filter(Objects::nonNull).collect(Collectors.toSet()));
    }

    /** The document for stored receipt options. */
    static ReceiptDocument from(ReceiptOptions options) {
      return new ReceiptDocument(
          options.headerText(),
          options.footerText(),
          options.fullCustomerName(),
          options.largeItems(),
          options.hidden().stream().sorted().toList());
    }
  }
}
