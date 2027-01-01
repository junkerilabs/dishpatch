package dev.manish.dishpatch.shared.jobs;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class StartAfterCommitTest {

  private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
  private static final TaskInstanceId TASK = TaskInstanceId.of("print", "order-1");

  private final Scheduler scheduler = mock(Scheduler.class);

  @SuppressWarnings("unchecked")
  private final ObjectProvider<Scheduler> provider = mock(ObjectProvider.class);

  private final StartAfterCommit listener =
      new StartAfterCommit(provider, Clock.fixed(NOW, ZoneOffset.UTC));
  private final TransactionTemplate transaction = new TransactionTemplate(new NoDatabase());

  @BeforeEach
  void schedulerIsThere() {
    willAnswer(
            call -> {
              call.<Consumer<Scheduler>>getArgument(0).accept(scheduler);
              return null;
            })
        .given(provider)
        .ifAvailable(any());
  }

  @Test
  void taskDueNow_wakesTheScheduler_onlyOnceItsTransactionCommitted() {
    transaction.executeWithoutResult(status -> {
      listener.onExecutionScheduled(TASK, NOW);
      verify(scheduler, never()).triggerCheckForDueExecutions();
    });

    verify(scheduler).triggerCheckForDueExecutions();
  }

  @Test
  void taskOfRolledBackTransaction_wakesNothing() {
    transaction.executeWithoutResult(status -> {
      listener.onExecutionScheduled(TASK, NOW);
      status.setRollbackOnly();
    });

    verify(scheduler, never()).triggerCheckForDueExecutions();
  }

  @Test
  void taskForLater_waitsForItsTime() {
    transaction.executeWithoutResult(
        status -> listener.onExecutionScheduled(TASK, NOW.plusSeconds(1)));

    verify(scheduler, never()).triggerCheckForDueExecutions();
  }

  @Test
  void taskOutsideTransaction_isLeftToTheSchedulersOwnCheck() {
    listener.onExecutionScheduled(TASK, NOW);

    verify(scheduler, never()).triggerCheckForDueExecutions();
  }

  /** Commits and rolls back without a database. */
  private static final class NoDatabase extends AbstractPlatformTransactionManager {

    private static final long serialVersionUID = 1L;

    @Override
    protected Object doGetTransaction() {
      return new Object();
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
      // Nothing to open.
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
      // Nothing to write.
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
      // Nothing to undo.
    }
  }
}
