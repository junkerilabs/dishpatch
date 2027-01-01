package dev.manish.dishpatch.printing.application;

/**
 * A printer did not answer a ticket, while an earlier one waits for its answer too. Nothing is
 * wrong with the ticket: it is sent again later under the same id, which the printer prints only
 * once, and the thread is free for other work meanwhile (KAN-507).
 */
final class PrinterUnansweredException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  PrinterUnansweredException(String commandTopic) {
    super("%s does not answer, and an earlier ticket waits for it".formatted(commandTopic));
  }
}
