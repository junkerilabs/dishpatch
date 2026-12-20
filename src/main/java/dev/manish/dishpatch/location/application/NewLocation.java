package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.PostalAddress;

/**
 * What is needed to open a location.
 *
 * @param slug the URL name, unique in the restaurant
 * @param name the name customers read
 * @param address the street address
 * @param phone the phone number in E.164 form
 * @param timeZone the IANA zone id its hours are in
 * @param currency the ISO 4217 currency code of its prices
 * @param orderPrefix the text order numbers start with
 */
public record NewLocation(
    String slug,
    String name,
    PostalAddress address,
    String phone,
    String timeZone,
    String currency,
    String orderPrefix) {}
