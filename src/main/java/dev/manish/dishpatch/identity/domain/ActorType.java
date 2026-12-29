package dev.manish.dishpatch.identity.domain;

/** Who did something written to an audit log. */
public enum ActorType {
  /** One of the tenant's own users, or nobody signed in. */
  USER,
  /** A platform operator. */
  OPERATOR,
  /** The system itself, such as a scheduled job. */
  SYSTEM,
  /** A till or a kitchen screen, acting as itself (KAN-362). */
  DEVICE
}
