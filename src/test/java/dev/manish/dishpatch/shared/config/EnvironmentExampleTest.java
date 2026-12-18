package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Keeps .env.example the complete list of variables the application reads. */
class EnvironmentExampleTest {

  private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*)[:}]");
  private static final Pattern ASSIGNMENT = Pattern.compile("(?m)^([A-Z][A-Z0-9_]*)=");

  @Test
  void envExample_listsEveryVariableTheApplicationReads() throws IOException {
    Set<String> read = new TreeSet<>();
    try (Stream<Path> files = Files.list(Path.of("src/main/resources"))) {
      for (Path file : files.filter(EnvironmentExampleTest::isApplicationConfig).toList()) {
        collect(PLACEHOLDER, Files.readString(file), read);
      }
    }
    Set<String> documented = new TreeSet<>();
    collect(ASSIGNMENT, Files.readString(Path.of(".env.example")), documented);

    assertThat(read).isNotEmpty();
    assertThat(documented).containsAll(read);
  }

  private static boolean isApplicationConfig(Path file) {
    String name = file.getFileName().toString();
    return name.startsWith("application") && (name.endsWith(".yml") || name.endsWith(".yaml"));
  }

  private static void collect(Pattern pattern, String text, Set<String> into) {
    Matcher matcher = pattern.matcher(text);
    while (matcher.find()) {
      into.add(matcher.group(1));
    }
  }
}
