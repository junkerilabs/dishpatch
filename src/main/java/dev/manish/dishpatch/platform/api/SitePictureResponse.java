package dev.manish.dishpatch.platform.api;

/**
 * An uploaded picture that passed its checks.
 *
 * @param imageUrl the address to put in the draft
 */
public record SitePictureResponse(String imageUrl) {}
