package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.timeclock.NetSales;
import dev.manish.dishpatch.timeclock.application.PayRates.Wages;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Person;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Sheet;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a location's shifts cost beside what it sold (KAN-513). It is an estimate from the hours and
 * the hourly rates, and no payroll run: taxes, tips and what one person works at two locations are
 * not in it.
 */
@Service
public class LaborCosts {

  private final TimeSheets sheets;
  private final PayRates pay;
  private final NetSales sales;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param sheets the hours
   * @param pay what people earn
   * @param sales what the locations sold
   * @param events publishes audit events
   */
  LaborCosts(TimeSheets sheets, PayRates pay, NetSales sales, ApplicationEventPublisher events) {
    this.sheets = sheets;
    this.pay = pay;
    this.sales = sales;
    this.events = events;
  }

  /**
   * The labor cost of some days.
   *
   * @param staff an owner, or a manager of the location whom an owner allows it
   * @param locationId the location
   * @param asked the days
   * @param everyLocation whether the others where they may read hours are in it too
   * @return the cost at each location, the asked one first
   * @throws DomainException with {@link
   *     dev.manish.dishpatch.timeclock.domain.TimeClockErrorCode#PAY_NOT_ALLOWED} for anybody else,
   *     and as {@link TimeSheets#sheet} does
   */
  @Transactional(readOnly = true)
  public List<AtLocation> of(
      StaffMember staff, UUID locationId, Days.Asked asked, boolean everyLocation) {
    pay.requireSeesPay(staff);
    List<Sheet> read = sheets.read(staff, locationId, asked, everyLocation);
    PaidShifts paid = paid(read);
    return read.stream().map(sheet -> at(sheet, paid)).toList();
  }

  /**
   * What the shifts of some time sheets cost, for a file that says it, which the audit log names.
   *
   * @param staff an owner, or a manager whom an owner allows it
   * @param read the time sheets
   * @return what each of their shifts costs
   * @throws DomainException as {@link #of} does
   */
  @Transactional
  public PaidShifts exported(StaffMember staff, Collection<Sheet> read) {
    pay.requireSeesPay(staff);
    read.forEach(sheet ->
        events.publishEvent(
            new AuditEvent(
                "PAY_EXPORTED",
                AuditEvent.Outcome.SUCCESS,
                null,
                "location",
                sheet.location().id().toString())));
    return paid(read);
  }

  private PaidShifts paid(Collection<Sheet> read) {
    Set<UUID> people =
        read.stream()
            .flatMap(sheet -> sheet.people().stream())
            .map(Person::userId)
            .collect(Collectors.toSet());
    return new PaidShifts(pay.wages(people));
  }

  private AtLocation at(Sheet sheet, PaidShifts paid) {
    Days days = sheet.days();
    Map<LocalDate, BigDecimal> sold =
        sales.byDay(
            sheet.location().id(),
            sheet.timeZone(),
            sheet.location().currency(),
            days.first(),
            days.last());
    Map<LocalDate, List<LaborCost>> costs =
        sheet.people().stream()
            .flatMap(LaborCosts::shifts)
            .collect(
                Collectors.groupingBy(
                    shift -> WorkWeek.dayOf(shift.entry(), sheet.timeZone()),
                    Collectors.mapping(
                        shift -> paid.cost(sheet, List.of(shift)), Collectors.toList())));
    return new AtLocation(
        sheet,
        paid.cost(sheet, sheet.people().stream().flatMap(LaborCosts::shifts).toList()),
        sold.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add),
        Stream.of(costs.keySet(), sold.keySet())
            .flatMap(Collection::stream)
            .distinct()
            .sorted()
            .map(day ->
                new OnDay(
                    day,
                    LaborCost.sum(costs.getOrDefault(day, List.of()).stream()),
                    sold.getOrDefault(day, BigDecimal.ZERO)))
            .toList(),
        sheet.people().stream()
            .collect(
                Collectors.toMap(
                    Person::userId,
                    person -> paid.cost(sheet, shifts(person).toList()),
                    (one, other) -> one)));
  }

  private static Stream<WorkedShift> shifts(Person person) {
    return person.weeks().stream().flatMap(week -> week.shifts().stream());
  }

  /**
   * The labor cost at one location.
   *
   * @param sheet its time sheet
   * @param cost what all shifts cost
   * @param netSales what it sold
   * @param days the days with shifts or sales, earliest first
   * @param people what each person of the time sheet costs
   */
  public record AtLocation(
      Sheet sheet,
      LaborCost cost,
      BigDecimal netSales,
      List<OnDay> days,
      Map<UUID, LaborCost> people) {}

  /**
   * One day. A shift costs on the day it began.
   *
   * @param day the day
   * @param cost what its shifts cost
   * @param netSales what was sold
   */
  public record OnDay(LocalDate day, LaborCost cost, BigDecimal netSales) {}

  /** What shifts cost, each at the rate that its person had on the day it began. */
  public static final class PaidShifts {

    private final Wages wages;

    PaidShifts(Wages wages) {
      this.wages = wages;
    }

    /**
     * What some shifts of a time sheet cost.
     *
     * @param sheet the time sheet
     * @param shifts some of its shifts
     * @return the sum
     */
    public LaborCost cost(Sheet sheet, List<WorkedShift> shifts) {
      int digits = sheet.location().currency().getDefaultFractionDigits();
      return LaborCost.sum(
          shifts.stream()
              .map(shift ->
                  LaborCost.of(
                      shift,
                      wages.on(
                          shift.entry().getUserId(),
                          WorkWeek.dayOf(shift.entry(), sheet.timeZone())),
                      digits)));
    }
  }
}
