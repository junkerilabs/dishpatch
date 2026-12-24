package dev.manish.dishpatch.location.domain;

/** Which of the storefront's pages show an announcement. None shows over checkout or payment. */
public enum AnnouncementPlacement {

  /** Every page. */
  EVERY_PAGE,

  /** The home page only. */
  HOME_PAGE,

  /** The menu only. */
  MENU_PAGE
}
