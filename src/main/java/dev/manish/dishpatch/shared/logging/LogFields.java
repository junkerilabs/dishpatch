package dev.manish.dishpatch.shared.logging;

/**
 * Names of the context fields every log line can carry.
 *
 * <p>They are MDC keys, so the structured log formatter writes them as top-level JSON members of
 * each line logged while they are set. The request id is set for every request; the tenant and user
 * are set once tenancy and authentication know them.
 */
public final class LogFields {

  /** The correlation id of the request or job, also returned as {@code X-Request-Id}. */
  public static final String REQUEST_ID = "requestId";

  /** The tenant the request acts for, once it is resolved. */
  public static final String TENANT_ID = "tenantId";

  /** The signed-in user, once authenticated. */
  public static final String USER_ID = "userId";

  /** The trace the line belongs to (KAN-187), set by Micrometer Tracing under its own name. */
  public static final String TRACE_ID = "traceId";

  /** The span within the trace, set like {@link #TRACE_ID}. */
  public static final String SPAN_ID = "spanId";

  /** Constants only. */
  private LogFields() {}
}
