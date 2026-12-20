package dev.manish.dishpatch.support;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;

/**
 * Reads a golden scenario row by column name, so a test keeps working when a file gains columns,
 * such as the {@code legacy_value}, {@code reason} and {@code decision} columns a corrected row
 * brings (golden-scenarios.md).
 *
 * <p>Use it with {@code @CsvFileSource(resources = ..., numLinesToSkip = 1)} and an {@link
 * ArgumentsAccessor} parameter.
 */
public final class ScenarioColumns {

  private final Map<String, Integer> indexes;

  private ScenarioColumns(Map<String, Integer> indexes) {
    this.indexes = Map.copyOf(indexes);
  }

  /**
   * Reads the header row of a scenario file on the test class path.
   *
   * @param resource the file, such as {@code /scenarios/tax/tax.csv}
   * @return the columns
   */
  public static ScenarioColumns of(String resource) {
    try (InputStream in = ScenarioColumns.class.getResourceAsStream(resource)) {
      Objects.requireNonNull(in, () -> "No scenario file %s".formatted(resource));
      String header =
          Objects.requireNonNull(
              new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)).readLine(),
              () -> "Scenario file %s is empty".formatted(resource));
      List<String> names = List.of(header.split(","));
      Map<String, Integer> indexes = new HashMap<>();
      for (int i = 0; i < names.size(); i++) {
        indexes.put(names.get(i).trim(), i);
      }
      return new ScenarioColumns(indexes);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * A cell, or empty when the cell is blank or the file has no such column.
   *
   * @param row the row
   * @param column the column name
   * @return the cell's text
   */
  public Optional<String> find(ArgumentsAccessor row, String column) {
    Integer index = indexes.get(column);
    if (index == null || index >= row.size()) {
      return Optional.empty();
    }
    return Optional.ofNullable(row.getString(index)).filter(value -> !value.isBlank());
  }

  /**
   * A cell that every row fills.
   *
   * @param row the row
   * @param column the column name
   * @return the cell's text
   */
  public String get(ArgumentsAccessor row, String column) {
    return find(row, column)
        .orElseThrow(() -> new IllegalStateException("Row has no value for %s".formatted(column)));
  }
}
