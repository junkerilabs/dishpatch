-- Side effects and scheduled jobs run as db-scheduler tasks (ADR 0013), so the hand-written
-- outbox from V2 is dropped before anything writes to it.
DROP TABLE outbox_events;

-- db-scheduler's own table, in the layout its JDBC code expects for PostgreSQL (17.x). The
-- library owns the columns and the composite key, so SchemaConventionsIT leaves it out of the
-- naming and audit-column rules. Our constraint and index names still follow ADR 0011.
CREATE TABLE scheduled_tasks (
    task_name            text        NOT NULL,
    task_instance        text        NOT NULL,
    task_data            bytea,
    execution_time       timestamptz NOT NULL,
    picked               boolean     NOT NULL,
    picked_by            text,
    last_success         timestamptz,
    last_failure         timestamptz,
    consecutive_failures integer,
    last_heartbeat       timestamptz,
    version              bigint      NOT NULL,
    priority             smallint,
    CONSTRAINT pk_scheduled_tasks PRIMARY KEY (task_name, task_instance)
);

-- Polling for due executions, and for executions whose scheduler stopped sending heartbeats.
CREATE INDEX ix_scheduled_tasks_execution_time ON scheduled_tasks (execution_time);
CREATE INDEX ix_scheduled_tasks_last_heartbeat ON scheduled_tasks (last_heartbeat);
-- Only read when task priority is switched on; kept so switching it on needs no migration.
CREATE INDEX ix_scheduled_tasks_priority_execution_time
    ON scheduled_tasks (priority DESC, execution_time ASC);
