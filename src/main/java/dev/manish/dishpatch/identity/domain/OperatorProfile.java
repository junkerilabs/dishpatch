package dev.manish.dishpatch.identity.domain;

import java.time.Instant;

/**
 * An operator as the console shows them (KAN-321): the account, and what their lock, authenticator
 * and session say at one moment.
 *
 * @param operator the account
 * @param lockedUntil until when sign-in is refused, or {@code null} while they are not locked
 * @param authenticatorSetUp whether they confirmed an authenticator app
 * @param signedIn whether they have a session that can still be refreshed
 */
public record OperatorProfile(
    Operator operator, Instant lockedUntil, boolean authenticatorSetUp, boolean signedIn) {}
