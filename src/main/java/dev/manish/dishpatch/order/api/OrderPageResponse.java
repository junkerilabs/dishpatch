package dev.manish.dishpatch.order.api;

import java.util.List;

/**
 * One page of orders (KAN-97).
 *
 * @param orders the orders: newest first, or for upcoming orders the one wanted soonest first
 * @param nextCursor pass as {@code cursor} for the next page; absent on the last page
 */
public record OrderPageResponse(List<OrderSummaryResponse> orders, String nextCursor) {}
