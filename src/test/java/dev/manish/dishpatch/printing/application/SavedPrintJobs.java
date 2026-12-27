package dev.manish.dishpatch.printing.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.printing.domain.PrintJob;
import dev.manish.dishpatch.printing.infrastructure.PrintJobRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * A mocked job repository that gives saved jobs an id, as the database does, so their ids can be
 * ticket ids (KAN-271). Each copy is saved twice, before and after sending.
 */
final class SavedPrintJobs {

  /** Static access only. */
  private SavedPrintJobs() {}

  /**
   * Makes {@code save} return the job with an id, as Hibernate does on first save, and keeps the
   * saved jobs, so a task run again finds the copies it recorded before.
   */
  static void giveIds(PrintJobRepository jobs) {
    Map<List<Object>, PrintJob> stored = new ConcurrentHashMap<>();
    given(jobs.save(any()))
        .willAnswer(call -> {
          PrintJob job = call.getArgument(0);
          if (job.getId() == null) {
            ReflectionTestUtils.setField(job, "id", UUID.randomUUID());
          }
          stored.put(
              List.of(
                  ReflectionTestUtils.getField(job, "taskId"),
                  job.getPrinterId().<Object>map(id -> id).orElse(""),
                  job.getDocument(),
                  ReflectionTestUtils.getField(job, "copyNumber")),
              job);
          return job;
        });
    given(jobs.findByTaskIdAndPrinterIdAndDocumentAndCopyNumber(any(), any(), any(), anyInt()))
        .willAnswer(call -> {
          Object taskId = call.getArgument(0);
          Object printerId = call.getArgument(1);
          Object document = call.getArgument(2);
          Object copy = call.getArgument(3);
          return Optional.ofNullable(
              stored.get(List.of(taskId, printerId == null ? "" : printerId, document, copy)));
        });
    given(jobs.existsByTaskIdAndDocumentAndPrinterIdIsNull(any(), any()))
        .willAnswer(
            call -> stored.containsKey(List.of(call.getArgument(0), "", call.getArgument(1), 1)));
  }

  /** The distinct jobs saved, in the order each was first saved. */
  static List<PrintJob> saved(PrintJobRepository jobs) {
    ArgumentCaptor<PrintJob> saved = ArgumentCaptor.forClass(PrintJob.class);
    verify(jobs, atLeastOnce()).save(saved.capture());
    return saved.getAllValues().stream().distinct().toList();
  }
}
