package dev.manish.dishpatch.menu.domain;

/** Whether customers can order an item. */
public enum Availability {
  /** Shown and orderable. */
  AVAILABLE,

  /** Shown but not orderable, until a time or until staff change it. */
  SOLD_OUT,

  /** Not shown to customers. */
  HIDDEN
}
