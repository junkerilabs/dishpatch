package dev.manish.dishpatch.shared.paging;

/**
 * A page of an offset-paged list, read from {@code ?page=0&size=50}.
 *
 * <p>Offset paging is for small admin lists only. Lists that grow use {@link CursorPageRequest},
 * because a deep offset makes the database read and discard every row before the page.
 *
 * @param page the zero-based page number
 * @param size the number of items on the page, already capped to the endpoint's maximum
 */
public record OffsetPageRequest(int page, int size) {

  /**
   * Checks the page number and size.
   *
   * @throws IllegalArgumentException if the page is negative or the size is not positive
   */
  public OffsetPageRequest {
    if (page < 0) {
      throw new IllegalArgumentException("page must not be negative");
    }
    if (size < 1) {
      throw new IllegalArgumentException("size must be positive");
    }
  }

  /**
   * The number of rows to skip before this page.
   *
   * @return the row offset, computed without overflow
   */
  public long offset() {
    return (long) page * size;
  }
}
