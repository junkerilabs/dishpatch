package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import java.time.Duration;
import java.util.List;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class SlowQueryListenerTest {

  private final SlowQueryListener listener = new SlowQueryListener(Duration.ofMillis(100));

  @Test
  void afterQuery_fasterThanThreshold_logsNothing(CapturedOutput output) {
    listener.afterQuery(execution(99, true, 0), List.of(query("select 1")));

    assertThat(output).doesNotContain("Slow query");
  }

  @Test
  void afterQuery_atThreshold_logsDurationOutcomeAndSql(CapturedOutput output) {
    listener.afterQuery(execution(100, true, 0), List.of(query("select 2")));

    assertThat(output).contains("Slow query: 100 ms, succeeded, batch size 0: select 2");
  }

  @Test
  void afterQuery_failedBatch_logsFailureBatchSizeAndEveryStatement(CapturedOutput output) {
    listener.afterQuery(
        execution(250, false, 3),
        List.of(query("insert into a values (?)"), query("insert into b values (?)")));

    assertThat(output)
        .contains(
            "Slow query: 250 ms, failed, batch size 3: "
                + "insert into a values (?); insert into b values (?)");
  }

  @Test
  void afterQuery_warningsSwitchedOff_logsNothing(CapturedOutput output) {
    Logger logger = (Logger) LoggerFactory.getLogger(SlowQueryListener.class);
    Level level = logger.getLevel();
    logger.setLevel(Level.ERROR);
    try {
      listener.afterQuery(execution(500, true, 0), List.of(query("select 3")));
    } finally {
      logger.setLevel(level);
    }

    assertThat(output).doesNotContain("Slow query");
  }

  private static ExecutionInfo execution(long elapsedMillis, boolean success, int batchSize) {
    ExecutionInfo execution = new ExecutionInfo();
    execution.setElapsedTime(elapsedMillis);
    execution.setSuccess(success);
    execution.setBatch(batchSize > 0);
    execution.setBatchSize(batchSize);
    return execution;
  }

  private static QueryInfo query(String sql) {
    QueryInfo query = new QueryInfo();
    query.setQuery(sql);
    return query;
  }
}
