package dev.manish.dishpatch.shared.idempotency;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs a request at most once per idempotency key, and answers retries with the saved response.
 *
 * <p>The key row is written in the caller's transaction, together with the order or payment the
 * request creates. A concurrent request with the same key therefore waits on the row's unique index
 * until the first transaction ends: if it committed, the second request gets the saved response; if
 * it rolled back, the key is free and the second request runs. No request ever sees a half-finished
 * key, and a failed request leaves nothing behind to block its retry. The cost is that the wait
 * lasts as long as the first transaction, so keep slow outside calls, such as a card network, out
 * of it; Stripe takes the same key for its own idempotency.
 *
 * <p>Keys are kept for 24 hours, as Stripe does. An expired key is taken over by the next request
 * that uses it, and the nightly {@link IdempotencyKeyCleanup} removes the rest.
 *
 * <p>Known shortcut: a caller that catches the request's exception and commits anyway leaves the
 * key unfinished, and retries get {@link IdempotencyErrorCode#IDEMPOTENCY_KEY_IN_USE} until it
 * expires. Let the exception roll the transaction back.
 */
@Component
public class IdempotentRequests {

  private static final String CLAIM =
      """
      INSERT INTO idempotency_keys
          (id, tenant_id, caller, operation, idempotency_key, request_hash, expires_at)
      VALUES (:id, :tenantId, :caller, :operation, :key, :hash, now() + interval '24 hours')
      ON CONFLICT (tenant_id, caller, operation, idempotency_key) DO UPDATE
          SET request_hash = EXCLUDED.request_hash,
              status = 'IN_PROGRESS',
              response_status = NULL,
              response_body = NULL,
              expires_at = EXCLUDED.expires_at
          WHERE idempotency_keys.tenant_id = :tenantId AND idempotency_keys.expires_at <= now()
      RETURNING id
      """;

  private static final String FIND =
      """
      SELECT request_hash, status, response_status, response_body::text AS response_body
      FROM idempotency_keys
      WHERE tenant_id = :tenantId AND caller = :caller AND operation = :operation
          AND idempotency_key = :key
      """;

  private static final String COMPLETE =
      """
      UPDATE idempotency_keys
      SET status = 'COMPLETED', response_status = :status, response_body = CAST(:body AS jsonb)
      WHERE tenant_id = :tenantId AND id = :id
      """;

  private final TenantJdbc jdbc;
  private final JsonMapper json;
  private final JsonMapper canonicalJson;

  /**
   * Creates the service.
   *
   * @param jdbc runs the SQL for the current tenant
   * @param json the application's JSON mapper, which writes saved responses as the API does
   */
  IdempotentRequests(TenantJdbc jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
    // Bodies that differ only in property or map order hash the same, so reordering a record's
    // components in a release does not turn retries into mismatches.
    this.canonicalJson =
        json.rebuild()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .disable(MapperFeature.SORT_CREATOR_PROPERTIES_FIRST)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
  }

  /**
   * Runs the work unless a request with the same key already finished, in which case its saved
   * response is returned without running the work. Call it inside the transaction that does the
   * work, and let the work's exceptions end that transaction.
   *
   * @param request the request and its key
   * @param status the status the work's response is sent with, such as 201
   * @param responseType the response body's type, to read a saved response back
   * @param work creates what the request asks for and returns the response body
   * @param <T> the response body type
   * @return the new response, or the saved one when this is a retry
   * @throws DomainException with {@link IdempotencyErrorCode#IDEMPOTENCY_KEY_REUSED} if the key was
   *     used for a different body, or {@link IdempotencyErrorCode#IDEMPOTENCY_KEY_IN_USE} if the
   *     request with this key never finished
   * @throws IllegalStateException if no transaction is active
   */
  public <T> IdempotentResponse<T> run(
      IdempotentRequest request, HttpStatusCode status, Class<T> responseType, Supplier<T> work) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new IllegalStateException("Idempotent requests run inside the work's transaction");
    }
    String hash = hash(request.body());
    Optional<UUID> claimed =
        jdbc.sql(CLAIM)
            .param("id", UUID.randomUUID())
            .param("caller", request.caller())
            .param("operation", request.operation().name())
            .param("key", request.key())
            .param("hash", hash)
            .query(UUID.class)
            .optional();
    if (claimed.isEmpty()) {
      return saved(request, hash, responseType);
    }
    T body = work.get();
    jdbc.sql(COMPLETE)
        .param("id", claimed.get())
        .param("status", status.value())
        .param("body", body == null ? null : json.writeValueAsString(body))
        .update();
    return new IdempotentResponse<>(status, body, false);
  }

  /**
   * The response saved for a key that was already claimed: replayed when the body matches and the
   * first request finished.
   *
   * @param <T> the response body type
   * @param request the retried request
   * @param hash the retried body's hash
   * @param responseType the response body's type
   * @return the saved response, marked as replayed
   * @throws DomainException if the key was used with another body or its request did not finish
   */
  private <T> IdempotentResponse<T> saved(
      IdempotentRequest request, String hash, Class<T> responseType) {
    SavedKey saved =
        jdbc.sql(FIND)
            .param("caller", request.caller())
            .param("operation", request.operation().name())
            .param("key", request.key())
            .query(SavedKey.class)
            .single();
    if (!saved.requestHash().equals(hash)) {
      throw new DomainException(
          IdempotencyErrorCode.IDEMPOTENCY_KEY_REUSED,
          "This %s was sent before with a different request body"
              .formatted(IdempotentRequest.HEADER));
    }
    if (saved.responseStatus() == null) {
      throw new DomainException(
          IdempotencyErrorCode.IDEMPOTENCY_KEY_IN_USE,
          "A request with this %s did not finish; use a new key"
              .formatted(IdempotentRequest.HEADER));
    }
    T body =
        saved.responseBody() == null ? null : json.readValue(saved.responseBody(), responseType);
    return new IdempotentResponse<>(HttpStatusCode.valueOf(saved.responseStatus()), body, true);
  }

  /** SHA-256 of the body as canonical JSON, in lower-case hex. */
  String hash(Object body) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(canonicalJson.writeValueAsString(body).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException impossible) {
      // Every Java platform must provide SHA-256.
      throw new IllegalStateException(impossible);
    }
  }

  /** A key row that was already there. */
  record SavedKey(String requestHash, String status, Integer responseStatus, String responseBody) {}
}
