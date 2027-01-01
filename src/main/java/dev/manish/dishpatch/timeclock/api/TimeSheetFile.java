package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.shared.web.CsvExport;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Person;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Sheet;
import dev.manish.dishpatch.timeclock.application.WorkWeek;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** A time sheet as a file: what each row is. */
public enum TimeSheetFile {

  /** One row for each person and week, with regular hours and overtime, as payroll wants them. */
  WEEKS("hours") {
    @Override
    ResponseEntity<StreamingResponseBody> of(Sheet sheet) {
      WeekRules rules = sheet.rules();
      return file(
          sheet,
          rows(sheet)
              .filter(row -> !row.week().shifts().stream().allMatch(TimeEntry::isRemoved))
              .toList(),
          List.of(
              new Column<>("Employee", row -> row.person().name()),
              new Column<>("Week starting", row -> row.week().from()),
              new Column<>(
                  "Regular hours",
                  row -> hours(row.week().worked().minus(row.week().overtime(rules)))),
              new Column<>("Overtime hours", row -> hours(row.week().overtime(rules))),
              new Column<>("Total hours", row -> hours(row.week().worked())),
              new Column<>("Shifts not counted", row -> row.week().notCounted())),
          List.of(
              new Column<>("Paid break hours", row -> hours(row.week().paidBreaks())),
              new Column<>("Unpaid break hours", row -> hours(row.week().unpaidBreaks()))),
          row -> row.week().cashTips());
    }
  },

  /** One row for each shift, with its times. */
  SHIFTS("shifts") {
    @Override
    ResponseEntity<StreamingResponseBody> of(Sheet sheet) {
      return file(
          sheet,
          rows(sheet)
              .flatMap(row ->
                  row.week().shifts().stream()
                      .filter(shift -> !shift.isRemoved())
                      .map(shift -> new ShiftRow(row.person(), shift, sheet.now())))
              .toList(),
          List.of(
              new Column<>("Employee", row -> row.person().name()),
              new Column<>("Date", row -> WorkWeek.dayOf(row.shift(), sheet.timeZone())),
              new Column<>(
                  "Clocked in", row -> local(row.shift().getClockedInAt(), sheet.timeZone())),
              new Column<>(
                  "Clocked out", row -> local(row.shift().getClockedOutAt(), sheet.timeZone())),
              new Column<>("Hours", row -> row.ifCounted(times -> times.worked(sheet.now()))),
              new Column<>(
                  "Corrected",
                  row -> sheet.corrected().contains(row.shift().getId()) ? "yes" : null),
              new Column<>("Needs a look", row -> look(row.shift(), sheet.now()))),
          List.of(
              new Column<>(
                  "Paid break hours",
                  row -> row.ifCounted(times -> times.onBreak(true, sheet.now()))),
              new Column<>(
                  "Unpaid break hours",
                  row -> row.ifCounted(times -> times.onBreak(false, sheet.now())))),
          row -> row.shift().getTimes().cashTips());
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

  /** The file, named for what it holds and the days it covers. */
  abstract ResponseEntity<StreamingResponseBody> of(Sheet sheet);

  /** A heading with what stands under it. */
  record Column<T>(String heading, Function<T, Object> value) {}

  private record WeekRow(Person person, WorkWeek week) {}

  private record ShiftRow(Person person, TimeEntry shift, Instant now) {

    /** Hours of a shift that is over; one that still goes on or misses a time has none yet. */
    BigDecimal ifCounted(Function<ShiftTimes, Duration> time) {
      return shift.state(now) == TimeEntry.State.FINISHED
          ? hours(time.apply(shift.getTimes()))
          : null;
    }
  }

  private static Stream<WeekRow> rows(Sheet sheet) {
    return sheet.people().stream()
        .flatMap(person -> person.weeks().stream().map(week -> new WeekRow(person, week)));
  }

  /** Breaks and cash tips have columns only where the location has them. */
  <T> ResponseEntity<StreamingResponseBody> file(
      Sheet sheet,
      List<T> rows,
      List<Column<T>> always,
      List<Column<T>> breaks,
      Function<T, Object> cashTips) {
    List<Column<T>> columns = new ArrayList<>(always);
    if (sheet.rules().offersBreaks()) {
      columns.addAll(breaks);
    }
    if (sheet.rules().asksCashTips()) {
      columns.add(new Column<>("Cash tips", cashTips));
    }
    return CsvExport.response(
        "%s-%s-to-%s.csv"
            .formatted(
                fileName,
                sheet.weeks().getFirst(),
                sheet.weeks().getLast().plusWeeks(1).minusDays(1)),
        MAX_ROWS,
        columns.stream().map(Column::heading).toList(),
        table ->
            rows.forEach(
                row -> table.add(columns.stream().map(each -> each.value().apply(row)).toArray())));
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
