package dev.manish.dishpatch.shared.paging;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * One page of a keyset-paged list, in the response shape from ADR 0012.
 *
 * <p>{@code nextCursor} is left out of the JSON on the last page, because null properties are not
 * written.
 *
 * @param items the items on this page
 * @param nextCursor the cursor for the next page, or null on the last page
 * @param <T> the item type
 */
public record CursorPage<T>(List<T> items, String nextCursor) {

  /** Copies the items so the page cannot change after it is built. */
  public CursorPage {
    items = List.copyOf(items);
  }

  /**
   * Builds a page from rows fetched with {@link CursorPageRequest#fetchSize()}.
   *
   * <p>The query fetches one row more than the page. If that extra row came back, another page
   * follows: the extra row is dropped and the cursor points after the last row kept.
   *
   * @param fetched the rows the query returned, at most the fetch size
   * @param request the request the page answers
   * @param positionOf gives the cursor position of an item: its sort key values in sort order
   * @param <T> the item type
   * @return the page
   * @throws IllegalArgumentException if more rows were fetched than the fetch size
   */
  public static <T> CursorPage<T> of(
      List<T> fetched, CursorPageRequest request, Function<T, Cursor> positionOf) {
    int limit = request.limit();
    if (fetched.size() > request.fetchSize()) {
      throw new IllegalArgumentException(
          "fetched " + fetched.size() + " rows, more than the fetch size " + request.fetchSize());
    }
    if (fetched.size() <= limit) {
      return new CursorPage<>(fetched, null);
    }
    List<T> items = fetched.subList(0, limit);
    return new CursorPage<>(items, positionOf.apply(items.get(limit - 1)).encode());
  }

  /**
   * The cursor for the next page.
   *
   * @return the cursor, or empty on the last page
   */
  public Optional<String> next() {
    return Optional.ofNullable(nextCursor);
  }
}
