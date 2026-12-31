package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.security.ConnectedProgram;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * Keeps what an assistant asked for, so the person it asked for can look it up (KAN-399). An
 * interface here, since who may connect a program is another module's matter.
 */
public interface ToolCallLog {

  /**
   * Keeps one call. Without it the assistant gets no answer.
   *
   * @param by the assistant, and for whom it asked
   * @param call what it asked for
   */
  void keep(ConnectedProgram by, ToolCall call);

  /**
   * What was asked for: never the answer, and nothing that an assistant typed freely.
   *
   * @param tool the tool's name
   * @param title the tool's name for people
   * @param location the location it was asked about; null for every one of the person's, or when
   *     the call was not answered
   * @param from the first day asked for, null when none was named
   * @param to the last day asked for, null when none was named
   * @param outcome how it ended
   */
  record ToolCall(
      String tool,
      String title,
      @Nullable String location,
      @Nullable LocalDate from,
      @Nullable LocalDate to,
      Outcome outcome) {}

  /** How a call ended. */
  enum Outcome {
    /** The assistant got its answer. */
    ANSWERED,
    /** The person may not see it, or it isn't there, or it was asked for in the wrong way. */
    REFUSED,
    /** Something went wrong here. */
    FAILED
  }
}
