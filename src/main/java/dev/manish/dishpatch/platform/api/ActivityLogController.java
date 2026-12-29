package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.ActivityLog;
import dev.manish.dishpatch.platform.domain.ActivityEntry;
import dev.manish.dishpatch.platform.domain.ActivityEntry.ActorKind;
import dev.manish.dishpatch.platform.domain.ActivityFilter;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.CsvExport;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * The console's activity log (KAN-163): who did what across every restaurant and on the platform
 * itself, newest first, and the same as a CSV file. Every operator reads it; only an administrator
 * who entered a fresh authenticator code exports it, because the file leaves the console.
 */
@RestController
@RequestMapping(ActivityLogController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class ActivityLogController {

  static final String PATH = "/api/v1/platform/audit-events";

  private static final int MAX_SIZE = 100;
  private static final String DEFAULT_SIZE = "50";

  private static final List<String> COLUMNS =
      List.of(
          "Date",
          "Done by",
          "Kind",
          "Restaurant",
          "Action",
          "Outcome",
          "Detail",
          "Target type",
          "Target",
          "Target name",
          "Address",
          "Request",
          "Person ID",
          "Restaurant ID");

  private final ActivityLog log;
  private final Clock clock;

  /**
   * Creates the controller.
   *
   * @param log reads the log and records exports
   * @param clock the date in an export's file name
   */
  ActivityLogController(ActivityLog log, Clock clock) {
    this.log = log;
    this.clock = clock;
  }

  /**
   * Pages the activity log, newest first.
   *
   * @param query the filters
   * @param cursor the previous page's {@code nextCursor}
   * @param size the most events on the page
   * @return one page
   */
  @GetMapping
  @Operation(
      operationId = "listPlatformAuditEvents",
      summary = "Page what was done across restaurants and on the platform, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "A filter, cursor or size is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ActivityPageResponse listPlatformAuditEvents(
      @Valid @ParameterObject ActivityQuery query,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most events on the page")
          @RequestParam(defaultValue = DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size) {
    // One more than the page shows says whether another page follows.
    List<ActivityEntry> found;
    if (cursor == null) {
      found = log.newest(query.filter(), size + 1);
    } else {
      TimeIdCursor end =
          TimeIdCursor.decode(cursor)
              .orElseThrow(() ->
                  new DomainException(
                      PlatformErrorCode.VALIDATION_FAILED,
                      "Use the nextCursor value from the previous page"));
      found = log.after(query.filter(), end.at(), end.id(), size + 1);
    }
    return ActivityPageResponse.of(found, size);
  }

  /**
   * Exports the activity log as CSV, newest first, with the same filters. The export is itself an
   * event in the log.
   *
   * @param query the filters
   * @return the file
   */
  @GetMapping("/export")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "exportPlatformAuditEvents",
      summary = "Export the activity log as CSV, newest first",
      description =
          "At most 50,000 events. When older ones are left out, the last line of the file says so."
              + " Needs an authenticator code entered in the last 5 minutes.")
  @ApiResponse(
      responseCode = "200",
      description = "At most 50,000 events, newest first",
      content = @Content(mediaType = CsvExport.TEXT_CSV, schema = @Schema(type = "string")))
  @ApiResponse(
      responseCode = "400",
      description = "A filter is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<StreamingResponseBody> exportPlatformAuditEvents(
      @Valid @ParameterObject ActivityQuery query) {
    ActivityFilter filter = query.filter();
    log.beginExport(filter);
    return CsvExport.platformResponse(
        "activity-%s.csv".formatted(LocalDate.now(clock.withZone(ZoneOffset.UTC))),
        ActivityLog.EXPORT_ROWS,
        COLUMNS,
        table -> log.eachForExport(filter, entry -> addTo(table, entry)));
  }

  private static void addTo(CsvExport.Table table, ActivityEntry entry) {
    boolean added =
        table.add(
            entry.occurredAt(),
            entry.actor().name(),
            entry.actor().kind(),
            entry.tenant().name(),
            entry.action(),
            entry.outcome(),
            entry.detail(),
            entry.targetType(),
            entry.targetId(),
            entry.targetName(),
            entry.clientIp(),
            entry.requestId(),
            entry.actor().id(),
            entry.tenant().id());
    if (!added) {
      table.note(
          "Cut off: only the newest %,d events are here. Choose a shorter period for the rest."
              .formatted(ActivityLog.EXPORT_ROWS));
    }
  }

  /**
   * The filters the list and the export share.
   *
   * @param tenantId only events in or about this restaurant
   * @param actorId only events by this person
   * @param actorType only events by this kind of actor
   * @param action only this action
   * @param from only events at or after this time
   * @param to only events before this time
   * @param q text in the restaurant's name or the detail
   */
  public record ActivityQuery(
      @Parameter(description = "Only events in or about this restaurant") UUID tenantId,
      @Parameter(description = "Only events by this operator or restaurant user") UUID actorId,
      @Parameter(description = "Only events by this kind of actor") ActorKind actorType,
      @Parameter(description = "Only this action") @Size(max = 64) String action,
      @Parameter(description = "Only events at or after this time") Instant from,
      @Parameter(description = "Only events before this time") Instant to,
      @Parameter(description = "Text in the name or the detail") @Size(max = 100) String q) {

    /** The filter as the log reads it. */
    ActivityFilter filter() {
      return new ActivityFilter(tenantId, actorId, actorType, action, from, to, q);
    }
  }

  /**
   * One page of the log.
   *
   * @param content the events, newest first
   * @param nextCursor the cursor of the next page, absent on the last page
   */
  public record ActivityPageResponse(List<ActivityResponse> content, String nextCursor) {

    static ActivityPageResponse of(List<ActivityEntry> found, int size) {
      if (found.size() <= size) {
        return new ActivityPageResponse(found.stream().map(ActivityResponse::of).toList(), null);
      }
      List<ActivityEntry> page = found.subList(0, size);
      ActivityEntry last = page.getLast();
      return new ActivityPageResponse(
          page.stream().map(ActivityResponse::of).toList(),
          new TimeIdCursor(last.occurredAt(), last.id()).encode());
    }
  }

  /**
   * One event.
   *
   * @param id the event
   * @param occurredAt when it happened
   * @param actorType who did it: an operator, a restaurant's user, a paired device, or the system
   * @param actorId the person, absent for the system and when nobody was signed in
   * @param actorName their name, or {@code System}; absent when unknown
   * @param tenantId the restaurant it was done in or to, absent for none
   * @param tenantName its name
   * @param action what happened
   * @param outcome whether it went through
   * @param targetType the kind of thing it was done to
   * @param targetId which one
   * @param targetName the name of the operator or user it was done to
   * @param detail what changed, in a few words; absent for events that keep none, all those from
   *     before Dec 24, 2026 among them
   * @param clientIp the caller's address
   * @param requestId the request, for finding it in the logs
   */
  public record ActivityResponse(
      UUID id,
      Instant occurredAt,
      ActorKind actorType,
      UUID actorId,
      String actorName,
      UUID tenantId,
      String tenantName,
      String action,
      AuditEvent.Outcome outcome,
      String targetType,
      String targetId,
      String targetName,
      String detail,
      String clientIp,
      String requestId) {

    static ActivityResponse of(ActivityEntry entry) {
      // skipcq: JAVA-W1035 a record with its fields, not a class of static members
      return new ActivityResponse(
          entry.id(),
          entry.occurredAt(),
          entry.actor().kind(),
          entry.actor().id(),
          entry.actor().name(),
          entry.tenant().id(),
          entry.tenant().name(),
          entry.action(),
          entry.outcome(),
          entry.targetType(),
          entry.targetId(),
          entry.targetName(),
          entry.detail(),
          entry.clientIp(),
          entry.requestId());
    }
  }
}
