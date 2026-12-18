package dev.manish.dishpatch.shared.tenancy;

import dev.manish.dishpatch.shared.logging.LogFields;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;

/**
 * The tenant the current request or job acts for.
 *
 * <p>The tenant is bound to the running thread for the length of a {@link Scope}: {@code try (var
 * scope = TenantContext.open(tenantId)) { ... }}. Closing the scope restores whatever was bound
 * before, so a request thread, pooled or virtual, never carries a tenant into its next task. While
 * a tenant is bound it is also the {@code tenantId} field of every log line. Javac's {@code try}
 * lint reports a scope that is never read inside the block; suppress it with
 * {@code @SuppressWarnings("try")} on that method.
 *
 * <p>Java 25's {@code ScopedValue} is the platform type for this, but it is a preview API on Java
 * 21, which the build targets. A request-scoped bean would not reach background jobs, which also
 * act for a tenant. This class keeps the same open-and-close shape, so it can move to {@code
 * ScopedValue} when the build moves to Java 25.
 */
public final class TenantContext {

  /**
   * Request attribute holding the tenant a request was resolved to. It outlives the scope, so the
   * request's completion log line, written after the scope closes, still names the tenant.
   */
  public static final String REQUEST_ATTRIBUTE = TenantContext.class.getName() + ".tenantId";

  private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

  /** Static access only. */
  private TenantContext() {}

  /**
   * Binds a tenant to this thread until the returned scope is closed.
   *
   * @param tenantId the tenant to act for
   * @return the scope; close it, best with try-with-resources, to restore the previous tenant
   */
  public static Scope open(UUID tenantId) {
    if (tenantId == null) {
      throw new IllegalArgumentException("tenantId must not be null");
    }
    UUID previous = CURRENT.get();
    bind(tenantId);
    return () -> bind(previous);
  }

  /**
   * The tenant bound to this thread, if any.
   *
   * @return the tenant id, or empty outside a tenant scope
   */
  public static Optional<UUID> current() {
    return Optional.ofNullable(CURRENT.get());
  }

  /**
   * The tenant bound to this thread, for code that only runs inside a tenant scope.
   *
   * @return the tenant id
   * @throws IllegalStateException if no tenant is bound, which is a programming error
   */
  public static UUID require() {
    UUID tenantId = CURRENT.get();
    if (tenantId == null) {
      throw new IllegalStateException("No tenant is bound to this thread");
    }
    return tenantId;
  }

  /**
   * Makes a tenant, or none, the current one for this thread and its log lines.
   *
   * @param tenantId the tenant to bind, or {@code null} to clear the binding
   */
  private static void bind(UUID tenantId) {
    if (tenantId == null) {
      CURRENT.remove();
      MDC.remove(LogFields.TENANT_ID);
    } else {
      CURRENT.set(tenantId);
      MDC.put(LogFields.TENANT_ID, tenantId.toString());
    }
  }

  /** A tenant binding that ends, and restores the previous one, when it is closed. */
  @FunctionalInterface
  public interface Scope extends AutoCloseable {

    /** Restores the tenant that was bound before this scope opened. Never throws. */
    @Override
    void close();
  }
}
