package dev.manish.dishpatch.platform.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.order.TestOrders;
import dev.manish.dishpatch.platform.domain.ArchivedRecord;
import dev.manish.dishpatch.platform.domain.ArchivedRecord.Kind;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantErrorCode;
import dev.manish.dishpatch.platform.infrastructure.ArchivedRecordRows;
import dev.manish.dishpatch.platform.infrastructure.ArchivedRecordRows.ArchivedOrder;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Archiving against PostgreSQL (KAN-188): off by default, only finished records past their period
 * leave the live tables, nothing of them is lost, and an operator can put one back.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class RecordArchiveIT {

  private static final Duration MONTH = Duration.ofDays(30);

  private static final RecordArchiveProperties EVERYTHING =
      new RecordArchiveProperties(
          Period.ofYears(4), Period.ofYears(4), Period.ofYears(4), false, MONTH);

  private static final ArchivedRecord.Filter ALL =
      new ArchivedRecord.Filter(null, null, null, null, null);

  /**
   * Every row of an order that is archived with it, as text. Lookup links and printed tickets go
   * with the order and are not kept.
   */
  private static final String ORDER_ROWS =
      """
      select 'order ' || cast(to_jsonb(o) as text) from orders o where o.id = :id
      union all select 'item ' || cast(to_jsonb(i) as text) from order_items i
                 where i.order_id = :id
      union all select 'modifier ' || cast(to_jsonb(m) as text) from order_item_modifiers m
                  join order_items i on i.id = m.order_item_id where i.order_id = :id
      union all select 'history ' || cast(to_jsonb(h) as text) from order_status_history h
                 where h.order_id = :id
      union all select 'payment ' || cast(to_jsonb(p) as text) from payments p
                 where p.order_id = :id
      union all select 'refund ' || cast(to_jsonb(r) as text) from refunds r
                 where r.order_id = :id
      union all select 'refunded ' || cast(to_jsonb(ri) as text) from refund_items ri
                  join refunds r on r.id = ri.refund_id where r.order_id = :id
      union all select 'delivery ' || cast(to_jsonb(d) as text) from deliveries d
                 where d.order_id = :id
      union all select 'driver ' || cast(to_jsonb(e) as text) from delivery_events e
                  join deliveries d on d.id = e.delivery_id where d.order_id = :id
      union all select 'dispute ' || cast(to_jsonb(d) as text) from disputes d
                 where d.order_id = :id
      """;

  @Autowired private ApplicationContext beans;
  @Autowired private JdbcClient jdbc;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private TransactionOperations transactions;
  @Autowired private TenantRepository tenants;
  @Autowired private ArchivedRecordRows rows;
  @Autowired private ArchivedRecords records;
  @Autowired private ArchivedCustomerRecords customerRecords;
  @Autowired private RecordArchiveProperties configured;

  private UUID tenantId;
  private UUID locationId;

  @BeforeEach
  void addRestaurant() {
    tenantId = tenants.save(new Tenant("archive-" + UUID.randomUUID(), "Archive")).getId();
    locationId = TestLocations.insert(jdbc, tenantId);
  }

  @Test
  void byDefault_nothingIsArchived() {
    UUID order = finishedOrder("AR-0001", 20);
    UUID event = auditEvent(20);

    RecordArchive.archive(rows, configured);

    assertThat(orderRows(order)).isNotEmpty();
    assertThat(auditEvents(event)).isOne();
    assertThat(records.list(tenantId, ALL, 10)).isEmpty();
  }

  @Test
  void oldFinishedOrder_leavesWithEverythingOfIt_andComesBackTheSame() {
    final UUID recent = finishedOrder("AR-0003", 3);
    UUID old = finishedOrder("AR-0002", 5);
    addEverythingElse(old, "SUCCEEDED", true);
    final List<String> before = orderRows(old);
    // Every table is covered: the order, two lines, a modifier, and one row or more of the rest.
    assertThat(before.stream().map(row -> row.substring(0, row.indexOf(' '))).distinct())
        .hasSize(10);

    RecordArchive.archive(rows, EVERYTHING);

    assertThat(orderRows(old)).isEmpty();
    assertThat(orderRows(recent)).isNotEmpty();
    ArchivedRecord archived =
        records
            .list(tenantId, new ArchivedRecord.Filter(Kind.ORDER, "AR-0002", null, null, null), 10)
            .getFirst();
    assertThat(archived.id()).isEqualTo(old);
    assertThat(archived.anonymized()).isFalse();
    assertThat(archived.restoredUntil()).isNull();
    // What counts past orders still finds the coupon's use.
    assertThat(count("select count(*) from coupon_redemptions where order_id = :id", old)).isOne();

    ArchivedRecord restored = records.restore(tenantId, old);

    assertThat(orderRows(old)).containsExactlyInAnyOrderElementsOf(before);
    assertThat(restored.restoredUntil()).isAfter(Instant.now().plus(Duration.ofDays(29)));
    RecordArchive.archive(rows, EVERYTHING);
    assertThat(orderRows(old)).isNotEmpty();
    // Its time is up, but it is still there until the night: asking again starts anew.
    endRestoration(old);
    assertThat(records.restore(tenantId, old).restoredUntil())
        .isAfterOrEqualTo(restored.restoredUntil());
    RecordArchive.archive(rows, EVERYTHING);
    assertThat(orderRows(old)).containsExactlyInAnyOrderElementsOf(before);
    endRestoration(old);
    RecordArchive.archive(rows, EVERYTHING);
    assertThat(orderRows(old)).isEmpty();
    records.restore(tenantId, old);
    assertThat(orderRows(old)).containsExactlyInAnyOrderElementsOf(before);
  }

  @Test
  void orderWithSomethingStillOpenOrNotInItsDaysSummary_stays() {
    UUID open = finishedOrder("AR-0004", 5);
    jdbc.sql("update orders set status = 'READY' where id = ?").param(open).update();
    UUID refunding = finishedOrder("AR-0005", 5);
    addEverythingElse(refunding, "PENDING", true);
    UUID disputed = finishedOrder("AR-0006", 5);
    addEverythingElse(disputed, "SUCCEEDED", false);
    // Without its day's summary the sales reports would lose the order.
    final UUID notAddedUp = finishedOrder("AR-0009", 5);
    jdbc.sql("update sales_days set stale = true where tenant_id = ?").param(tenantId).update();

    RecordArchive.archive(rows, EVERYTHING);

    assertThat(orderRows(open)).isNotEmpty();
    assertThat(orderRows(refunding)).isNotEmpty();
    assertThat(orderRows(disputed)).isNotEmpty();
    assertThat(orderRows(notAddedUp)).isNotEmpty();
  }

  @Test
  void anonymizedOrder_losesThePersonAndKeepsTheMoney() {
    UUID order = finishedOrder("AR-0007", 5);
    addEverythingElse(order, "SUCCEEDED", true);
    jdbc.sql("update orders set label = 'Maria table' where id = ?").param(order).update();
    final String total = text("select total::text from orders where id = :id", order);
    String email = text("select guest_email from orders where id = :id", order);

    RecordArchive.archive(
        rows, new RecordArchiveProperties(Period.ofYears(4), null, null, true, MONTH));

    String document = text("select document::text from archived_records where id = :id", order);
    assertThat(document)
        .doesNotContain(email)
        .doesNotContain("no onions")
        .doesNotContain("Maria table")
        .doesNotContain("home-address")
        .contains("Burger");
    assertThat(records.restore(tenantId, order).anonymized()).isTrue();
    assertThat(text("select guest_name from orders where id = :id", order)).isEqualTo("Removed");
    assertThat(text("select total::text from orders where id = :id", order)).isEqualTo(total);
    // The person is gone for good, so the record keeps saying so when the setting is off later.
    endRestoration(order);
    RecordArchive.archive(rows, EVERYTHING);
    assertThat(orderRows(order)).isEmpty();
    assertThat(records.list(tenantId, ALL, 10))
        .singleElement()
        .extracting(ArchivedRecord::anonymized)
        .isEqualTo(true);
  }

  @Test
  void orderRestoredWhileTheNightlyRunStarts_stays() {
    UUID order = finishedOrder("AR-0010", 5);
    RecordArchive.archive(rows, EVERYTHING);
    records.restore(tenantId, order);
    endRestoration(order);

    CompletableFuture<Void> run =
        transactions.execute(status -> {
          records.restore(tenantId, order);
          CompletableFuture<Void> started =
              CompletableFuture.runAsync(() -> RecordArchive.archive(rows, EVERYTHING));
          await().until(() -> waitsForLock("archive_orders"));
          return started;
        });
    run.orTimeout(30, TimeUnit.SECONDS).join();

    assertThat(orderRows(order)).isNotEmpty();
  }

  @Test
  void orderRestoredTwiceAtOnce_comesBackOnce() {
    UUID order = finishedOrder("AR-0012", 5);
    RecordArchive.archive(rows, EVERYTHING);

    CompletableFuture<ArchivedRecord> second =
        transactions.execute(status -> {
          records.restore(tenantId, order);
          CompletableFuture<ArchivedRecord> started =
              CompletableFuture.supplyAsync(() -> records.restore(tenantId, order));
          await().until(() -> waitsForLock("restore_archived_record"));
          return started;
        });

    assertThat(second.orTimeout(30, TimeUnit.SECONDS).join().restoredUntil()).isNotNull();
    assertThat(orderRows(order)).isNotEmpty();
  }

  @Test
  void recordsOfTheSameMoment_areEachOnOnePage() {
    List<UUID> events = List.of(auditEvent(5), auditEvent(5), auditEvent(5));
    RecordArchive.archive(rows, EVERYTHING);
    schemaOwner
        .jdbc()
        .sql("update archived_records set occurred_at = '2020-01-01Z' where tenant_id = ?")
        .param(tenantId)
        .update();

    List<UUID> listed = new ArrayList<>();
    ArchivedRecord.Position after = null;
    for (int page = 0; page < events.size(); page++) {
      ArchivedRecord found =
          records
              .list(tenantId, new ArchivedRecord.Filter(null, "TEST_EVENT", null, null, after), 1)
              .getFirst();
      listed.add(found.id());
      after = new ArchivedRecord.Position(found.occurredAt(), found.id());
    }

    assertThat(listed).containsExactlyInAnyOrderElementsOf(events);
    assertThat(records.list(tenantId, new ArchivedRecord.Filter(null, null, null, null, after), 1))
        .isEmpty();
  }

  @Test
  void deletedCustomer_isTakenOutOfTheirArchivedOrders() {
    UUID order = finishedOrder("AR-0011", 5);
    addEverythingElse(order, "SUCCEEDED", true);
    String email = text("select guest_email from orders where id = :id", order);
    RecordArchive.archive(rows, EVERYTHING);
    CustomerIdentity customer = new CustomerIdentity(UUID.randomUUID(), email);
    CustomerIdentity someoneElse = new CustomerIdentity(UUID.randomUUID(), TestData.email());

    assertThat(exportedOrders(someoneElse)).isEmpty();
    assertThat(exportedOrders(customer))
        .singleElement()
        .satisfies(archived -> {
          assertThat(archived.orderNumber()).isEqualTo("AR-0011");
          assertThat(archived.items()).containsExactlyInAnyOrder("Burger", "Cola");
        });

    inRestaurant(() -> customerRecords.erase(someoneElse));
    assertThat(exportedOrders(customer)).hasSize(1);
    inRestaurant(() -> customerRecords.erase(customer));

    assertThat(exportedOrders(customer)).isEmpty();
    assertThat(text("select document::text from archived_records where id = :id", order))
        .doesNotContain(email)
        .doesNotContain("no onions")
        .doesNotContain("home-address")
        .contains("Burger");
    assertThat(records.restore(tenantId, order).anonymized()).isTrue();
  }

  @Test
  void oldEvents_leaveAndComeBack_andTheAuditLogStaysAppendOnly() {
    UUID old = auditEvent(5);
    UUID recent = auditEvent(3);
    final UUID finished = integrationEvent(true);
    final UUID waiting = integrationEvent(false);

    RecordArchive.archive(rows, EVERYTHING);

    assertThat(auditEvents(old)).isZero();
    assertThat(auditEvents(recent)).isOne();
    assertThat(integrationEvents(finished)).isZero();
    assertThat(integrationEvents(waiting)).isOne();
    assertThatThrownBy(() ->
            schemaOwner.jdbc().sql("delete from audit_events where id = ?").param(recent).update())
        .hasMessageContaining("append-only");

    records.restore(tenantId, old);
    records.restore(tenantId, finished);

    assertThat(auditEvents(old)).isOne();
    assertThat(integrationEvents(finished)).isOne();
  }

  @Test
  void restore_answersNotFoundForAnotherRestaurantsRecord_andConflictWhenItsPlaceIsGone() {
    UUID order = finishedOrder("AR-0008", 5);
    RecordArchive.archive(rows, EVERYTHING);
    UUID other = tenants.save(new Tenant("other-" + UUID.randomUUID(), "Other")).getId();

    assertThatThrownBy(() -> records.restore(other, order))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused -> assertThat(refused.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));

    schemaOwner
        .jdbc()
        .sql(
            """
            update archived_records
               set document = jsonb_set(document, '{orders,0,location_id}', to_jsonb(cast(? as text)))
             where id = ?
            """)
        .params(UUID.randomUUID().toString(), order)
        .update();
    assertThatThrownBy(() -> records.restore(tenantId, order))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused ->
                assertThat(refused.code())
                    .isEqualTo(TenantErrorCode.ARCHIVED_RECORD_NOT_RESTORABLE));
    assertThat(records.list(tenantId, ALL, 10))
        .singleElement()
        .extracting(ArchivedRecord::restoredUntil)
        .isNull();
  }

  @Test
  void databaseItself_refusesShorterPeriods() {
    Period threeYears = Period.ofYears(3);
    Period elevenMonths = Period.ofMonths(11);

    assertThatThrownBy(() -> rows.archiveOrders(threeYears, 1, false))
        .hasMessageContaining("stay at least 4 years");
    assertThatThrownBy(() -> rows.archiveAuditEvents(elevenMonths, 1))
        .hasMessageContaining("stay at least 1 year");
    assertThatThrownBy(() -> rows.archiveIntegrationEvents(elevenMonths, 1))
        .hasMessageContaining("stay at least 1 year");
  }

  @Test
  void orderThatNoLongerFits_isRefusedWithoutItsDataInTheLog(CapturedOutput output) {
    UUID order = finishedOrder("AR-0013", 5);
    final String email = text("select guest_email from orders where id = :id", order);
    RecordArchive.archive(rows, EVERYTHING);
    schemaOwner
        .jdbc()
        .sql(
            """
            update archived_records
               set document = jsonb_set(document, '{orders,0,status}', '"UNKNOWN"') where id = ?
            """)
        .param(order)
        .update();

    assertThatThrownBy(() -> records.restore(tenantId, order)).isInstanceOf(DomainException.class);

    assertThat(output).contains("ck_orders_status").doesNotContain(email);
  }

  /**
   * A new table that points at an archived one makes archive_orders refuse the order, so it needs a
   * decision: archive its rows with the order, delete them, or drop its foreign key.
   */
  @Test
  void everyTablePointingAtAnOrder_isHandledByArchiveOrders() {
    assertThat(
            jdbc.sql(
                    """
                    select distinct cast(cast(conrelid as regclass) as text) from pg_constraint
                     where contype = 'f'
                       and cast(cast(confrelid as regclass) as text) in
                           ('orders', 'order_items', 'order_item_modifiers', 'payments', 'refunds',
                            'disputes', 'deliveries')
                    """)
                .query(String.class)
                .list())
        .containsExactlyInAnyOrder(
            "order_items",
            "order_item_modifiers",
            "order_status_history",
            "payments",
            "refunds",
            "refund_items",
            "disputes",
            "deliveries",
            "delivery_events",
            "guest_order_links",
            "print_jobs",
            // Not kept (KAN-370): kitchensMarks_goWithTheOrder.
            "kitchen_tickets",
            "kitchen_bumps",
            "kitchen_done_lines",
            // Deleted after 90 days (PhoneCallRetention), years before the order is archived.
            "phone_calls",
            // Not kept (KAN-439): otherTillsEntry_goesWithTheOrder.
            "other_till_entries",
            // Not kept (KAN-414): guestsPhone_goesWithTheOrder.
            "push_phones");
  }

  /** What a cook ticked years ago is no record worth keeping, and must not hold the order back. */
  @Test
  void kitchensMarks_goWithTheOrder() {
    UUID old = finishedOrder("AR-0014", 5);
    jdbc.sql(
            """
            with station as (
              insert into kitchen_stations (id, tenant_id, location_id, name, color, sort_order)
              select gen_random_uuid(), tenant_id, location_id, 'Grill', '#1f8a4c', 0 from orders
               where id = :id
              returning id, tenant_id),
            ticket as (
              insert into kitchen_tickets (id, tenant_id, location_id, order_id, closed_at)
              select gen_random_uuid(), tenant_id, location_id, id, now() from orders where id = :id),
            bump as (
              insert into kitchen_bumps (id, tenant_id, order_id, station_id, bumped_at)
              select gen_random_uuid(), tenant_id, :id, id, now() from station)
            insert into kitchen_done_lines (id, tenant_id, order_id, order_item_id)
            select gen_random_uuid(), tenant_id, order_id, id from order_items where order_id = :id
            """)
        .param("id", old)
        .update();

    RecordArchive.archive(rows, EVERYTHING);

    assertThat(orderRows(old)).isEmpty();
    for (String table : List.of("kitchen_tickets", "kitchen_bumps", "kitchen_done_lines")) {
      assertThat(count("select count(*) from %s where order_id = :id".formatted(table), old))
          .as(table)
          .isZero();
    }
    records.restore(tenantId, old);
    assertThat(orderRows(old)).isNotEmpty();
  }

  /** Messages about an order are over long before; a phone that is left must not hold it back. */
  @Test
  void guestsPhone_goesWithTheOrder() {
    UUID old = finishedOrder("AR-0016", 5);
    jdbc.sql(
            """
            insert into push_phones (id, tenant_id, app, push_token, order_id)
            select gen_random_uuid(), tenant_id, 'CUSTOMER', 'ExponentPushToken[old]', id
              from orders where id = :id
            """)
        .param("id", old)
        .update();

    RecordArchive.archive(rows, EVERYTHING);

    assertThat(orderRows(old)).isEmpty();
    assertThat(count("select count(*) from push_phones where order_id = :id", old)).isZero();
  }

  /** How it once got into another till is asked about for days, not years. */
  @Test
  void otherTillsEntry_goesWithTheOrder() {
    UUID old = finishedOrder("AR-0015", 5);
    jdbc.sql(
            """
            insert into other_till_entries
                   (id, tenant_id, location_id, order_id, state, other_number, order_version,
                    reported_at)
            select gen_random_uuid(), tenant_id, location_id, id, 'IN', '1057', 0, now()
              from orders where id = :id
            """)
        .param("id", old)
        .update();

    RecordArchive.archive(rows, EVERYTHING);

    assertThat(orderRows(old)).isEmpty();
    assertThat(count("select count(*) from other_till_entries where order_id = :id", old)).isZero();
  }

  private List<ArchivedOrder> exportedOrders(CustomerIdentity customer) {
    return inRestaurant(() -> rows.ordersOf(customer, 10));
  }

  // The scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private <T> T inRestaurant(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return work.get();
    }
  }

  private void inRestaurant(Runnable work) {
    inRestaurant(() -> {
      work.run();
      return null;
    });
  }

  /** Each order gets a restaurant of its own, because the fixture adds a menu with it. */
  private UUID finishedOrder(String number, int yearsAgo) {
    addRestaurant();
    UUID id = TestOrders.place(beans, tenantId, locationId, number);
    jdbc.sql(
            """
            update orders set status = 'PICKED_UP', placed_at = now() - make_interval(years => ?)
             where id = ?
            """)
        .params(yearsAgo, id)
        .update();
    // The nightly summary of the order's day.
    jdbc.sql(
            """
            insert into sales_days (id, tenant_id, location_id, day, time_zone, stale)
            select gen_random_uuid(), o.tenant_id, o.location_id,
                   cast(o.placed_at at time zone l.time_zone as date), l.time_zone, false
              from orders o join locations l on l.id = o.location_id
             where o.id = ?
            """)
        .param(id)
        .update();
    return id;
  }

  private boolean waitsForLock(String function) {
    return schemaOwner
        .jdbc()
        .sql(
            """
            select exists (select 1 from pg_stat_activity
                            where datname = current_database() and wait_event_type = 'Lock'
                              and query like ?)
            """)
        .param("%%%s%%".formatted(function))
        .query(Boolean.class)
        .single();
  }

  private void endRestoration(UUID id) {
    schemaOwner
        .jdbc()
        .sql("update archived_records set restored_until = now() where id = ?")
        .param(id)
        .update();
  }

  /** A coupon use, a delivery, a payment, a refund of one item and a dispute. */
  private void addEverythingElse(UUID order, String refundStatus, boolean disputeClosed) {
    UUID payment = UUID.randomUUID();
    UUID refund = UUID.randomUUID();
    jdbc.sql(
            """
            insert into coupon_redemptions (id, tenant_id, coupon_id, order_id, status, discount,
                                            currency)
            select gen_random_uuid(), tenant_id, coupon_id, id, 'USED', 2, 'USD' from orders
             where id = ?
            """)
        .param(order)
        .update();
    jdbc.sql(
            """
            with delivery as (
              insert into deliveries (id, tenant_id, location_id, order_id, status, tracking_url,
                                      problem)
              select gen_random_uuid(), tenant_id, location_id, id, 'DELIVERED',
                     'https://track.example/home-address', 'No driver found home-address'
                from orders where id = ?
              returning id, tenant_id)
            insert into delivery_events (id, tenant_id, delivery_id, name, occurred_at)
            select gen_random_uuid(), tenant_id, id, 'DASHER_DROPPED_OFF', now() from delivery
            """)
        .param(order)
        .update();
    jdbc.sql(
            """
            insert into payments (id, tenant_id, order_id, location_id, attempt, provider,
                                  external_id, status, amount, currency)
            values (?, ?, ?, ?, 1, 'STRIPE', ?, 'SUCCEEDED', 10, 'USD')
            """)
        .params(payment, tenantId, order, locationId, "pi_" + TestData.hex(24))
        .update();
    jdbc.sql(
            """
            insert into refunds (id, tenant_id, order_id, payment_id, location_id, kind, amount,
                                 currency, reason, paid_back_in_full, status, source, external_id)
            values (?, ?, ?, ?, ?, 'ITEMS', 2, 'USD', 'Cold', false, ?, 'STRIPE_DASHBOARD', ?)
            """)
        .params(
            refund, tenantId, order, payment, locationId, refundStatus, "re_" + TestData.hex(24))
        .update();
    jdbc.sql(
            """
            insert into refund_items (id, tenant_id, refund_id, order_item_id, units)
            select gen_random_uuid(), tenant_id, ?, id, 1 from order_items
             where order_id = ? order by line_number fetch first row only
            """)
        .params(refund, order)
        .update();
    jdbc.sql(
            """
            insert into disputes (id, tenant_id, order_id, payment_id, location_id, external_id,
                                  charge_id, amount, currency, reason, status, outcome, closed_at)
            values (gen_random_uuid(), ?, ?, ?, ?, ?, ?, 10, 'USD', 'fraudulent', ?,
                    case when ? then 'WON' end, case when ? then now() end)
            """)
        .params(
            tenantId,
            order,
            payment,
            locationId,
            "du_" + TestData.hex(24),
            "ch_" + TestData.hex(24),
            disputeClosed ? "WON" : "NEEDS_RESPONSE",
            disputeClosed,
            disputeClosed)
        .update();
  }

  private UUID auditEvent(int yearsAgo) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into audit_events (id, tenant_id, action, outcome, created_at)
            values (?, ?, 'TEST_EVENT', 'SUCCESS', now() - make_interval(years => ?))
            """)
        .params(id, tenantId, yearsAgo)
        .update();
    return id;
  }

  private UUID integrationEvent(boolean finished) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into integration_events (id, tenant_id, location_id, provider, direction,
                                            external_event_id, event_type, payload, status,
                                            processed_at)
            values (?, ?, ?, 'STRIPE', 'INBOUND', ?, 'charge.refunded', '{}',
                    case when ? then 'PROCESSED' else 'RECEIVED' end,
                    case when ? then now() - interval '5 years' end)
            """)
        .params(id, tenantId, locationId, "evt_" + TestData.hex(24), finished, finished)
        .update();
    return id;
  }

  private List<String> orderRows(UUID order) {
    return jdbc.sql(ORDER_ROWS).param("id", order).query(String.class).list();
  }

  private long auditEvents(UUID id) {
    return count("select count(*) from audit_events where id = :id", id);
  }

  private long integrationEvents(UUID id) {
    return count("select count(*) from integration_events where id = :id", id);
  }

  private long count(String sql, UUID id) {
    return jdbc.sql(sql).param("id", id).query(Long.class).single();
  }

  private String text(String sql, UUID id) {
    return jdbc.sql(sql).param("id", id).query(String.class).single();
  }
}
