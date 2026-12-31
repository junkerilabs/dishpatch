package dev.manish.dishpatch.printing;

import java.util.UUID;

/**
 * The broker said that a printer lost its connection. It may be back a moment later, so whoever
 * tells people about it asks {@link OfflinePrinters} first. Published in the restaurant's name, but
 * in no transaction.
 *
 * @param printerId the printer
 */
public record PrinterWentOffline(UUID printerId) {}
