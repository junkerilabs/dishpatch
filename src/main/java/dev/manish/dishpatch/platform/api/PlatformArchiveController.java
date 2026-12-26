package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.ArchivedRecords;
import dev.manish.dishpatch.platform.domain.ArchivedRecord;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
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
   * Pages a restaurant's archived records, newest first.
   *
   * @param tenantId the restaurant
   * @param kind only this kind
   * @param reference only this order number, action or event type
   * @param from only records from this time on
   * @param to only records before this time
   * @param cursor the previous page's {@code nextCursor}
   * @param size the most records on the page
   * @return one page
   */
  @GetMapping
  @Operation(
      operationId = "listArchivedRecords",
      summary = "Page a restaurant's archived records, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "A filter, cursor or size is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ArchivedRecordPageResponse listArchivedRecords(
      @PathVariable UUID tenantId,
      @RequestParam(required = false) ArchivedRecord.Kind kind,
      @Parameter(description = "An order number, or an event's action or type")
          @RequestParam(required = false)
          @Size(max = 255) String reference,
      @Parameter(description = "Only records from this time on") @RequestParam(required = false)
          Instant from,
      @Parameter(description = "Only records before this time") @RequestParam(required = false)
          Instant to,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most records on the page")
          @RequestParam(defaultValue = "50")
          @Min(1) @Max(MAX_SIZE) int size) {
    ArchivedRecord.Filter filter =
        new ArchivedRecord.Filter(kind, reference, from, to, after(cursor));
    // One more than the page shows says whether another page follows.
    return ArchivedRecordPageResponse.of(records.list(tenantId, filter, size + 1), size);
  }

  private static ArchivedRecord.Position after(String cursor) {
    if (cursor == null) {
      return null;
    }
    return TimeIdCursor.decode(cursor)
        .map(end -> new ArchivedRecord.Position(end.at(), end.id()))
        .orElseThrow(() ->
            new DomainException(
                PlatformErrorCode.VALIDATION_FAILED,
                "Use the nextCursor value from the previous page"));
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
   * One page of the archive.
   *
   * @param content the records, newest first
   * @param nextCursor the cursor of the next page, absent on the last page
   */
  public record ArchivedRecordPageResponse(
      List<ArchivedRecordResponse> content, String nextCursor) {

    static ArchivedRecordPageResponse of(List<ArchivedRecord> found, int size) {
      List<ArchivedRecordResponse> content =
          found.stream().limit(size).map(ArchivedRecordResponse::of).toList();
      if (found.size() <= size) {
        return new ArchivedRecordPageResponse(content, null);
      }
      ArchivedRecordResponse last = content.getLast();
      return new ArchivedRecordPageResponse(
          content, new TimeIdCursor(last.occurredAt(), last.id()).encode());
    }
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
