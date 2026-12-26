/**
 * Deliveries by a provider's drivers, through each location's own DoorDash Drive account (ADR 0002,
 * KAN-149). Other modules use only this package; the layers below it are the module's own. A
 * location that has not connected DoorDash delivers with its own drivers, and nothing here runs for
 * it.
 */
package dev.manish.dishpatch.delivery;
