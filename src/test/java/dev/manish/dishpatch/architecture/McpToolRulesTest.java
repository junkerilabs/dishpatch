package dev.manish.dishpatch.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.lang.reflect.Method;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;

/** What every tool for chat assistants must say about itself (KAN-396, ADR 0020). */
class McpToolRulesTest {

  /** Anthropic's directory takes names up to this long. */
  private static final int LONGEST_NAME = 64;

  static List<Method> tools() {
    return new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
            .importPackages("dev.manish.dishpatch")
            .stream()
            .flatMap(type -> type.getMethods().stream())
            .filter(method -> method.isAnnotatedWith(McpTool.class))
            .map(JavaMethod::reflect)
            .toList();
  }

  @Test
  void toolsAreFound() {
    assertThat(tools()).isNotEmpty();
  }

  /** The first version reads and nothing else: a tool that doesn't say so fails the build. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("tools")
  void everyTool_saysItOnlyReads(Method method) {
    McpTool.McpAnnotations hints = method.getAnnotation(McpTool.class).annotations();

    assertThat(hints.readOnlyHint()).as("readOnlyHint").isTrue();
    assertThat(hints.destructiveHint()).as("destructiveHint").isFalse();
    assertThat(hints.openWorldHint()).as("openWorldHint").isFalse();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tools")
  void everyTool_hasNameTitleDescriptionAndSchemas(Method method) {
    McpTool tool = method.getAnnotation(McpTool.class);

    assertThat(tool.name()).matches("dishpatch_[a-z_]+").hasSizeLessThanOrEqualTo(LONGEST_NAME);
    assertThat(tool.title()).isNotBlank().isEqualTo(tool.annotations().title());
    assertThat(tool.description()).hasSizeGreaterThan(40);
    assertThat(tool.generateOutputSchema()).as("generateOutputSchema").isTrue();
    assertThat(method.getReturnType().isRecord()).as("answers with a record").isTrue();
    assertThat(Stream.of(method.getParameters()))
        .allSatisfy(parameter ->
            assertThat(parameter.getAnnotation(McpToolParam.class))
                .as("%s has a description", parameter.getName())
                .isNotNull()
                .extracting(McpToolParam::description)
                .asString()
                .isNotBlank());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("tools")
  void everyTool_livesInAnApiPackage_inOneOfItsToolsClasses(Method method) {
    Class<?> type = method.getDeclaringClass();

    assertThat(type.getPackageName()).endsWith(".api");
    assertThat(type.getSimpleName()).endsWith("Tools");
  }

  /** The restaurant comes from the token. A tool that took one could be asked about another. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("tools")
  void noTool_takesRestaurantOrId(Method method) {
    assertThat(
            Stream.of(method.getParameters()).map(parameter -> parameter.getName().toLowerCase()))
        .noneMatch(name -> name.contains("tenant") || name.contains("restaurant"))
        .noneMatch(name -> name.endsWith("id"));
  }
}
