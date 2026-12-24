package dev.manish.dishpatch.inquiry;

/** How far staff got with an inquiry. The names are stored, so renaming one needs a migration. */
public enum InquiryStatus {
  /** Nobody has answered it yet. */
  NEW,
  /** Staff have been in touch. */
  CONTACTED,
  /** The event is booked. */
  WON,
  /** The event went elsewhere or will not happen. */
  LOST
}
