package dev.manish.dishpatch.printing.application;

import static dev.manish.dishpatch.printing.infrastructure.MosquittoContainer.OTHER_PRINTER;
import static dev.manish.dishpatch.printing.infrastructure.MosquittoContainer.PRINTER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.SchedulerName;
import com.github.kagkarlsson.scheduler.event.ExecutionInterceptor;
import com.github.kagkarlsson.scheduler.serializer.Jackson3Serializer;
import com.github.kagkarlsson.scheduler.task.Task;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.TestOrders;
import dev.manish.dishpatch.printing.domain.AutoPrint;
import dev.manish.dishpatch.printing.domain.PrintDocument;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.infrastructure.FakePrinter;
import dev.manish.dishpatch.printing.infrastructure.MosquittoContainer;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * From an order to paper: how soon a printer gets its ticket, with the whole application, a real
 * broker and stand-in printers (KAN-472). The scheduler looks for work by itself only once an hour
 * here, so a ticket that arrives was started by its own order and not by the next look.
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=1h")
@Import(PostgresContainerConfiguration.class)
@Testcontainers
class PrintAtOnceIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  /**
   * For a print that nothing may hold up. The application looks for work once an hour here, so
   * whatever prints within this was started at once. It leaves room for a hosted test database,
   * where the queries of one print take more than a second.
   */
  private static final Duration AT_ONCE = Duration.ofSeconds(10);

  /** For what the test waits on but does not time, such as a printer's status. */
  private static final Duration PATIENCE = Duration.ofSeconds(30);

  @Autowired private ApplicationContext beans;
  @Autowired private MqttPrinterConnection connection;
  @Autowired private PrintRequests requests;
  @Autowired private PrintSettings settings;
  @Autowired private TransactionTemplate transactions;
  @Autowired private JdbcClient jdbc;

  private UUID tenant;
  private UUID location;

  @DynamicPropertySource
  static void printing(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.printing.enabled", () -> "true");
    registry.add("dishpatch.printing.host", BROKER::getHost);
    registry.add("dishpatch.printing.port", () -> BROKER.getMappedPort(1883));
    registry.add("dishpatch.printing.tls", () -> "false");
    registry.add("dishpatch.printing.username", () -> MosquittoContainer.WORKER);
    registry.add("dishpatch.printing.password", () -> MosquittoContainer.WORKER_PASSWORD);
  }

  @BeforeEach
  void openRestaurant() {
    await().atMost(PATIENCE).until(connection::isSubscribed);
    // Only one restaurant at a time can have claimed a printer, and an earlier test, of another
    // class too when they share a database, may have left its claim.
    jdbc.sql("update printers set claimed_at = null where cpu_id in (?, ?)")
        .params(PRINTER, OTHER_PRINTER)
        .update();
    tenant = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, 'Print at once')")
        .params(tenant, "print-" + tenant)
        .update();
    location = TestLocations.insert(jdbc, tenant);
    PrintOptions defaults = PrintOptions.DEFAULT;
    asRestaurant(() ->
        settings.replace(
            location,
            IfMatch.require("\"0\""),
            new PrintOptions(
                AutoPrint.ON_PLACED,
                1,
                1,
                defaults.charset(),
                defaults.codeTable(),
                defaults.receipt())));
  }

  @Test
  void paidOrder_startsOnBothPrintersAtOnce_andPrintsOnceOnEach() {
    addPrinter(PRINTER, "KITCHEN");
    addPrinter(OTHER_PRINTER, "RECEIPT");
    UUID order = placeUnpaidOrder();
    try (FakePrinter kitchen = answering(PRINTER);
        FakePrinter counter = answering(OTHER_PRINTER)) {
      pay(order);

      arrives(kitchen, 1);
      arrives(counter, 1);
      await()
          .atMost(PATIENCE)
          .untilAsserted(() -> assertThat(outcomes()).containsExactly("PRINTED", "PRINTED"));
      assertThat(kitchen.jobs()).hasSize(1);
      assertThat(counter.jobs()).hasSize(1);
    }
  }

  @Test
  void paidOrdersEmail_isNotKeptWaitingEither() {
    UUID order = placeUnpaidOrder();

    pay(order);

    await().atMost(AT_ONCE).until(() -> emailTasks(order) == 0);
  }

  @Test
  void eachPress_printsOnePaper_whenTwoServersLookForWork() {
    addPrinter(PRINTER, "KITCHEN");
    UUID order = placeUnpaidOrder();
    int presses = 30;
    AtomicInteger runByOtherServer = new AtomicInteger();
    Scheduler otherServer =
        Scheduler.create(beans.getBean(DataSource.class), beans.getBean("printTask", Task.class))
            .schedulerName(new SchedulerName.Fixed("other-server"))
            .serializer(new Jackson3Serializer())
            .addExecutionInterceptor(beans.getBean(ExecutionInterceptor.class))
            .addExecutionInterceptor((instance, context, chain) -> {
              runByOtherServer.incrementAndGet();
              return chain.proceed(instance, context);
            })
            .pollUsingLockAndFetch(0.5, 1)
            .pollingInterval(Duration.ofMillis(20))
            .alwaysPersistTimestampInUTC()
            .build();
    try (FakePrinter kitchen = answering(PRINTER)) {
      otherServer.start();
      // All due at the same moment and more than one server takes at a time, so both take some.
      asRestaurant(() ->
          transactions.executeWithoutResult(status -> {
            for (int press = 0; press < presses; press++) {
              reprint(order);
            }
          }));

      await()
          .atMost(PATIENCE.multipliedBy(2))
          .untilAsserted(() -> assertThat(outcomes()).hasSize(presses).containsOnly("PRINTED"));
      assertThat(kitchen.jobs())
          .hasSize(presses)
          .extracting(FakePrinter.Job::ticketId)
          .doesNotHaveDuplicates();
      assertThat(runByOtherServer.get()).isBetween(1, presses - 1);
    } finally {
      otherServer.stop();
    }
  }

  @Test
  void printerThatDoesNotAnswer_doesNotHoldUpTheOther() {
    addPrinter(PRINTER, "KITCHEN");
    addPrinter(OTHER_PRINTER, "RECEIPT");
    UUID order = placeUnpaidOrder();
    try (FakePrinter kitchen = answering(PRINTER)) {
      pay(order);

      arrives(kitchen, 1);
      // While the other printer's copy still waits for an answer.
      await().atMost(PATIENCE).until(() -> outcomes().contains("PRINTED"));
    }
  }

  /** KAN-507: a printer that lost its power, which nobody noticed yet. */
  @Test
  void ticketsForSilentPrinter_holdUpNoOtherWork_andPrintOnceWhenItIsBack() {
    addPrinter(PRINTER, "KITCHEN");
    addPrinter(OTHER_PRINTER, "RECEIPT");
    UUID order = placeUnpaidOrder();
    // One more than the tasks that run at once.
    int tickets = 5;
    try (FakePrinter counter = answering(OTHER_PRINTER)) {
      for (int ticket = 0; ticket < tickets; ticket++) {
        reprint(order);
      }
      asRestaurant(() -> requests.reprint(location, order, PrintDocument.CUSTOMER_RECEIPT, null));

      // Well before the silent printer's first ticket gives up.
      await().atMost(PATIENCE).until(() -> counter.jobs().size() == 1);
    }
    try (FakePrinter kitchen = answering(PRINTER)) {
      await()
          .atMost(PATIENCE.multipliedBy(3))
          .untilAsserted(() -> {
            // The application looks every ten seconds; here it never does by itself.
            beans.getBean(Scheduler.class).triggerCheckForDueExecutions();
            assertThat(outcomes()).hasSize(tickets + 1).containsOnly("PRINTED");
          });
      assertThat(kitchen.jobs())
          .extracting(FakePrinter.Job::ticketId)
          .hasSize(tickets)
          .doesNotHaveDuplicates();
    }
  }

  @Test
  void printerBackOnline_getsTheNextTicketAtOnce() {
    addPrinter(PRINTER, "KITCHEN");
    addPrinter(OTHER_PRINTER, "RECEIPT");
    UUID order = placeUnpaidOrder();
    try (FakePrinter kitchen = answering(PRINTER);
        FakePrinter counter = answering(OTHER_PRINTER)) {
      kitchen.send("heartbeat", "1;[%s];9800".formatted(PRINTER));
      await().atMost(PATIENCE).until(() -> isOnline(PRINTER));
      kitchen.send("heartbeat", "0;[%s];9800".formatted(PRINTER));
      await().atMost(PATIENCE).until(() -> !isOnline(PRINTER));
      reprint(order);
      await()
          .atMost(AT_ONCE)
          .untilAsserted(() -> assertThat(outcomes()).containsExactly("NOT_RECEIVED"));

      kitchen.send("heartbeat", "1;[%s];9800".formatted(PRINTER));
      await().atMost(PATIENCE).until(() -> isOnline(PRINTER));
      pay(order);

      arrives(kitchen, 1);
      arrives(counter, 1);
      reprint(order);
      arrives(kitchen, 2);
    }
  }

  /** Places a card order; nothing prints until {@link #pay} records its payment. */
  private UUID placeUnpaidOrder() {
    return TestOrders.place(beans, tenant, location, "DT-9001");
  }

  /**
   * Records the payment, which asks for the order's prints. The transaction stays open for a moment
   * after that, as a real one does, so a look for work that comes before the commit finds nothing.
   */
  private void pay(UUID order) {
    asRestaurant(() ->
        transactions.executeWithoutResult(status -> {
          beans.publishEvent(new OrderPaid(order, location));
          LockSupport.parkNanos(Duration.ofMillis(300).toNanos());
        }));
  }

  private void reprint(UUID order) {
    asRestaurant(() -> requests.reprint(location, order, PrintDocument.KITCHEN_TICKET, null));
  }

  // The scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private void asRestaurant(Runnable action) {
    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      action.run();
    }
  }

  private static void arrives(FakePrinter printer, int jobs) {
    await().atMost(AT_ONCE).until(() -> printer.jobs().size() >= jobs);
  }

  private List<String> outcomes() {
    return jdbc.sql("select coalesce(outcome, '-') from print_jobs where location_id = ?")
        .param(location)
        .query(String.class)
        .list();
  }

  /** The order's confirmation email while it waits or is being written; a sent one is gone. */
  private int emailTasks(UUID order) {
    return jdbc.sql(
            """
            select count(*) from scheduled_tasks
             where task_name = 'notification-order-confirmation' and task_instance = ?
            """)
        .param(order.toString())
        .query(Integer.class)
        .single();
  }

  private boolean isOnline(String cpuId) {
    return jdbc.sql(
            """
            select last_seen_at is not null and not signed_off
              from printers where location_id = ? and cpu_id = ?
            """)
        .params(location, cpuId)
        .query(Boolean.class)
        .single();
  }

  private void addPrinter(String cpuId, String role) {
    jdbc.sql(
            """
            insert into printers (id, tenant_id, location_id, cpu_id, name, role, claimed_at)
            values (?, ?, ?, ?, ?, ?, now())
            """)
        .params(UUID.randomUUID(), tenant, location, cpuId, cpuId, role)
        .update();
  }

  /** A printer that prints whatever it gets. */
  private static FakePrinter answering(String cpuId) {
    return new FakePrinter(
        BROKER,
        cpuId,
        (n, ticket) ->
            List.of(
                "3;[%s];9800;%s-Received".formatted(cpuId, ticket),
                "4;[%s];9800;%s".formatted(cpuId, ticket)));
  }
}
