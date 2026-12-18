package dev.manish.dishpatch.shared.paging;

import java.util.List;

/**
 * One page of an offset-paged list, in the response shape from ADR 0012.
 *
 * @param items the items on this page
 * @param page the zero-based page number
 * @param size the page size that was used
 * @param totalItems the number of items across all pages
 * @param <T> the item type
 */
public record OffsetPage<T>(List<T> items, int page, int size, long totalItems) {

  /**
   * Copies the items so the page cannot change after it is built.
   *
   * @throws IllegalArgumentException if the total is negative
   */
  public OffsetPage {
    items = List.copyOf(items);
    if (totalItems < 0) {
      throw new IllegalArgumentException("totalItems must not be negative");
    }
  }

  /**
   * Builds the page for a request.
   *
   * @param items the items on the page
   * @param request the request the page answers
   * @param totalItems the number of items across all pages
   * @param <T> the item type
   * @return the page
   */
  public static <T> OffsetPage<T> of(List<T> items, OffsetPageRequest request, long totalItems) {
    return new OffsetPage<>(items, request.page(), request.size(), totalItems);
  }
}
