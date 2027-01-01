package dev.manish.dishpatch.order;

import java.util.UUID;

/**
 * Published inside the transaction in which staff gave a held course to the kitchen (KAN-486).
 *
 * @param orderId the order
 * @param locationId the location that makes it
 * @param staffId who sent it
 * @param courseId the course
 */
public record CourseSent(UUID orderId, UUID locationId, UUID staffId, UUID courseId) {}
