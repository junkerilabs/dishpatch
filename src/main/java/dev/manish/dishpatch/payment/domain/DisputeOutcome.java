package dev.manish.dishpatch.payment.domain;

/** How a dispute ended (KAN-223). */
public enum DisputeOutcome {
  /** The restaurant won and keeps the money; Dishpatch keeps its fee. */
  WON,
  /** The restaurant lost; Dishpatch returns what is left of its fee. */
  LOST,
  /** An inquiry closed, or the dispute was prevented; nothing changes hands. */
  CLOSED
}
