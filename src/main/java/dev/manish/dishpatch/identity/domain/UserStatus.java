package dev.manish.dishpatch.identity.domain;

/** Whether a user may sign in. Stored by name in {@code users.status}. */
public enum UserStatus {

  /** The user may sign in. */
  ACTIVE,

  /** Sign-in is refused; the account and its history are kept. */
  DISABLED
}
