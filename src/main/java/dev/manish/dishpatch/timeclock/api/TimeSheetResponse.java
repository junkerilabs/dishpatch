package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.timeclock.application.TimeSheets.Person;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Sheet;
import dev.manish.dishpatch.timeclock.application.WorkWeek;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The time sheet of some days at one location.
 *
 * @param timeZone the location's time zone
 * @param overtimeAfterHours after how many hours in a week the rest is overtime, or absent for none
 * @param from the first day it covers
 * @param to the last day it covers
 * @param weeks the first day of each week that has one of these days
 * @param people everybody who worked in them, by name
 * @param team everybody who works at the location now, by name, to add a shift for
 * @param correctedEntryIds the shifts that a manager added or changed
 * @param offlineEntryIds the shifts of which a till without a connection sent something later
 */
public record TimeSheetResponse(
    String timeZone,
    Integer overtimeAfterHours,
    LocalDate from,
    LocalDate to,
    List<LocalDate> weeks,
    List<PersonHours> people,
    List<TeamMember> team,
    List<UUID> correctedEntryIds,
    List<UUID> offlineEntryIds) {

  static TimeSheetResponse of(Sheet sheet) {
    return new TimeSheetResponse(
        sheet.timeZone().getId(),
        sheet.rules().overtimeAfterHours(),
        sheet.days().first(),
        sheet.days().last(),
        sheet.weeks(),
        sheet.people().stream().map(person -> PersonHours.of(person, sheet)).toList(),
        sheet.team().stream().map(each -> new TeamMember(each.id(), each.name())).toList(),
        sheet.corrected().stream().sorted().toList(),
        sheet.offline().stream().sorted().toList());
  }

  /**
   * Somebody of the team.
   *
   * @param userId the person
   * @param name their name
   */
  public record TeamMember(UUID userId, String name) {}

  /**
   * One person's hours.
   *
   * @param userId the person
   * @param name their name
   * @param weeks their hours in each week of the time sheet
   */
  public record PersonHours(UUID userId, String name, List<WeekHours> weeks) {

    static PersonHours of(Person person, Sheet sheet) {
      return new PersonHours(
          person.userId(),
          person.name(),
          person.weeks().stream().map(week -> WeekHours.of(week, sheet)).toList());
    }
  }

  /**
   * One person's hours in one week, or on those of its days that the time sheet covers. Overtime
   * goes by the whole week and lands on the days with which the week went over the limit.
   *
   * @param from its first day
   * @param workedMinutes all that counts as work
   * @param overtimeMinutes the part of it that is overtime
   * @param paidBreakMinutes the time on paid breaks, which is part of the work
   * @param unpaidBreakMinutes the time on unpaid breaks, which is not
   * @param notCounted how many shifts miss a time or still go on, and so add nothing
   * @param entries the shifts that began in it, removed ones too
   */
  public record WeekHours(
      LocalDate from,
      long workedMinutes,
      long overtimeMinutes,
      long paidBreakMinutes,
      long unpaidBreakMinutes,
      @Schema(description = "Shifts that miss a time or still go on, and add nothing yet")
          int notCounted,
      List<TimeEntryResponse> entries) {

    static WeekHours of(WorkWeek week, Sheet sheet) {
      return new WeekHours(
          week.from(),
          week.worked().toMinutes(),
          week.overtime().toMinutes(),
          week.paidBreaks().toMinutes(),
          week.unpaidBreaks().toMinutes(),
          week.notCounted(),
          week.shifts().stream()
              .map(shift -> TimeEntryResponse.of(shift.entry(), sheet.timeZone(), sheet.now()))
              .toList());
    }
  }
}
