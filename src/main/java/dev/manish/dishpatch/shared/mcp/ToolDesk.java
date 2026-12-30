package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.mcp.ToolCallLog.Outcome;
import dev.manish.dishpatch.shared.mcp.ToolCallLog.ToolCall;
import dev.manish.dishpatch.shared.mcp.ToolMethod.Told;
import dev.manish.dishpatch.shared.ratelimit.RateLimitBuckets;
import dev.manish.dishpatch.shared.security.ConnectedProgram;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.ConsumptionProbe;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes every call of a tool (KAN-399): holds back an assistant that asks too fast, keeps what was
 * asked for, and measures it. The limit is the connection's own, so an assistant that runs wild
 * takes nothing from the person's admin.
 */
final class ToolDesk {

  /** Counts and times the calls by tool and outcome. */
  static final String METER = "dishpatch.mcp.calls";

  static final String SLOW_DOWN =
      "This chat asks too much too quickly. Wait %d seconds, then ask again, for more at once"
          + " where a tool allows it.";

  private static final String SLOWED = "SLOWED";
  private static final String LOCATION = "location";
  private static final int LONGEST_LOCATION = 100;
  private static final Logger LOG = LoggerFactory.getLogger(ToolDesk.class);

  private final RateLimitBuckets buckets;
  private final Bandwidth limit;
  private final ToolCallLog calls;
  private final MeterRegistry meters;

  /**
   * Creates the desk.
   *
   * @param buckets counts each connection's calls
   * @param limit how many it may make
   * @param calls keeps what was asked for
   * @param meters counts and times the calls
   */
  ToolDesk(RateLimitBuckets buckets, Bandwidth limit, ToolCallLog calls, MeterRegistry meters) {
    this.buckets = buckets;
    this.limit = limit;
    this.calls = calls;
    this.meters = meters;
  }

  /**
   * Has a tool answer the signed-in assistant.
   *
   * @param tool the tool
   * @param sent what the assistant sent with it
   * @return the answer, or why there is none
   */
  CallToolResult take(ToolMethod tool, @Nullable Map<String, Object> sent) {
    ConnectedProgram by = ToolCaller.program();
    Timer.Sample time = Timer.start(meters);
    ConsumptionProbe allowance =
        buckets
            .bucket("mcp|connection:%s".formatted(by.connectionId()), limit)
            .tryConsumeAndReturnRemaining(1);
    if (!allowance.isConsumed()) {
      stop(time, tool, SLOWED);
      return ToolMethod.refusal(slowDown(allowance.getNanosToWaitForRefill()));
    }
    Map<String, Object> arguments = sent == null ? Map.of() : sent;
    Told told = keep(by, tool, arguments, tool.call(arguments));
    stop(time, tool, told.outcome().name());
    return told.result();
  }

  /** What isn't kept isn't told: the person could not see that it was asked. */
  private Told keep(
      ConnectedProgram by, ToolMethod tool, Map<String, Object> arguments, Told told) {
    LocalDate day = day(arguments, "date");
    try {
      calls.keep(
          by,
          new ToolCall(
              tool.name(),
              tool.title(),
              told.outcome() == Outcome.ANSWERED && tool.takes(LOCATION)
                  ? location(arguments)
                  : null,
              day == null ? day(arguments, "from") : day,
              day == null ? day(arguments, "to") : day,
              told.outcome()));
      return told;
    } catch (RuntimeException failed) {
      LOG.atError()
          .addKeyValue("tool", tool.name())
          .setCause(failed)
          .log("A tool's call could not be kept");
      return new Told(ToolMethod.refusal(ToolMethod.FAILED), Outcome.FAILED);
    }
  }

  private void stop(Timer.Sample time, ToolMethod tool, String outcome) {
    time.stop(
        Timer.builder(METER)
            .description("Calls of chat assistants' tools")
            .tag("tool", tool.name())
            .tag("outcome", outcome)
            .register(meters));
  }

  private static String slowDown(long nanos) {
    return SLOW_DOWN.formatted(Math.max(1, Duration.ofNanos(nanos).plusMillis(999).toSeconds()));
  }

  /** Only asked for when the tool answered, so it is a location's name and no other text. */
  private static @Nullable String location(Map<String, Object> arguments) {
    return Optional.ofNullable(arguments.get(LOCATION))
        .map(name -> PrivateDetails.without(name.toString().strip()))
        .filter(name -> !name.isEmpty())
        .map(name -> name.substring(0, Math.min(name.length(), LONGEST_LOCATION)))
        .orElse(null);
  }

  private static @Nullable LocalDate day(Map<String, Object> arguments, String name) {
    try {
      return arguments.get(name) instanceof String day ? LocalDate.parse(day) : null;
    } catch (DateTimeParseException unreadable) {
      return null;
    }
  }
}
