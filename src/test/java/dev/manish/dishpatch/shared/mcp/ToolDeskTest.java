package dev.manish.dishpatch.shared.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.mcp.ToolCallLog.Outcome;
import dev.manish.dishpatch.shared.mcp.ToolCallLog.ToolCall;
import dev.manish.dishpatch.shared.ratelimit.InMemoryBuckets;
import dev.manish.dishpatch.shared.ratelimit.RateLimitBuckets;
import dev.manish.dishpatch.shared.security.ConnectedProgram;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** The limit, the record and the measure of every call (KAN-399). */
class ToolDeskTest {

  private static final Duration HOUR = Duration.ofHours(1);

  private final List<ToolCall> kept = new ArrayList<>();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final ToolDesk desk = desk((by, call) -> kept.add(call));

  record Answer(String day) {}

  /** Tools that behave in each way a real one can. */
  static class Tools {

    public Answer sales(@Nullable String location, @Nullable LocalDate from) {
      return new Answer("%s %s".formatted(location, from));
    }

    public Answer bookings(@Nullable LocalDate date) {
      return new Answer(String.valueOf(date));
    }

    public Answer fails(@Nullable String location) {
      throw new IllegalStateException(location);
    }
  }

  private ToolDesk desk(ToolCallLog log) {
    return new ToolDesk(new InMemoryBuckets(HOUR), RateLimitBuckets.evenly(2, HOUR), log, meters);
  }

  @BeforeEach
  void signIn() {
    callAs(UUID.randomUUID());
  }

  @AfterEach
  void signOut() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void answeredCall_isKeptWithItsLocationAndDays() {
    ask("sales", Map.of("location", " Downtown ", "from", "2026-03-01"));
    ask("bookings", Map.of("date", "2026-12-31", "location", "call Ana at 212-555-0123"));

    assertThat(kept)
        .containsExactly(
            new ToolCall(
                "sales", "Sales", "Downtown", LocalDate.of(2026, 3, 1), null, Outcome.ANSWERED),
            new ToolCall(
                "bookings",
                "Bookings",
                null,
                LocalDate.of(2026, 12, 31),
                LocalDate.of(2026, 12, 31),
                Outcome.ANSWERED));
  }

  /** What was typed for a location that isn't there could be anything, a guest's number too. */
  @Test
  void callWithoutAnswer_isKeptWithoutWhatWasTyped() {
    ask("fails", Map.of("location", "Ana, 212-555-0123"));
    ask("sales", Map.of("from", "yesterday"));

    assertThat(kept)
        .containsExactly(
            new ToolCall("fails", "Fails", null, null, null, Outcome.FAILED),
            new ToolCall("sales", "Sales", null, null, null, Outcome.REFUSED));
  }

  @Test
  void callThatCannotBeKept_isNotAnswered() {
    ToolDesk broken =
        desk((by, call) -> {
          throw new IllegalStateException("no table");
        });

    CallToolResult result = broken.take(tool("sales"), Map.of());

    assertThat(result.structuredContent()).isNull();
    assertThat(text(result)).isEqualTo(ToolMethod.FAILED);
    assertThat(calls("sales", "FAILED")).isEqualTo(1);
  }

  @Test
  void connectionAtItsLimit_isToldToWait_andAnotherIsNot() {
    ask("sales", Map.of());
    ask("sales", Map.of());

    CallToolResult third = ask("sales", Map.of());

    assertThat(third.isError()).isTrue();
    assertThat(text(third)).matches("This chat asks too much too quickly. Wait 1[78]\\d\\d sec.*");
    assertThat(kept).hasSize(2);
    assertThat(calls("sales", "ANSWERED")).isEqualTo(2);
    assertThat(calls("sales", "SLOWED")).isEqualTo(1);
    callAs(UUID.randomUUID());
    assertThat(ask("sales", Map.of()).isError()).isNotEqualTo(Boolean.TRUE);
  }

  private long calls(String tool, String outcome) {
    return meters.get(ToolDesk.METER).tag("tool", tool).tag("outcome", outcome).timer().count();
  }

  private static void callAs(UUID connection) {
    ConnectedProgram program =
        new ConnectedProgram(connection, UUID.randomUUID(), UUID.randomUUID(), true);
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken(program, null));
  }

  private CallToolResult ask(String tool, Map<String, Object> arguments) {
    return desk.take(tool(tool), arguments);
  }

  private static ToolMethod tool(String name) {
    Method method =
        Stream.of(Tools.class.getDeclaredMethods())
            .filter(candidate -> candidate.getName().equals(name))
            .findFirst()
            .orElseThrow();
    String title = Character.toUpperCase(name.charAt(0)) + name.substring(1);
    return new ToolMethod(name, title, method, new Tools());
  }

  private static String text(CallToolResult result) {
    return ((TextContent) result.content().getFirst()).text();
  }
}
