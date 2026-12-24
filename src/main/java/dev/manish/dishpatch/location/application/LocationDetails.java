package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;

/**
 * The editable details of a location, replaced as a whole by an update.
 *
 * @param name the name customers read
 * @param description a short text, or null
 * @param address the street address
 * @param phone the phone number in E.164 form
 * @param email the contact email, or null
 * @param timeZone the IANA zone id its hours are in
 * @param rules the numbers checkout reads
 * @param settings the storefront options
 * @param acceptingOrders false to pause online ordering
 * @param autoAcceptOrders whether new orders are accepted without staff, or null to keep the
 *     current choice
 * @param cateringInquiries whether customers may send catering inquiries, or null to keep the
 *     current choice
 * @param termsOfService the terms in plain text, or null
 * @param privacyPolicy the privacy policy in plain text, or null
 */
public record LocationDetails(
    String name,
    String description,
    PostalAddress address,
    String phone,
    String email,
    String timeZone,
    OrderingRules rules,
    LocationSettings settings,
    boolean acceptingOrders,
    Boolean autoAcceptOrders,
    Boolean cateringInquiries,
    String termsOfService,
    String privacyPolicy) {}
