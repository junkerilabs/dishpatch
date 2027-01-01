package dev.manish.dishpatch.printing.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.CompletionHandler.OnCompleteRemove;
import com.github.kagkarlsson.scheduler.task.helper.CustomTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.DaySalesReports;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.payment.DrawerReports;
import dev.manish.dishpatch.payment.GiftCardSlips;
import dev.manish.dishpatch.printing.infrastructure.PrintJobRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterRepository;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import java.time.Clock;
import java.time.Duration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Wires printing requests and the print task. The task depends only on {@link OrderPrinter}, never
 * on {@link SchedulerClient}, because db-scheduler builds its scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
public class PrintingTasks {

  /** When a task runs again whose printer did not answer. */
  private static final Duration NEXT_TRY = Duration.ofSeconds(5);

  /**
   * Schedules print tasks for new and accepted orders, reprints and test pages.
   *
   * @param scheduler db-scheduler's client
   * @param settings each location's print settings
   * @param orders reads orders
   * @param printers the printer table
   * @param events publishes audit events
   * @param clock the time source
   * @return the service
   */
  @Bean
  PrintRequests printRequests(
      SchedulerClient scheduler,
      PrintSettings settings,
      OrderLookup orders,
      PrinterRepository printers,
      ApplicationEventPublisher events,
      Clock clock) {
    return new PrintRequests(scheduler, settings, orders, printers, events, clock);
  }

  /**
   * Builds and sends the documents when a print task runs.
   *
   * @param orders reads orders
   * @param drawers reads what drawer sessions came to
   * @param daySales adds up what a location sold on one day
   * @param giftCards reads gift cards
   * @param locations reads each location's name, address and time zone
   * @param settings each location's print settings
   * @param printers the printer table
   * @param stations which stations each printer prints for
   * @param jobs the print job history
   * @param brokers picks the broker for a location
   * @param printing how long a silent printer takes to count as offline
   * @param clock the time source
   * @param transactions saves a new claim code in a transaction of its own
   * @param passwordEncoder hashes a new claim code before it is saved
   * @param branding the platform's name for the claim code page
   * @param events hears of an order that did not print
   * @return the runner
   */
  @Bean
  OrderPrinter orderPrinter(
      OrderLookup orders,
      DrawerReports drawers,
      DaySalesReports daySales,
      GiftCardSlips giftCards,
      LocationProfiles locations,
      PrintSettings settings,
      PrinterRepository printers,
      PrinterStations stations,
      PrintJobRepository jobs,
      PrinterBrokers brokers,
      PrintingSettings printing,
      Clock clock,
      PlatformTransactionManager transactions,
      PasswordEncoder passwordEncoder,
      Branding branding,
      ApplicationEventPublisher events) {
    return new OrderPrinter(
        orders,
        drawers,
        daySales,
        giftCards,
        locations,
        settings,
        printers,
        stations,
        jobs,
        brokers,
        printing,
        clock,
        transactions,
        passwordEncoder,
        branding,
        events);
  }

  /**
   * Runs print tasks. A task that throws, for example when the database is briefly down, is retried
   * with backoff and then kept; printer outcomes themselves are recorded, never thrown. While a
   * printer does not answer, one task waits for it and the others run again soon, so they hold no
   * thread meanwhile (KAN-507).
   *
   * @param printer builds and sends the documents
   * @param clock the time source
   * @return the task
   */
  @Bean
  CustomTask<PrintTask> printTask(OrderPrinter printer, Clock clock) {
    return Tasks.custom(PrintTask.TASK)
        .onFailure(SideEffectRetries.<PrintTask>retryThenKeep())
        .execute((instance, context) ->
            printer.run(instance.getId(), instance.getData())
                ? new OnCompleteRemove<>()
                : (complete, operations) ->
                    operations.reschedule(complete, clock.instant().plus(NEXT_TRY)));
  }
}
