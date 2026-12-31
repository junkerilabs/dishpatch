package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.domain.TlsMode;

/**
 * A restaurant's SMTP account as shown back to its staff: never the password, only whether one is
 * stored.
 *
 * @param host the SMTP server's host name
 * @param port the SMTP server's port
 * @param tlsMode how the connection is protected
 * @param username the account signed in with, empty when the server needs no sign-in
 * @param passwordSet whether a password is stored
 * @param fromAddress the sender address
 * @param fromName the sender name shown to recipients
 * @param version the version a change must name, 1 or more
 */
public record MailSettingsView(
    String host,
    int port,
    TlsMode tlsMode,
    String username,
    boolean passwordSet,
    String fromAddress,
    String fromName,
    long version) {}
