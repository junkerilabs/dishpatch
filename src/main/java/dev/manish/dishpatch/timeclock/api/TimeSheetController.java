package dev.manish.dishpatch.timeclock.api;

import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;
import static dev.manish.dishpatch.timeclock.domain.TimeEntryChange.MAX_REASON;

import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.CsvExport;
import dev.manish.dishpatch.shared.web.ExcelExport;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.timeclock.application.Days;
import dev.manish.dishpatch.timeclock.application.LaborCosts;
import dev.manish.dishpatch.timeclock.application.TimeCorrections;
import dev.manish.dishpatch.timeclock.application.TimeSheets;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Detail;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Sheet;
import dev.manish.dishpatch.timeclock.application.WeekSettings;
import dev.manish.dishpatch.timeclock.application.WeekSettings.Versioned;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * People's hours, for the managers of their location and the owners alone (KAN-495): who is at work
 * now, the time sheet, its corrections, and a file of it for payroll.
 */
@RestController
public class TimeSheetController {

  private static final String LOCATION = "/api/v1/admin/locations/{locationId}";
  private static final String ENTRY = "/api/v1/admin/time-entries/{timeEntryId}";
  private static final String SETTINGS = LOCATION + "/time-clock-settings";
  private static final String MANAGERS = "hasRole('MANAGER')";

  static final String FIRST_DAY =
      "The first day. Without a last day, any day of the first week, or today when left out";
  static final String LAST_DAY =
      "The last day, 12 months after the first at most. Left out, the time sheet has whole weeks";
  static final String WEEKS = "How many weeks, when there is no last day";

  /** More than anybody ticks by hand. */
  private static final int MAX_PEOPLE = 200;

  private final TimeSheets sheets;
  private final TimeCorrections corrections;
  private final WeekSettings settings;
  private final LaborCosts costs;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param sheets reads people's hours
   * @param corrections corrects them
   * @param settings how each location counts a week
   * @param costs what the shifts in a file cost
   * @param managedLocations the locations a manager manages
   */
  public TimeSheetController(
      TimeSheets sheets,
      TimeCorrections corrections,
      WeekSettings settings,
      LaborCosts costs,
      ManagedLocations managedLocations) {
    this.sheets = sheets;
    this.corrections = corrections;
    this.settings = settings;
    this.costs = costs;
    this.managedLocations = managedLocations;
  }

  /**
   * Who is at work now.
   *
   * @param locationId the location
   * @param accessToken a manager's or an owner's token
   * @return the shifts going on, and those a manager should look at
   */
  @GetMapping(LOCATION + "/time-clock")
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "getTimeClock",
      summary = "Read who is clocked in at a location now, and which shifts need a look")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TimeClockResponse.class)))
  public TimeClockResponse getTimeClock(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return TimeClockResponse.of(sheets.now(staff(accessToken), locationId));
  }

  /**
   * The time sheet of some days.
   *
   * @param locationId the location
   * @param from the first day, or any day of the first week
   * @param to the last day, or null for whole weeks
   * @param weeks how many weeks, without a last day
   * @param accessToken a manager's or an owner's token
   * @return everybody who worked on them
   */
  @GetMapping(LOCATION + "/time-sheet")
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "getTimeSheet",
      summary = "Read a location's time sheet, by person and week",
      description =
          "Any days from the first to the last one, or whole weeks by the location's first day of"
              + " the week. A shift counts on the day it began, also when it goes on past midnight."
              + " Overtime goes by whole weeks, also when the days cut one: it lands on the days"
              + " with which the week went over the limit, so two periods add up to both together.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TimeSheetResponse.class)))
  public TimeSheetResponse getTimeSheet(
      @PathVariable UUID locationId,
      @Parameter(description = FIRST_DAY) @RequestParam(required = false) LocalDate from,
      @Parameter(description = LAST_DAY) @RequestParam(required = false) LocalDate to,
      @Parameter(description = WEEKS)
          @RequestParam(defaultValue = "1")
          @Min(1) @Max(TimeSheets.MAX_WEEKS) int weeks,
      @AuthenticationPrincipal Jwt accessToken) {
    return TimeSheetResponse.of(
        sheets.sheet(staff(accessToken), locationId, new Days.Asked(from, to, weeks)));
  }

  /**
   * The time sheet as a file.
   *
   * @param locationId the location
   * @param from the first day, or any day of the first week
   * @param to the last day, or null for whole weeks
   * @param weeks how many weeks, without a last day
   * @param rows what each row is
   * @param columns what the file says, or nothing for the usual columns
   * @param userId the only people in it, or nobody for everybody
   * @param everyLocation whether it also has the caller's other locations
   * @param format what it is written as
   * @param accessToken a manager's or an owner's token
   * @return the file
   */
  @GetMapping(LOCATION + "/time-sheet/export")
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "exportTimeSheet",
      summary = "Export a location's time sheet as CSV or Excel, such as for payroll",
      description =
          "Hours are decimal: 7.50 is seven and a half. A shift that misses a time adds no hours,"
              + " and the file says so. Pay is in it only when its column is chosen, which an owner"
              + " does, or a manager whom an owner allows it; anyone else gets 403"
              + " PAY_NOT_ALLOWED. It is an estimate by the hours and the hourly rates.")
  @ApiResponse(
      responseCode = "200",
      description = "One row for each person, each person and week, or each shift",
      content = {
        @Content(mediaType = CsvExport.TEXT_CSV, schema = @Schema(type = "string")),
        @Content(mediaType = ExcelExport.XLSX, schema = @Schema(type = "string", format = "binary"))
      })
  @SuppressWarnings("java:S107") // Each parameter is one choice of the file.
  public ResponseEntity<StreamingResponseBody> exportTimeSheet(
      @PathVariable UUID locationId,
      @Parameter(description = FIRST_DAY) @RequestParam(required = false) LocalDate from,
      @Parameter(description = LAST_DAY) @RequestParam(required = false) LocalDate to,
      @Parameter(description = WEEKS)
          @RequestParam(defaultValue = "1")
          @Min(1) @Max(TimeSheets.MAX_WEEKS) int weeks,
      @Parameter(description = "What each row is") @RequestParam(defaultValue = "WEEKS")
          TimeSheetRows rows,
      @Parameter(
              description =
                  "What the file says, always in the same order. Left out, it has the usual"
                      + " columns. Times of day are only for a row of one shift")
          @RequestParam(required = false)
          Set<TimeSheetColumn> columns,
      @Parameter(description = "Only these people; everybody when left out")
          @RequestParam(required = false)
          @Size(max = MAX_PEOPLE) Set<UUID> userId,
      @Parameter(
              description =
                  "Whether the file also has the other locations: an owner's are all, a manager's"
                      + " those they manage")
          @RequestParam(defaultValue = "false")
          boolean everyLocation,
      @Parameter(description = "What the file is") @RequestParam(defaultValue = "CSV")
          TimeSheetFile.Format format,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = staff(accessToken);
    List<Sheet> read =
        sheets.export(
            staff,
            locationId,
            new Days.Asked(from, to, weeks),
            everyLocation,
            userId == null ? Set.of() : userId);
    Set<TimeSheetColumn> chosen = columns == null ? Set.of() : columns;
    return TimeSheetFile.of(
            read,
            rows,
            chosen,
            everyLocation,
            chosen.contains(TimeSheetColumn.PAY) ? costs.exported(staff, read) : null)
        .as(format);
  }

  /**
   * Adds a shift that nobody clocked.
   *
   * @param locationId the location
   * @param request who worked, when, and why it is added
   * @param accessToken a manager's or an owner's token
   * @return the shift
   */
  @PostMapping(LOCATION + "/time-entries")
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "addTimeEntry",
      summary = "Add a shift that nobody clocked",
      description = "A manager can't add one of their own; another manager or an owner does.")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = TimeEntryDetailResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The person has another shift at that time",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The times are not in order or still to come, or the person doesn't work there",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TimeEntryDetailResponse> addTimeEntry(
      @PathVariable UUID locationId,
      @Valid @RequestBody AddTimeEntryRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        HttpStatus.CREATED,
        corrections.add(
            staff(accessToken),
            locationId,
            request.userId(),
            request.times(),
            request.reason().strip()));
  }

  /**
   * One shift with its history.
   *
   * @param timeEntryId the shift
   * @param accessToken a manager's or an owner's token
   * @return the shift, with its {@code ETag} for a correction
   */
  @GetMapping(ENTRY)
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "getTimeEntry",
      summary = "Read one shift, with what was pressed and every correction")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = TimeEntryDetailResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "There is no such shift at the caller's locations",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TimeEntryDetailResponse> getTimeEntry(
      @PathVariable UUID timeEntryId, @AuthenticationPrincipal Jwt accessToken) {
    return respond(HttpStatus.OK, sheets.detail(staff(accessToken), timeEntryId));
  }

  /**
   * Corrects a shift.
   *
   * @param timeEntryId the shift
   * @param request the right times and why they change
   * @param ifMatch the version the caller last read
   * @param accessToken a manager's or an owner's token
   * @return the shift with its new version
   */
  @PutMapping(ENTRY)
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "correctTimeEntry",
      summary = "Correct a shift's times, with a reason",
      description =
          "The times before stay on record with who changed them. A manager can't correct their"
              + " own; another manager or an owner does.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "409",
      description = "The person has another shift at that time, or this one was removed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The times are not in order or still to come",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TimeEntryDetailResponse> correctTimeEntry(
      @PathVariable UUID timeEntryId,
      @Valid @RequestBody CorrectTimeEntryRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        HttpStatus.OK,
        corrections.change(
            staff(accessToken),
            timeEntryId,
            IfMatch.require(ifMatch),
            request.times(),
            request.reason().strip()));
  }

  /**
   * Takes a shift off the time sheet.
   *
   * @param timeEntryId the shift
   * @param request why
   * @param ifMatch the version the caller last read
   * @param accessToken a manager's or an owner's token
   * @return the removed shift
   */
  @PostMapping(ENTRY + "/removal")
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "removeTimeEntry",
      summary = "Take a shift off the time sheet, with a reason",
      description = "It stays readable, and counts no longer.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "409",
      description = "It was removed already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TimeEntryDetailResponse> removeTimeEntry(
      @PathVariable UUID timeEntryId,
      @Valid @RequestBody RemoveTimeEntryRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        HttpStatus.OK,
        corrections.remove(
            staff(accessToken), timeEntryId, IfMatch.require(ifMatch), request.reason().strip()));
  }

  /**
   * How a location counts a week.
   *
   * @param locationId the location
   * @param accessToken a manager's or an owner's token
   * @return the settings with their version
   */
  @GetMapping(SETTINGS)
  @PreAuthorize(MANAGERS)
  @Operation(
      operationId = "getTimeClockSettings",
      summary = "Read how a location counts a week, and which breaks its till offers")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = TimeClockSettingsBody.class)))
  public ResponseEntity<TimeClockSettingsBody> getTimeClockSettings(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return respond(settings.read(staff(accessToken), locationId));
  }

  /**
   * Chooses how a location counts a week.
   *
   * @param locationId the location
   * @param request the new settings
   * @param ifMatch the version the caller last read
   * @param accessToken an owner's token
   * @return the settings with their new version
   */
  @PutMapping(SETTINGS)
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "changeTimeClockSettings",
      summary = "Choose how a location counts a week, and which breaks its till offers",
      description = "Weeks of the past are then counted this way too.")
  @IfMatchResponses
  public ResponseEntity<TimeClockSettingsBody> changeTimeClockSettings(
      @PathVariable UUID locationId,
      @Valid @RequestBody TimeClockSettingsBody request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = staff(accessToken);
    WeekRules before = settings.read(staff, locationId).rules();
    return respond(
        settings.change(staff, locationId, IfMatch.require(ifMatch), request.toRules(before)));
  }

  private static ResponseEntity<TimeEntryDetailResponse> respond(HttpStatus status, Detail detail) {
    return ResponseEntity.status(status)
        .eTag(IfMatch.etag(detail.entry().getVersion()).formattedTag())
        .body(TimeEntryDetailResponse.of(detail));
  }

  private static ResponseEntity<TimeClockSettingsBody> respond(Versioned read) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(read.version()).formattedTag())
        .body(TimeClockSettingsBody.of(read.rules()));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * A shift to add.
   *
   * @param userId who worked
   * @param times when
   * @param reason why it is added
   */
  public record AddTimeEntryRequest(
      @NotNull UUID userId,
      @NotNull @Valid ShiftTimes times,
      @NotBlank @Size(max = MAX_REASON) @Pattern(regexp = ONE_LINE) String reason) {}

  /**
   * A shift's right times.
   *
   * @param times all of them; send the ones that stay exactly as they were read
   * @param reason why they change
   */
  public record CorrectTimeEntryRequest(
      @NotNull @Valid ShiftTimes times,
      @NotBlank @Size(max = MAX_REASON) @Pattern(regexp = ONE_LINE) String reason) {}

  /**
   * Why a shift is removed.
   *
   * @param reason the reason
   */
  public record RemoveTimeEntryRequest(
      @NotBlank @Size(max = MAX_REASON) @Pattern(regexp = ONE_LINE) String reason) {}

  /**
   * How a location counts a week, and which breaks its till offers.
   *
   * @param weekStartsOn the first day of the week
   * @param overtimeAfterHours after how many hours in a week the rest is overtime; absent for none
   * @param paidBreaks whether the till offers a paid break
   * @param unpaidBreaks whether the till offers an unpaid break
   * @param asksCashTips whether the till asks for the cash tips of a shift at its end
   */
  @Schema(name = "TimeClockSettings")
  public record TimeClockSettingsBody(
      @NotNull DayOfWeek weekStartsOn,
      @Schema(description = "Absent for no overtime") @Min(1) @Max(168) Integer overtimeAfterHours,
      @NotNull Boolean paidBreaks,
      @NotNull Boolean unpaidBreaks,
      @Schema(
              description =
                  "Whether the till asks for the cash tips of a shift when somebody clocks out."
                      + " Left out of a change, it stays as it was")
          Boolean asksCashTips) {

    static TimeClockSettingsBody of(WeekRules rules) {
      return new TimeClockSettingsBody(
          rules.weekStartsOn(),
          rules.overtimeAfterHours(),
          rules.paidBreaks(),
          rules.unpaidBreaks(),
          rules.asksCashTips());
    }

    WeekRules toRules(WeekRules before) {
      return new WeekRules(
          weekStartsOn,
          overtimeAfterHours,
          paidBreaks,
          unpaidBreaks,
          asksCashTips == null ? before.asksCashTips() : asksCashTips);
    }
  }

  /**
   * Who is at work at a location.
   *
   * @param timeZone the location's time zone
   * @param at the server's time, which the worked minutes go up to
   * @param working the shifts going on, earliest first
   * @param needsLook the latest shifts in which a time is missing or something doesn't fit
   */
  public record TimeClockResponse(
      String timeZone,
      Instant at,
      List<TimeEntryResponse> working,
      List<TimeEntryResponse> needsLook) {

    static TimeClockResponse of(TimeSheets.Now now) {
      return new TimeClockResponse(
          now.timeZone().getId(),
          now.now(),
          now.working().stream()
              .map(entry -> TimeEntryResponse.of(entry, now.timeZone(), now.now()))
              .toList(),
          now.unclear().stream()
              .map(entry -> TimeEntryResponse.of(entry, now.timeZone(), now.now()))
              .toList());
    }
  }
}
