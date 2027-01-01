package dev.manish.dishpatch.printing;

import java.util.UUID;

/**
 * An order's ticket or receipt did not come out: a printer did not take or print it, no printer
 * prints it, or it waited too long. Published once for each time the order is printed, however many
 * copies failed. Staff find them in the order's print history.
 *
 * @param orderId the order
 * @param locationId the location whose printers print
 */
public record OrderPrintFailed(UUID orderId, UUID locationId) {}
