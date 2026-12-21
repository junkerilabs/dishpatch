package dev.manish.dishpatch.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Only the identity module touches the {@code users} table; other modules read the identity
 * module's published view, {@code identity_user_directory} (ADR 0002).
 *
 * <p>ArchUnit sees classes and calls, not the text of SQL, so this reads the source like {@link
 * ApiOperationIdsTest} reads the API contract: any SQL outside the identity module that names
 * {@code users} after {@code FROM}, {@code JOIN}, {@code INTO} or {@code UPDATE} fails the build.
 */
class TableOwnershipTest {

  private static final Path SOURCES = Path.of("src", "main", "java", "dev", "manish", "dishpatch");

  private static final Path IDENTITY = SOURCES.resolve("identity");

  static final Pattern USERS_TABLE =
      Pattern.compile("\\b(?i:from|join|into|update)\\s+users\\b", Pattern.MULTILINE);

  @Test
  void onlyTheIdentityModule_namesTheUsersTable() throws IOException {
    List<String> offenders;
    try (Stream<Path> files = Files.walk(SOURCES)) {
      offenders =
          files
              .filter(file -> file.toString().endsWith(".java"))
              .filter(file -> !file.startsWith(IDENTITY))
              .filter(TableOwnershipTest::namesUsersTable)
              .map(Path::toString)
              .toList();
    }

    assertThat(offenders)
        .as("read identity_user_directory instead of the users table outside the identity module")
        .isEmpty();
  }

  @Test
  void pattern_findsTheTableInSql_andNotTheView() {
    assertThat(USERS_TABLE.matcher("SELECT u.name FROM users u").find()).isTrue();
    assertThat(USERS_TABLE.matcher("left join users cu on cu.id = e.created_by").find()).isTrue();
    assertThat(
            USERS_TABLE.matcher("JOIN identity_user_directory u ON u.user_id = m.user_id").find())
        .isFalse();
    assertThat(USERS_TABLE.matcher("Reads the users who joined").find()).isFalse();
  }

  private static boolean namesUsersTable(Path file) {
    try {
      return USERS_TABLE.matcher(Files.readString(file)).find();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
