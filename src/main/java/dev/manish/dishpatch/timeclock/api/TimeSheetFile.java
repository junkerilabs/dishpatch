package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.shared.web.CsvExport;
import dev.manish.dishpatch.shared.web.ExcelExport;
import dev.manish.dishpatch.timeclock.application.Days;
import dev.manish.dishpatch.timeclock.application.LaborCost;
import dev.manish.dishpatch.timeclock.application.LaborCosts.PaidShifts;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Person;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Sheet;
import dev.manish.dishpatch.timeclock.application.WorkWeek;
import dev.manish.dishpatch.timeclock.application.WorkedShift;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * The time sheets of one or more locations as a file, for payroll or an accountant. Every row adds
 * up some shifts of one person: all of them, a week's or a single one.
 *
 * @param sheets the time sheet of each location
 * @param rows what each row is
 * @param columns what it says
 * @param paid what the shifts cost, or null for a file without pay
 */
record TimeSheetFile(
    List<Sheet> sheets,
    TimeSheetRows rows,
    Set<TimeSheetColumn> columns,
    @Nullable PaidShifts paid) {

  private static final BigDecimal MINUTES = BigDecimal.valueOf(60);

  private static final DateTimeFormatter LOCAL =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

  /** What a file is written as. */
  public enum Format {
    /** Comma-separated values, which every program reads. */
    CSV,
    /** An Excel workbook, with hours as numbers. */
    XLSX
  }

  /**
   * A file with the columns somebody chose, or with the usual ones: breaks and cash tips only where
   * a location has them, and the location where there are more.
   */
  static TimeSheetFile of(
      List<Sheet> sheets,
      TimeSheetRows rows,
      Set<TimeSheetColumn> chosen,
      boolean everyLocation,
      @Nullable PaidShifts paid) {
    return new TimeSheetFile(
        sheets, rows, chosen.isEmpty() ? usual(sheets, rows, everyLocation) : chosen, paid);
  }

  private static Set<TimeSheetColumn> usual(
      List<Sheet> sheets, TimeSheetRows rows, boolean everyLocation) {
    Set<TimeSheetColumn> usual =
        rows == TimeSheetRows.SHIFTS
            ? EnumSet.of(
                TimeSheetColumn.EMPLOYEE,
                TimeSheetColumn.CLOCKED_IN,
                TimeSheetColumn.CLOCKED_OUT,
                TimeSheetColumn.TOTAL_HOURS,
                TimeSheetColumn.CORRECTED,
                TimeSheetColumn.NEEDS_A_LOOK)
            : EnumSet.of(
                TimeSheetColumn.EMPLOYEE,
                TimeSheetColumn.REGULAR_HOURS,
                TimeSheetColumn.OVERTIME_HOURS,
                TimeSheetColumn.TOTAL_HOURS);
    if (rows == TimeSheetRows.PEOPLE) {
      usual.add(TimeSheetColumn.NEEDS_A_LOOK);
    }
    if (everyLocation) {
      usual.add(TimeSheetColumn.LOCATION);
    }
    if (sheets.stream().anyMatch(sheet -> sheet.rules().offersBreaks())) {
      usual.add(TimeSheetColumn.PAID_BREAKS);
      usual.add(TimeSheetColumn.UNPAID_BREAKS);
    }
    if (sheets.stream().anyMatch(sheet -> sheet.rules().asksCashTips())) {
      usual.add(TimeSheetColumn.CASH_TIPS);
    }
    return usual;
  }

  /** The file, named for what it holds and the days it covers. */
  ResponseEntity<StreamingResponseBody> as(Format format) {
    List<Column> table = table();
    List<String> header = table.stream().map(Column::heading).toList();
    List<List<Object>> cells =
        allRows().map(row -> table.stream().map(each -> each.value().apply(row)).toList()).toList();
    Days days = sheets.getFirst().days();
    String name = "%s-%s-to-%s".formatted(fileName(), days.first(), days.last());
    if (format == Format.XLSX) {
      return ExcelExport.response(name + ".xlsx", "Time sheet", header, cells);
    }
    return CsvExport.response(
        name + ".csv",
        cells.size(),
        header,
        csv -> cells.forEach(row -> csv.add(row.stream().map(TimeSheetFile::written).toArray())));
  }

  private static Object written(Object cell) {
    return cell instanceof LocalDateTime time ? LOCAL.format(time) : cell;
  }

  private String fileName() {
    return switch (rows) {
      case PEOPLE -> "hours-by-person";
      case WEEKS -> "hours";
      case SHIFTS -> "shifts";
    };
  }

  private Stream<Row> allRows() {
    return sheets.stream()
        .flatMap(sheet -> sheet.people().stream().flatMap(person -> rowsOf(sheet, person)));
  }

  /** A person's rows; none for somebody whose shifts there were all removed. */
  private Stream<Row> rowsOf(Sheet sheet, Person person) {
    return switch (rows) {
      case PEOPLE ->
          row(
              sheet,
              person,
              sheet.days().first(),
              person.weeks().stream().flatMap(week -> week.shifts().stream()).toList());
      case WEEKS ->
          person.weeks().stream().flatMap(week -> row(sheet, person, week.from(), week.shifts()));
      case SHIFTS ->
          person.weeks().stream()
              .flatMap(week -> week.shifts().stream())
              .flatMap(shift ->
                  row(
                      sheet,
                      person,
                      WorkWeek.dayOf(shift.entry(), sheet.timeZone()),
                      List.of(shift)));
    };
  }

  private static Stream<Row> row(
      Sheet sheet, Person person, LocalDate day, List<WorkedShift> shifts) {
    List<WorkedShift> kept = shifts.stream().filter(shift -> !shift.entry().isRemoved()).toList();
    return kept.isEmpty()
        ? Stream.empty()
        : Stream.of(new Row(sheet, person, WorkWeek.addUp(day, kept, sheet.now())));
  }

  /** The columns, always in the same order, whichever of them somebody chose. */
  private List<Column> table() {
    final boolean single = rows == TimeSheetRows.SHIFTS;
    List<Column> table = new ArrayList<>();
    add(table, TimeSheetColumn.EMPLOYEE, "Employee", row -> row.person().name());
    add(
        table,
        TimeSheetColumn.EMPLOYEE_NUMBER,
        "Employee number",
        row -> row.person().employeeNumber());
    add(table, TimeSheetColumn.LOCATION, "Location", row -> row.sheet().location().name());
    if (rows != TimeSheetRows.PEOPLE) {
      table.add(new Column(single ? "Date" : "Week starting", row -> row.work().from()));
    }
    if (single) {
      add(
          table,
          TimeSheetColumn.CLOCKED_IN,
          "Clocked in",
          row -> row.local(row.shift().getClockedInAt()));
      add(
          table,
          TimeSheetColumn.CLOCKED_OUT,
          "Clocked out",
          row -> row.local(row.shift().getClockedOutAt()));
    }
    add(
        table,
        TimeSheetColumn.REGULAR_HOURS,
        "Regular hours",
        row -> row.hours(row.work().worked().minus(row.work().overtime()), single));
    add(
        table,
        TimeSheetColumn.OVERTIME_HOURS,
        "Overtime hours",
        row -> row.hours(row.work().overtime(), single));
    add(
        table,
        TimeSheetColumn.TOTAL_HOURS,
        single ? "Hours" : "Total hours",
        row -> row.hours(row.work().worked(), single));
    if (!single) {
      // Said whatever somebody chose, so that nobody takes the hours for all of them.
      table.add(new Column("Shifts not counted", row -> row.work().notCounted()));
    }
    add(
        table,
        TimeSheetColumn.CORRECTED,
        single ? "Corrected" : "Shifts corrected",
        row -> single ? yes(row.corrected()) : row.corrected());
    add(table, TimeSheetColumn.NEEDS_A_LOOK, "Needs a look", row -> row.look(single));
    add(
        table,
        TimeSheetColumn.PAID_BREAKS,
        "Paid break hours",
        row -> row.hours(row.work().paidBreaks(), single));
    add(
        table,
        TimeSheetColumn.UNPAID_BREAKS,
        "Unpaid break hours",
        row -> row.hours(row.work().unpaidBreaks(), single));
    add(table, TimeSheetColumn.CASH_TIPS, "Cash tips", row -> row.work().cashTips());
    if (paid != null) {
      table.add(new Column(payHeading(), row -> pay(row, single)));
      // Said beside the pay, so that nobody takes it for that of all hours.
      table.add(
          new Column("Hours without a rate", row -> row.hours(cost(row).withoutRate(), single)));
    }
    return table;
  }

  /** An estimate by the hours and the rates; the currency, unless the locations have several. */
  private String payHeading() {
    List<String> currencies =
        sheets.stream()
            .map(sheet -> sheet.location().currency().getCurrencyCode())
            .distinct()
            .toList();
    return currencies.size() == 1
        ? "Pay estimate (%s)".formatted(currencies.getFirst())
        : "Pay estimate";
  }

  /** What a row's hours cost; nothing where none of them have a rate. */
  private @Nullable BigDecimal pay(Row row, boolean single) {
    LaborCost cost = cost(row);
    boolean known = cost.withoutRate().isZero() || cost.amount().signum() > 0;
    return known && row.hours(cost.worked(), single) != null ? cost.amount() : null;
  }

  private LaborCost cost(Row row) {
    return paid.cost(row.sheet(), row.work().shifts());
  }

  private void add(
      List<Column> table, TimeSheetColumn column, String heading, Function<Row, Object> value) {
    if (columns.contains(column)) {
      table.add(new Column(heading, value));
    }
  }

  private static @Nullable String yes(long corrected) {
    return corrected > 0 ? "yes" : null;
  }

  /** A heading with what stands under it. */
  private record Column(String heading, Function<Row, Object> value) {}

  /** What one row adds up. */
  private record Row(Sheet sheet, Person person, WorkWeek work) {

    /** The shift of a row that has only one. */
    TimeEntry shift() {
      return work.shifts().getFirst().entry();
    }

    /** Seven and a half hours are 7.50. A single shift that misses a time has no hours yet. */
    @Nullable BigDecimal hours(Duration time, boolean single) {
      return single && !work.shifts().getFirst().counted()
          ? null
          : BigDecimal.valueOf(time.toMinutes()).divide(MINUTES, 2, RoundingMode.HALF_UP);
    }

    /** A time as the clock at the location showed it, to the minute. */
    @Nullable LocalDateTime local(Optional<Instant> when) {
      return when.map(
              at -> LocalDateTime.ofInstant(at, sheet.timeZone()).truncatedTo(ChronoUnit.MINUTES))
          .orElse(null);
    }

    long corrected() {
      return work.shifts().stream()
          .filter(shift -> sheet.corrected().contains(shift.entry().getId()))
          .count();
    }

    /** What a manager should look at; for more than one shift, with the day of each. */
    String look(boolean single) {
      return work.shifts().stream()
          .map(WorkedShift::entry)
          .filter(shift -> !problems(shift).isEmpty())
          .map(shift ->
              single
                  ? problems(shift)
                  : WorkWeek.dayOf(shift, sheet.timeZone()) + ": " + problems(shift))
          .collect(Collectors.joining("; "));
    }

    private String problems(TimeEntry shift) {
      return shift.state(sheet.now()) == TimeEntry.State.WORKING
          ? "Still at work"
          : shift.problems(sheet.now()).stream()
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
}
