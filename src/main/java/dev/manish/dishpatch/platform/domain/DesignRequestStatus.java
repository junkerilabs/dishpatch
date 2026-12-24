package dev.manish.dishpatch.platform.domain;

/** Whether a design request still waits on Dishpatch (KAN-312). */
public enum DesignRequestStatus {
  /** Sent and not done yet. */
  OPEN,
  /** An operator marked it done. */
  DONE
}
