package dev.manish.dishpatch.shared.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

/** What a chat assistant gets when a tool answers, refuses or fails. */
class ToolMethodTest {

  record Answer(String day) {}

  /** Tools that behave in each way a real one can. */
  static class Tools {

    public Answer answers(LocalDate day) {
      return new Answer(day.getDayOfWeek().name());
    }

    public Answer refuses() {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "There is no location called Mars");
    }

    public Answer refusesManagers() {
      throw new AccessDeniedException("Access Denied");
    }

    public Answer fails() {
      throw new IllegalStateException(
          "ERROR: column secret_column", new RuntimeException("select * from users"));
    }
  }

  @Test
  void answer_isStructured() {
    CallToolResult result = call("answers", Map.of("day", "2026-12-30"));

    assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
    assertThat(result.structuredContent()).isEqualTo(Map.of("day", "WEDNESDAY"));
  }

  @Test
  void refusalWrittenForPeople_isPassedOn() {
    assertThat(refusal("refuses", Map.of())).isEqualTo("There is no location called Mars");
    assertThat(refusal("refusesManagers", Map.of())).isEqualTo(ToolMethod.OWNERS_ONLY);
  }

  @Test
  void failure_tellsNothingOfItsCause() {
    assertThat(refusal("fails", Map.of())).isEqualTo(ToolMethod.FAILED);
  }

  @Test
  void argumentThatIsNoDate_isRefusedWithoutCallingTheTool() {
    assertThat(refusal("answers", Map.of("day", "yesterday"))).isEqualTo(ToolMethod.BAD_ARGUMENT);
  }

  private static String refusal(String tool, Map<String, Object> arguments) {
    CallToolResult result = call(tool, arguments);
    assertThat(result.isError()).isTrue();
    assertThat(result.structuredContent()).isNull();
    return ((TextContent) result.content().getFirst()).text();
  }

  private static CallToolResult call(String tool, Map<String, Object> arguments) {
    Method method =
        Stream.of(Tools.class.getDeclaredMethods())
            .filter(candidate -> candidate.getName().equals(tool))
            .findFirst()
            .orElseThrow();
    return new ToolMethod(tool, tool, method, new Tools()).call(arguments).result();
  }
}
