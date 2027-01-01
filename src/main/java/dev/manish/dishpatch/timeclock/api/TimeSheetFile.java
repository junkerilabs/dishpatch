package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.shared.web.CsvExport;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Person;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Sheet;
import dev.manish.dishpatch.timeclock.application.WorkWeek;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** A time sheet as a file: what each row is. */
public enum TimeSheetFile {

  /** One row for each person and week, with regular hours and overtime, as payroll wants them. */
  WEEKS("hours") {
    @Override
    List<String> columns() {
      return List.of(
          "Employee",
          "Week starting",
          "Regular hours",
          "Overtime hours",
          "Total hours",
          "Shifts not counted");
    }

    @Override
    void write(Sheet sheet, Person person, WorkWeek week, CsvExport.Table table) {
      if (week.shifts().stream().allMatch(TimeEntry::isRemoved)) {
        return;
      }
      Duration overtime = week.overtime(sheet.rules());
      table.add(
          withBreaks(
              sheet,
              hours(week.paidBreaks()),
              hours(week.unpaidBreaks()),
              person.name(),
              week.from(),
              hours(week.worked().minus(overtime)),
              hours(overtime),
              hours(week.worked()),
              week.notCounted()));
    }
  },

  /** One row for each shift, with its times. */
  SHIFTS("shifts") {
    @Override
    List<String> columns() {
      return List.of(
          "Employee", "Date", "Clocked in", "Clocked out", "Hours", "Corrected", "Needs a look");
    }

    @Override
    void write(Sheet sheet, Person person, WorkWeek week, CsvExport.Table table) {
      for (TimeEntry shift : week.shifts()) {
        if (!shift.isRemoved()) {
          boolean counts = shift.state(sheet.now()) == TimeEntry.State.FINISHED;
          table.add(
              withBreaks(
                  sheet,
                  counts ? hours(shift.getTimes().onBreak(true, sheet.now())) : null,
                  counts ? hours(shift.getTimes().onBreak(false, sheet.now())) : null,
                  person.name(),
                  WorkWeek.dayOf(shift, sheet.timeZone()),
                  local(shift.getClockedInAt(), sheet.timeZone()),
                  local(shift.getClockedOutAt(), sheet.timeZone()),
                  counts ? hours(shift.getTimes().worked(sheet.now())) : null,
                  sheet.corrected().contains(shift.getId()) ? "yes" : null,
                  look(shift, sheet.now())));
        }
      }
    }
  };

  /** Far more than a team works in the longest time sheet. */
  private static final int MAX_ROWS = 20_000;

  private static final BigDecimal MINUTES = BigDecimal.valueOf(60);

  private static final DateTimeFormatter LOCAL =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

  private final String fileName;

  TimeSheetFile(String fileName) {
    this.fileName = fileName;
  }

  abstract List<String> columns();

  abstract void write(Sheet sheet, Person person, WorkWeek week, CsvExport.Table table);

  /** The file, named for what it holds and the days it covers. */
  ResponseEntity<StreamingResponseBody> of(Sheet sheet) {
    return CsvExport.response(
        "%s-%s-to-%s.csv"
            .formatted(
                fileName,
                sheet.weeks().getFirst(),
                sheet.weeks().getLast().plusWeeks(1).minusDays(1)),
        MAX_ROWS,
        Stream.of(withBreaks(sheet, "Paid break hours", "Unpaid break hours", columns().toArray()))
            .map(String.class::cast)
            .toList(),
        table ->
            sheet
                .people()
                .forEach(
                    person -> person.weeks().forEach(week -> write(sheet, person, week, table))));
  }

  /** A row, which ends with the breaks where the location has any. */
  private static Object[] withBreaks(Sheet sheet, Object paid, Object unpaid, Object... cells) {
    return sheet.rules().offersBreaks()
        ? Stream.concat(Arrays.stream(cells), Stream.of(paid, unpaid)).toArray()
        : cells;
  }

  /** Seven and a half hours are 7.50. */
  static BigDecimal hours(Duration time) {
    return BigDecimal.valueOf(time.toMinutes()).divide(MINUTES, 2, RoundingMode.HALF_UP);
  }

  private static String local(Optional<Instant> when, ZoneId zone) {
    return when.map(at -> LOCAL.format(at.atZone(zone))).orElse(null);
  }

  private static String look(TimeEntry shift, Instant now) {
    return shift.state(now) == TimeEntry.State.WORKING
        ? "Still at work"
        : shift.problems(now).stream()
            .sorted()
            .map(problem ->
                switch (problem) {
                  case NO_CLOCK_OUT -> "No clock-out";
                  case NO_CLOCK_IN -> "No clock-in";
                  case LONG_SHIFT -> "Longer than 16 hours";
                  case UNMATCHED_PUNCH -> "A late entry from a till doesn't fit";
                })
            .collect(Collectors.joining("; "));
  }
}
