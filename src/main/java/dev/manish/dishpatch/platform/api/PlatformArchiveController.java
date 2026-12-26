package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.ArchivedRecords;
import dev.manish.dishpatch.platform.domain.ArchivedRecord;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operators find a restaurant's archived orders and events and put one back (KAN-188). The answers
 * name records and hold none of their content.
 */
@RestController
@RequestMapping(PlatformArchiveController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformArchiveController {

  static final String PATH = "/api/v1/platform/tenants/{tenantId}/archived-records";

  private static final int MAX_SIZE = 100;

  private final ArchivedRecords records;

  PlatformArchiveController(ArchivedRecords records) {
    this.records = records;
  }

  /**
   * Lists a restaurant's archived records, newest first.
   *
   * @param tenantId the restaurant
   * @param kind only this kind
   * @param reference only this order number, action or event type
   * @param from only records from this time on
   * @param to only records before this time
   * @param size the most records
   * @return the records
   */
  @GetMapping
  @Operation(
      operationId = "listArchivedRecords",
      summary = "List a restaurant's archived records, newest first",
      description = "For older ones, ask again with to set to the last record's occurredAt.")
  public List<ArchivedRecordResponse> listArchivedRecords(
      @PathVariable UUID tenantId,
      @RequestParam(required = false) ArchivedRecord.Kind kind,
      @Parameter(description = "An order number, or an event's action or type")
          @RequestParam(required = false)
          @Size(max = 255) String reference,
      @Parameter(description = "Only records from this time on") @RequestParam(required = false)
          Instant from,
      @Parameter(description = "Only records before this time") @RequestParam(required = false)
          Instant to,
      @Parameter(description = "The most records")
          @RequestParam(defaultValue = "50")
          @Min(1) @Max(MAX_SIZE) int size) {
    return records
        .list(tenantId, new ArchivedRecord.Filter(kind, reference, from, to), size)
        .stream()
        .map(ArchivedRecordResponse::of)
        .toList();
  }

  /**
   * Puts a record back into the live tables for a while; doing it again starts that while anew.
   *
   * @param tenantId the restaurant
   * @param recordId the record
   * @return the record, with until when it is back
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PostMapping("/{recordId}/restoration")
  @Operation(
      operationId = "restoreArchivedRecord",
      summary = "Put an archived record back for a while")
  @ApiResponse(
      responseCode = "200",
      description = "Back until restoredUntil",
      content = @Content(schema = @Schema(implementation = ArchivedRecordResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Something the record names no longer exists",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ArchivedRecordResponse restoreArchivedRecord(
      @PathVariable UUID tenantId, @PathVariable UUID recordId) {
    return ArchivedRecordResponse.of(records.restore(tenantId, recordId));
  }

  /**
   * One archived record.
   *
   * @param id the record, with the id it had before
   * @param kind what it is
   * @param reference the order number, or the event's action or type
   * @param occurredAt when the order was placed or the event happened
   * @param anonymized whether the person's details were removed for good
   * @param archivedAt when it was archived first
   * @param restoredUntil until when it is back in the live tables; left out while it is not
   */
  public record ArchivedRecordResponse(
      UUID id,
      ArchivedRecord.Kind kind,
      String reference,
      Instant occurredAt,
      boolean anonymized,
      Instant archivedAt,
      Instant restoredUntil) {

    static ArchivedRecordResponse of(ArchivedRecord archived) {
      return new ArchivedRecordResponse(
          archived.id(),
          archived.kind(),
          archived.reference(),
          archived.occurredAt(),
          archived.anonymized(),
          archived.archivedAt(),
          archived.restoredUntil());
    }
  }
}
