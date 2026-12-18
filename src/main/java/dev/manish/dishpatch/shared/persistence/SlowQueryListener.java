package dev.manish.dishpatch.shared.persistence;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logs every JDBC statement that runs at least as long as the configured threshold.
 *
 * <p>The log line has the duration, the outcome, the batch size and the SQL text. Bound parameter
 * values are never logged, because they can hold personal data.
 */
final class SlowQueryListener implements QueryExecutionListener {

  private static final Logger LOG = LoggerFactory.getLogger(SlowQueryListener.class);

  private final long thresholdMillis;

  /**
   * Creates a listener that logs statements running at least as long as the threshold.
   *
   * @param threshold the shortest duration that counts as slow
   */
  SlowQueryListener(Duration threshold) {
    this.thresholdMillis = threshold.toMillis();
  }

  @Override
  public void beforeQuery(ExecutionInfo execution, List<QueryInfo> queries) {
    // Only the elapsed time after the statement finishes is needed.
  }

  @Override
  public void afterQuery(ExecutionInfo execution, List<QueryInfo> queries) {
    long elapsedMillis = execution.getElapsedTime();
    if (elapsedMillis < thresholdMillis || !LOG.isWarnEnabled()) {
      return;
    }
    String sql = queries.stream().map(QueryInfo::getQuery).collect(Collectors.joining("; "));
    LOG.warn(
        "Slow query: {} ms, {}, batch size {}: {}",
        elapsedMillis,
        execution.isSuccess() ? "succeeded" : "failed",
        execution.isBatch() ? execution.getBatchSize() : 0,
        sql);
  }
}
