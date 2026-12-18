/**
 * Paging and sorting shared by every list endpoint (ADR 0012).
 *
 * <p>Controllers take an {@link dev.manish.dishpatch.shared.paging.OffsetPageRequest} or a {@link
 * dev.manish.dishpatch.shared.paging.CursorPageRequest}, and optionally a {@link
 * dev.manish.dishpatch.shared.paging.SortOrder}, as handler parameters. The argument resolvers in
 * this package read and check the query parameters, so page sizes are capped in one place and
 * sorting is limited to each endpoint's allow-list.
 */
package dev.manish.dishpatch.shared.paging;
