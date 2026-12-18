package dev.manish.dishpatch.shared.paging;

import java.util.Objects;
import java.util.Optional;

/**
 * A page of a keyset-paged list, read from {@code ?limit=50&cursor=...}.
 *
 * <p>The first page has no cursor. Each later page starts after the position in the cursor, so the
 * query reads only the rows it returns, however far into the list the client is.
 */
public final class CursorPageRequest {

  private final Cursor after;
  private final int limit;

  /**
   * Creates a request; use {@link #first(int)} or {@link #after(Cursor, int)}.
   *
   * @param after the cursor of the last item already seen, or null for the first page
   * @param limit the number of items on the page, at least one
   */
  private CursorPageRequest(Cursor after, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be positive");
    }
    this.after = after;
    this.limit = limit;
  }

  /**
   * Requests the first page.
   *
   * @param limit the number of items on the page, already capped to the endpoint's maximum
   * @return the request
   */
  public static CursorPageRequest first(int limit) {
    return new CursorPageRequest(null, limit);
  }

  /**
   * Requests the page that follows a position.
   *
   * @param after the position after the last item of the previous page
   * @param limit the number of items on the page, already capped to the endpoint's maximum
   * @return the request
   */
  public static CursorPageRequest after(Cursor after, int limit) {
    return new CursorPageRequest(Objects.requireNonNull(after, "after"), limit);
  }

  /**
   * The position to start after, or empty for the first page.
   *
   * @return the cursor from the request, if any
   */
  public Optional<Cursor> cursor() {
    return Optional.ofNullable(after);
  }

  /**
   * The number of items on the page.
   *
   * @return the page size
   */
  public int limit() {
    return limit;
  }

  /**
   * The number of rows to fetch: one more than the page, so the page knows whether another follows
   * without a count query.
   *
   * @return the limit plus one
   */
  public int fetchSize() {
    return limit + 1;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof CursorPageRequest that
        && limit == that.limit
        && Objects.equals(after, that.after);
  }

  @Override
  public int hashCode() {
    return Objects.hash(after, limit);
  }

  @Override
  public String toString() {
    return "CursorPageRequest[limit=" + limit + ", first=" + (after == null) + "]";
  }
}
