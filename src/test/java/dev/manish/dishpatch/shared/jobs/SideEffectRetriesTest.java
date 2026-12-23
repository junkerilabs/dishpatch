package dev.manish.dishpatch.shared.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.github.kagkarlsson.scheduler.task.Execution;
import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.ExecutionOperations;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The give-up callback runs once, when a task runs out of retries, and never before. */
class SideEffectRetriesTest {

  private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");

  @SuppressWarnings("unchecked")
  private final ExecutionOperations<String> operations = mock(ExecutionOperations.class);

  private final List<ExecutionComplete> gaveUp = new ArrayList<>();

  @Test
  void aFailureWithRetriesLeft_isRetried_andDoesNotGiveUp() {
    ExecutionComplete complete = failedAfter(0);

    SideEffectRetries.<String>retryThenKeep(gaveUp::add).onFailure(complete, operations);

    assertThat(gaveUp).isEmpty();
    verify(operations, never()).reschedule(complete, SideEffectRetries.KEPT_UNTIL);
    verify(operations).reschedule(any(ExecutionComplete.class), any(Instant.class));
  }

  @Test
  void theLastFailure_keepsTheTask_andTellsTheCallerOnce() {
    ExecutionComplete complete = failedAfter(SideEffectRetries.MAX_RETRIES);

    SideEffectRetries.<String>retryThenKeep(gaveUp::add).onFailure(complete, operations);

    assertThat(gaveUp).containsExactly(complete);
    verify(operations).reschedule(complete, SideEffectRetries.KEPT_UNTIL);
  }

  private static ExecutionComplete failedAfter(int earlierFailures) {
    TaskInstance<String> instance = new TaskInstance<>("test-task", "1", "data");
    Execution execution =
        new Execution(NOW, instance, true, "test", null, NOW, earlierFailures, NOW, 1);
    return ExecutionComplete.failure(execution, NOW, NOW, new IllegalStateException("down"));
  }
}
