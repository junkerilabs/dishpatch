package dev.manish.dishpatch.shared.web;

import java.util.Arrays;
import java.util.Collections;
import java.util.SortedSet;
import java.util.TreeSet;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Limits a list endpoint's {@code sort} parameter to the properties it has an index for, and ends
 * every sort with the id so that rows with equal values keep a stable order across pages.
 *
 * <p>Spring Data binds any property name the client sends into the {@link Pageable}. It has no
 * allow-list, so an unknown property would fail deep inside the query and an unindexed one would
 * scan the table. This check is the only paging code we write ourselves; page and size handling,
 * limits and the response shape all come from Spring Data's web support.
 *
 * <pre>{@code
 * private static final SortAllowlist SORTABLE = SortAllowlist.of("name", "createdAt");
 *
 * @GetMapping
 * PagedModel<MenuItemResponse> list(@ParameterObject Pageable pageable) {
 *   return new PagedModel<>(service.list(SORTABLE.apply(pageable)));
 * }
 * }</pre>
 */
public final class SortAllowlist {

  private static final String ID = "id";

  private final SortedSet<String> allowed;

  /**
   * Creates the allow-list from an already sorted, unmodifiable set; use {@link #of(String...)}.
   *
   * @param allowed the properties that may be sorted by, id included
   */
  private SortAllowlist(SortedSet<String> allowed) {
    this.allowed = allowed;
  }

  /**
   * Creates the allow-list for one endpoint. The id is always allowed.
   *
   * @param properties entity properties that have an index to sort by
   * @return the allow-list
   */
  public static SortAllowlist of(String... properties) {
    SortedSet<String> allowed = new TreeSet<>(Arrays.asList(properties));
    allowed.add(ID);
    return new SortAllowlist(Collections.unmodifiableSortedSet(allowed));
  }

  /**
   * Checks the requested sort and adds the id as the last sort key.
   *
   * @param pageable the page request bound from the query string
   * @return the same page with the checked sort, ending with the id
   * @throws ResponseStatusException with 400 when a sort property is not on the list
   */
  public Pageable apply(Pageable pageable) {
    Sort sort = pageable.getSort();
    for (Sort.Order order : sort) {
      if (!allowed.contains(order.getProperty())) {
        // The rejected value is not echoed back; the allowed names are enough to fix the request.
        throw new ResponseStatusException(
            HttpStatus.BAD_REQUEST, "Sorting is supported only by: " + String.join(", ", allowed));
      }
    }
    Sort stable = sort.getOrderFor(ID) == null ? sort.and(Sort.by(ID)) : sort;
    return pageable.isPaged()
        ? PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), stable)
        : Pageable.unpaged(stable);
  }
}
