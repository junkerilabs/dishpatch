package dev.manish.dishpatch.shared.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.idempotency.IdempotencyKeyCleanup.ExpiredIdempotencyKeys;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Idempotency keys against the real database, including two requests with one key at once. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class IdempotentRequestsIT {

  private static final Map<String, Object> BODY = Map.of("item", "momo", "quantity", 2);

  @Autowired private IdempotentRequests requests;
  @Autowired private ExpiredIdempotencyKeys expiredKeys;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  private TwoTenants tenants;
  private JdbcClient jdbc;
  private final AtomicInteger runs = new AtomicInteger();

  @BeforeEach
  void createTenants() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(tenantRepository, "idem-" + UUID.randomUUID().toString().substring(0, 8));
  }

  @AfterEach
  void removeTenants() {
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    schemaOwner.jdbc().sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @Test
  void firstRequest_runsAndSavesTheResponse() {
    IdempotentResponse<Receipt> response = placeOrder("key-1", BODY);

    assertThat(response.replayed()).isFalse();
    assertThat(response.status()).isEqualTo(HttpStatus.CREATED);
    assertThat(response.body()).isEqualTo(new Receipt("MS-1", new BigDecimal("12.50")));
    assertThat(runs).hasValue(1);
    assertThat(
            jdbc.sql("select status from idempotency_keys where idempotency_key = 'key-1'")
                .query(String.class)
                .single())
        .isEqualTo("COMPLETED");
  }

  @Test
  void retryWithTheSameBody_getsTheSavedResponseWithoutRunning() {
    placeOrder("key-1", BODY);

    IdempotentResponse<Receipt> retry = placeOrder("key-1", Map.of("quantity", 2, "item", "momo"));

    assertThat(retry.replayed()).isTrue();
    assertThat(retry.status()).isEqualTo(HttpStatus.CREATED);
    assertThat(retry.body()).isEqualTo(new Receipt("MS-1", new BigDecimal("12.50")));
    assertThat(runs).hasValue(1);
  }

  @Test
  void retryWithAnotherBody_isRefused() {
    placeOrder("key-1", BODY);

    assertCode(
        () -> placeOrder("key-1", Map.of("item", "thukpa")),
        IdempotencyErrorCode.IDEMPOTENCY_KEY_REUSED);
    assertThat(runs).hasValue(1);
  }

  @Test
  void nullResponseBody_isSavedAndReplayed() {
    IdempotentRequest request =
        new IdempotentRequest(IdempotentOperation.CREATE_PAYMENT, "user-1", "key-1", BODY);
    Supplier<IdempotentResponse<Receipt>> pay =
        () ->
            inOwner(() ->
                requests.run(request, HttpStatus.ACCEPTED, Receipt.class, () -> countedNull()));

    assertThat(pay.get().body()).isNull();
    IdempotentResponse<Receipt> retry = pay.get();
    assertThat(retry.replayed()).isTrue();
    assertThat(retry.status()).isEqualTo(HttpStatus.ACCEPTED);
    assertThat(retry.body()).isNull();
    assertThat(runs).hasValue(1);
  }

  @Test
  void sameKey_isSeparatePerCallerOperationAndTenant() {
    placeOrder("key-1", BODY);

    inOwner(() ->
        run(new IdempotentRequest(IdempotentOperation.CREATE_ORDER, "user-2", "key-1", BODY)));
    inOwner(() ->
        run(new IdempotentRequest(IdempotentOperation.CREATE_PAYMENT, "user-1", "key-1", BODY)));
    TwoTenants.as(
        tenants.other(),
        () ->
            transaction.execute(status ->
                run(
                    new IdempotentRequest(
                        IdempotentOperation.CREATE_ORDER, "user-1", "key-1", BODY))));

    assertThat(runs).hasValue(4);
  }

  @Test
  void failedRequest_leavesTheKeyFreeForItsRetry() {
    IdempotentRequest request =
        new IdempotentRequest(IdempotentOperation.CREATE_ORDER, "user-1", "key-1", BODY);

    assertThatIllegalStateException()
        .isThrownBy(() ->
            inOwner(() ->
                requests.run(
                    request,
                    HttpStatus.CREATED,
                    Receipt.class,
                    () -> {
                      throw new IllegalStateException("kitchen closed");
                    })));

    assertThat(placeOrder("key-1", BODY).replayed()).isFalse();
    assertThat(runs).hasValue(1);
  }

  @Test
  void unfinishedKey_isInUse() {
    IdempotentRequest request =
        new IdempotentRequest(IdempotentOperation.CREATE_ORDER, "user-1", "key-1", BODY);
    // A caller that swallowed the failure and committed: the key stays unfinished.
    inOwner(() -> {
      try {
        return requests.run(
            request,
            HttpStatus.CREATED,
            Receipt.class,
            () -> {
              throw new IllegalStateException("swallowed");
            });
      } catch (IllegalStateException swallowed) {
        return null;
      }
    });

    assertCode(() -> placeOrder("key-1", BODY), IdempotencyErrorCode.IDEMPOTENCY_KEY_IN_USE);
  }

  @Test
  void expiredKey_isTakenOverByTheNextRequest() {
    placeOrder("key-1", BODY);
    expire("key-1");

    IdempotentResponse<Receipt> later = placeOrder("key-1", Map.of("item", "thukpa"));

    assertThat(later.replayed()).isFalse();
    assertThat(runs).hasValue(2);
  }

  @Test
  void concurrentDuplicate_waitsAndGetsTheFirstResponse() throws Exception {
    CountDownLatch claimed = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    final CompletableFuture<IdempotentResponse<Receipt>> first =
        CompletableFuture.supplyAsync(() ->
            inOwner(() ->
                requests.run(
                    orderRequest("key-1", BODY),
                    HttpStatus.CREATED,
                    Receipt.class,
                    () -> {
                      claimed.countDown();
                      await(release);
                      return counted();
                    })));
    assertThat(claimed.await(10, TimeUnit.SECONDS)).isTrue();

    final CompletableFuture<IdempotentResponse<Receipt>> second =
        CompletableFuture.supplyAsync(() -> placeOrder("key-1", BODY));
    waitUntilBlocked();
    release.countDown();

    assertThat(first.get(10, TimeUnit.SECONDS).replayed()).isFalse();
    IdempotentResponse<Receipt> duplicate = second.get(10, TimeUnit.SECONDS);
    assertThat(duplicate.replayed()).isTrue();
    assertThat(duplicate.body()).isEqualTo(new Receipt("MS-1", new BigDecimal("12.50")));
    assertThat(runs).hasValue(1);
  }

  @Test
  void cleanup_removesOnlyExpiredKeys() {
    placeOrder("old", BODY);
    placeOrder("fresh", BODY);
    expire("old");

    assertThat(expiredKeys.remove()).isGreaterThanOrEqualTo(1);

    assertThat(
            jdbc.sql("select idempotency_key from idempotency_keys where tenant_id = :tenant")
                .param("tenant", tenants.owner().getId())
                .query(String.class)
                .list())
        .containsExactly("fresh");
  }

  private IdempotentResponse<Receipt> placeOrder(String key, Object body) {
    return inOwner(() -> run(orderRequest(key, body)));
  }

  private IdempotentResponse<Receipt> run(IdempotentRequest request) {
    return requests.run(request, HttpStatus.CREATED, Receipt.class, this::counted);
  }

  private static IdempotentRequest orderRequest(String key, Object body) {
    return new IdempotentRequest(IdempotentOperation.CREATE_ORDER, "user-1", key, body);
  }

  private Receipt counted() {
    runs.incrementAndGet();
    return new Receipt("MS-1", new BigDecimal("12.50"));
  }

  private Receipt countedNull() {
    runs.incrementAndGet();
    return null;
  }

  private void expire(String key) {
    jdbc.sql(
            "update idempotency_keys set expires_at = :past "
                + "where tenant_id = :tenant and idempotency_key = :key")
        .param("past", OffsetDateTime.now().minusMinutes(1))
        .param("tenant", tenants.owner().getId())
        .param("key", key)
        .update();
  }

  /** Waits until the second request is blocked on the first one's key row. */
  private void waitUntilBlocked() throws InterruptedException {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    while (jdbc.sql("select count(*) from pg_stat_activity where wait_event_type = 'Lock'")
            .query(Long.class)
            .single()
        == 0) {
      assertThat(Instant.now()).isBefore(deadline);
      Thread.sleep(20);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    }
  }

  private static void assertCode(Runnable attempt, IdempotencyErrorCode code) {
    assertThatThrownBy(attempt::run)
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> transaction.execute(status -> work.get()));
  }

  /** A response body like an order confirmation. */
  record Receipt(String orderNumber, BigDecimal total) {}
}
