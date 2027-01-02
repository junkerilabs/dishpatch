package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import java.time.Duration;

/**
 * One shift with what it adds to the hours. One without a beginning or an end adds nothing until a
 * manager fills it in.
 *
 * @param entry the shift
 * @param counted whether it adds to the hours
 * @param worked what counts as work, paid breaks included
 * @param overtime the part of it with which the week goes over the location's limit
 */
public record WorkedShift(TimeEntry entry, boolean counted, Duration worked, Duration overtime) {}
