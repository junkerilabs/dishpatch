package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Removes outside programs' expired sessions, connections left without one, programs nobody has
 * been connected to for a month (KAN-372) and old records of what they asked for (KAN-399). Anyone
 * can register a program, so the last keeps that table small.
 */
public class ProgramAccessCleanup {

  private static final Logger LOG = LoggerFactory.getLogger(ProgramAccessCleanup.class);

  private final ProgramSessionRows rows;
  private final TransactionTemplate transactions;

  /**
   * Creates the cleanup.
   *
   * @param rows deletes the rows in every tenant
   * @param transactions runs each delete
   */
  public ProgramAccessCleanup(ProgramSessionRows rows, TransactionTemplate transactions) {
    this.rows = rows;
    this.transactions = transactions;
  }

  /**
   * Removes what is no longer of use.
   *
   * @param now the time to compare with
   */
  public void run(Instant now) {
    // One transaction each: a program's request locks a connection and then its session, so a
    // cleanup that held sessions while it waited for a connection could wait for it forever.
    Integer sessions = transactions.execute(status -> rows.deleteExpiredBefore(now));
    transactions.executeWithoutResult(
        status -> rows.deleteUnusedConnectionsBefore(now.minus(Duration.ofHours(1))));
    Integer programs =
        transactions.execute(status ->
            rows.deleteUnusedProgramsBefore(
                now.minus(ProgramAccessProperties.UNUSED_PROGRAM_TIME_TO_LIVE)));
    Integer calls =
        transactions.execute(
            status -> rows.deleteCallsBefore(now.minus(ProgramAccessProperties.CALLS_KEPT)));
    LOG.info(
        "Removed {} expired sessions of outside programs, {} unused programs and {} old calls",
        sessions,
        programs,
        calls);
  }
}
