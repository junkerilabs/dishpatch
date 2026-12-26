package dev.manish.dishpatch.shared.persistence;

import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;

/**
 * Remembers, while a {@link ReportTransaction} method runs, that this thread is making a report.
 *
 * <p>Spring's read-only routing sends every read-only transaction to the replica and does not pass
 * on which annotation started it, so the connection cannot tell a report from other reads without
 * this. It runs outside the transaction, which takes its connection inside it.
 */
final class ReportScope implements MethodInterceptor {

  private static final ThreadLocal<Boolean> REPORTING = ThreadLocal.withInitial(() -> false);

  static boolean isReporting() {
    return REPORTING.get();
  }

  @Override
  public Object invoke(MethodInvocation invocation) throws Throwable {
    boolean outer = REPORTING.get();
    REPORTING.set(true);
    try {
      return invocation.proceed();
    } finally {
      if (outer) {
        REPORTING.set(true);
      } else {
        REPORTING.remove();
      }
    }
  }
}
