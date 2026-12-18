/**
 * Scheduled jobs and side-effect tasks, run by db-scheduler on PostgreSQL (ADR 0013).
 *
 * <p>Modules define their tasks as Spring beans with db-scheduler's {@code Tasks} builders and
 * schedule one-time tasks through its {@code SchedulerClient}. This package only configures the
 * scheduler the starter builds.
 */
package dev.manish.dishpatch.shared.jobs;
