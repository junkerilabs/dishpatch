-- Old orders, audit events and integration events can move out of the tables the application works
-- on into one archive table (KAN-188). Nothing moves until a retention period is set
-- (docs/operations/archive.md).
--
-- The application's login may not delete orders, payments or audit events (V24, V545) and still may
-- not: the functions below run with the schema owner's rights, remove a row only in the statement
-- sequence that archives it, and refuse anything younger than four years for orders, as
-- long as sales tax offices ask for them, and one year for the rest.

-- One archived record as it was, with the rows that belong to it: for an order its lines, payments,
-- refunds, delivery and history. PostgreSQL compresses the document; the low toast_tuple_target
-- makes it do so for small ones too.
CREATE TABLE archived_records (
    -- The record's own id, so nothing is archived twice.
    id             uuid        NOT NULL,
    tenant_id      uuid        NOT NULL,
    kind           text        NOT NULL,
    -- What someone asks for it by: the order number, or the event's action or type.
    reference      text        NOT NULL,
    occurred_at    timestamptz NOT NULL,
    anonymized     boolean     NOT NULL,
    document       jsonb       NOT NULL,
    -- Set while the record is back in the live tables; it is not archived again before then.
    restored_until timestamptz,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_archived_records PRIMARY KEY (id),
    CONSTRAINT fk_archived_records_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT ck_archived_records_kind
        CHECK (kind IN ('ORDER', 'AUDIT_EVENT', 'INTEGRATION_EVENT')),
    CONSTRAINT ck_archived_records_reference CHECK (length(reference) BETWEEN 1 AND 255),
    CONSTRAINT ck_archived_records_document CHECK (jsonb_typeof(document) = 'object')
) WITH (toast_tuple_target = 128);

CREATE TRIGGER trg_archived_records_set_updated_at
    BEFORE UPDATE ON archived_records
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_archived_records_tenant_id_reference_occurred_at
    ON archived_records (tenant_id, reference, occurred_at DESC, id DESC);
CREATE INDEX ix_archived_records_tenant_id_kind_occurred_at
    ON archived_records (tenant_id, kind, occurred_at DESC, id DESC);
CREATE INDEX ix_archived_records_tenant_id_occurred_at
    ON archived_records (tenant_id, occurred_at DESC, id DESC);

-- These three keep naming an order after it is archived: the points ledger can never change, and
-- coupon limits and first-order rules count past orders. Orders are deleted only by archiving, so
-- without the keys the ids still always name an order, live or archived.
ALTER TABLE loyalty_ledger_entries DROP CONSTRAINT fk_loyalty_ledger_entries_tenant_id_order_id;
ALTER TABLE loyalty_orders DROP CONSTRAINT fk_loyalty_orders_tenant_id_order_id;
ALTER TABLE coupon_redemptions DROP CONSTRAINT fk_coupon_redemptions_tenant_id_order_id;

-- Audit events stay append-only, with one way out: a row whose copy is in the archive may go.
CREATE OR REPLACE FUNCTION refuse_audit_event_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF TG_OP = 'DELETE' AND TG_LEVEL = 'ROW' THEN
        IF EXISTS (SELECT 1 FROM archived_records a
                    WHERE a.id = OLD.id AND a.kind = 'AUDIT_EVENT' AND a.tenant_id = OLD.tenant_id)
        THEN
            RETURN OLD;
        END IF;
    END IF;
    RAISE EXCEPTION 'audit_events is append-only: % is not allowed', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

-- The settings refuse a shorter period too; this holds whatever calls the functions.
CREATE FUNCTION archive_cutoff(keep interval, minimum interval) RETURNS timestamptz
    LANGUAGE plpgsql STABLE AS
$$
BEGIN
    IF keep IS NULL OR now() - keep > now() - minimum THEN
        RAISE EXCEPTION 'These records stay at least % before they are archived, not %', minimum, keep;
    END IF;
    RETURN now() - keep;
END
$$;

-- An order without who placed it and where it went. What was sold and paid stays, as tax records
-- need. The placeholders satisfy the table's checks, so the order can still be restored.
CREATE FUNCTION anonymized_order(placed jsonb) RETURNS jsonb
    LANGUAGE sql IMMUTABLE
    RETURN placed
        || jsonb_build_object('customer_id', NULL, 'guest_name', 'Removed',
                              'guest_email', 'removed@example.invalid',
                              'guest_phone', '+10000000000', 'special_instructions', NULL,
                              'delivery_instructions', NULL, 'delivery_line2', NULL)
        || CASE WHEN placed ->> 'delivery_line1' IS NULL THEN '{}'::jsonb
                ELSE jsonb_build_object('delivery_line1', 'Removed') END;

-- Archives the oldest finished orders, at most batch of them, and returns how many. An order still
-- open, with a refund or dispute still open, or of a day without a sales summary, waits. Lookup
-- links and printed tickets are deleted with the order and not archived: the links are secrets, the
-- tickets repeat the order.
CREATE FUNCTION archive_orders(keep interval, batch integer, anonymize boolean)
    RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS
$$
DECLARE
    older_than constant timestamptz := archive_cutoff(keep, interval '4 years');
    chosen uuid[];
BEGIN
    -- A restoration waits until this batch is done, so it can't fall between choosing a record that
    -- may go again and removing it.
    LOCK TABLE archived_records IN SHARE ROW EXCLUSIVE MODE;
    SELECT array_agg(o.id) INTO chosen
      FROM (SELECT o.id
              FROM orders o
             WHERE o.placed_at < older_than
               AND o.status IN ('PICKED_UP', 'DELIVERED', 'CANCELLED')
               AND NOT EXISTS (SELECT 1 FROM refunds r
                                WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id
                                  AND r.status = 'PENDING')
               AND NOT EXISTS (SELECT 1 FROM disputes d
                                WHERE d.tenant_id = o.tenant_id AND d.order_id = o.id
                                  AND d.closed_at IS NULL)
               -- Reports go on from the day's summary (V581) once its orders are gone.
               AND EXISTS (SELECT 1
                             FROM sales_days s
                             JOIN locations l ON l.tenant_id = s.tenant_id AND l.id = s.location_id
                            WHERE s.tenant_id = o.tenant_id AND s.location_id = o.location_id
                              AND s.day = CAST(o.placed_at AT TIME ZONE s.time_zone AS date)
                              AND s.time_zone = l.time_zone AND NOT s.stale)
               AND NOT EXISTS (SELECT 1 FROM archived_records a
                                WHERE a.id = o.id AND a.restored_until > now())
             ORDER BY o.placed_at
             LIMIT batch
               FOR UPDATE SKIP LOCKED) o;
    IF chosen IS NULL THEN
        RETURN 0;
    END IF;

    INSERT INTO archived_records AS a
           (id, tenant_id, kind, reference, occurred_at, anonymized, document)
    SELECT o.id, o.tenant_id, 'ORDER', o.order_number, o.placed_at, anonymize,
           jsonb_build_object(
               'orders', jsonb_build_array(
                   CASE WHEN anonymize THEN anonymized_order(to_jsonb(o)) ELSE to_jsonb(o) END),
               'order_items', (
                   SELECT jsonb_agg(CASE WHEN anonymize
                                         THEN to_jsonb(i) || '{"special_instructions": null}'
                                         ELSE to_jsonb(i) END)
                     FROM order_items i WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id),
               'order_item_modifiers', (
                   SELECT jsonb_agg(to_jsonb(m))
                     FROM order_items i
                     JOIN order_item_modifiers m
                       ON m.tenant_id = i.tenant_id AND m.order_item_id = i.id
                    WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id),
               'order_status_history', (
                   SELECT jsonb_agg(to_jsonb(h))
                     FROM order_status_history h
                    WHERE h.tenant_id = o.tenant_id AND h.order_id = o.id),
               'payments', (
                   SELECT jsonb_agg(to_jsonb(p))
                     FROM payments p WHERE p.tenant_id = o.tenant_id AND p.order_id = o.id),
               'refunds', (
                   SELECT jsonb_agg(to_jsonb(r))
                     FROM refunds r WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id),
               'refund_items', (
                   SELECT jsonb_agg(to_jsonb(ri))
                     FROM refunds r
                     JOIN refund_items ri ON ri.tenant_id = r.tenant_id AND ri.refund_id = r.id
                    WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id),
               'disputes', (
                   SELECT jsonb_agg(to_jsonb(d))
                     FROM disputes d WHERE d.tenant_id = o.tenant_id AND d.order_id = o.id),
               'deliveries', (
                   -- The tracking page shows where the guest lives.
                   SELECT jsonb_agg(CASE WHEN anonymize THEN to_jsonb(d) || '{"tracking_url": null}'
                                         ELSE to_jsonb(d) END)
                     FROM deliveries d WHERE d.tenant_id = o.tenant_id AND d.order_id = o.id),
               'delivery_events', (
                   SELECT jsonb_agg(to_jsonb(e))
                     FROM deliveries d
                     JOIN delivery_events e
                       ON e.tenant_id = d.tenant_id AND e.delivery_id = d.id
                    WHERE d.tenant_id = o.tenant_id AND d.order_id = o.id))
      FROM orders o
     WHERE o.id = ANY (chosen)
    -- An order that was restored and has run out its time is archived again as it is now.
    ON CONFLICT (id) DO UPDATE
       SET document = excluded.document,
           -- What was removed once stays removed, whatever the setting is by now.
           anonymized = a.anonymized OR excluded.anonymized,
           restored_until = NULL;

    DELETE FROM guest_order_links WHERE order_id = ANY (chosen);
    DELETE FROM print_jobs WHERE order_id = ANY (chosen);
    DELETE FROM order_status_history WHERE order_id = ANY (chosen);
    DELETE FROM disputes WHERE order_id = ANY (chosen);
    DELETE FROM delivery_events
     WHERE delivery_id IN (SELECT id FROM deliveries WHERE order_id = ANY (chosen));
    DELETE FROM deliveries WHERE order_id = ANY (chosen);
    DELETE FROM refund_items WHERE refund_id IN (SELECT id FROM refunds WHERE order_id = ANY (chosen));
    DELETE FROM refunds WHERE order_id = ANY (chosen);
    DELETE FROM payments WHERE order_id = ANY (chosen);
    DELETE FROM order_item_modifiers
     WHERE order_item_id IN (SELECT id FROM order_items WHERE order_id = ANY (chosen));
    DELETE FROM order_items WHERE order_id = ANY (chosen);
    -- A table made later that also points at orders refuses this and undoes the whole batch, so
    -- nothing of it is lost; RecordArchiveIT fails when one is added.
    DELETE FROM orders WHERE id = ANY (chosen);
    RETURN cardinality(chosen);
END
$$;

-- Archives the oldest audit events, at most batch of them, and returns how many.
CREATE FUNCTION archive_audit_events(keep interval, batch integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS
$$
DECLARE
    older_than constant timestamptz := archive_cutoff(keep, interval '1 year');
    chosen uuid[];
BEGIN
    -- As in archive_orders.
    LOCK TABLE archived_records IN SHARE ROW EXCLUSIVE MODE;
    SELECT array_agg(e.id) INTO chosen
      FROM (SELECT e.id
              FROM audit_events e
             WHERE e.created_at < older_than
               AND NOT EXISTS (SELECT 1 FROM archived_records a
                                WHERE a.id = e.id AND a.restored_until > now())
             ORDER BY e.created_at
             LIMIT batch) e;
    IF chosen IS NULL THEN
        RETURN 0;
    END IF;
    INSERT INTO archived_records (id, tenant_id, kind, reference, occurred_at, anonymized, document)
    SELECT e.id, e.tenant_id, 'AUDIT_EVENT', e.action, e.created_at, false,
           jsonb_build_object('audit_events', jsonb_build_array(to_jsonb(e)))
      FROM audit_events e
     WHERE e.id = ANY (chosen)
    ON CONFLICT (id) DO UPDATE SET restored_until = NULL;
    DELETE FROM audit_events WHERE id = ANY (chosen);
    RETURN cardinality(chosen);
END
$$;

-- Archives the oldest provider events that are finished, at most batch of them. After this the
-- same event would be taken for a new one, but providers stop sending an event again within days.
CREATE FUNCTION archive_integration_events(keep interval, batch integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS
$$
DECLARE
    older_than constant timestamptz := archive_cutoff(keep, interval '1 year');
    chosen uuid[];
BEGIN
    -- As in archive_orders.
    LOCK TABLE archived_records IN SHARE ROW EXCLUSIVE MODE;
    SELECT array_agg(e.id) INTO chosen
      FROM (SELECT e.id
              FROM integration_events e
             WHERE e.processed_at < older_than
               AND NOT EXISTS (SELECT 1 FROM archived_records a
                                WHERE a.id = e.id AND a.restored_until > now())
             ORDER BY e.processed_at
             LIMIT batch
               FOR UPDATE SKIP LOCKED) e;
    IF chosen IS NULL THEN
        RETURN 0;
    END IF;
    INSERT INTO archived_records (id, tenant_id, kind, reference, occurred_at, anonymized, document)
    SELECT e.id, e.tenant_id, 'INTEGRATION_EVENT', e.event_type, e.created_at, false,
           jsonb_build_object('integration_events', jsonb_build_array(to_jsonb(e)))
      FROM integration_events e
     WHERE e.id = ANY (chosen)
    ON CONFLICT (id) DO UPDATE SET document = excluded.document, restored_until = NULL;
    DELETE FROM integration_events WHERE id = ANY (chosen);
    RETURN cardinality(chosen);
END
$$;

-- Puts one archived record's rows back until a time, after which the next run archives them again.
-- A record that is back already only stays longer: its rows can still be there after that time,
-- until the run. A column added since the record was archived gets its default. A migration that
-- renames a column of these tables renames it in archived_records.document too.
CREATE FUNCTION restore_archived_record(record_tenant uuid, record_id uuid, until timestamptz)
    RETURNS void
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS
$$
DECLARE
    archived jsonb;
    part text;
    present text;
BEGIN
    UPDATE archived_records
       SET restored_until = until
     WHERE id = record_id AND tenant_id = record_tenant AND restored_until IS NOT NULL;
    IF FOUND THEN
        RETURN;
    END IF;
    UPDATE archived_records
       SET restored_until = until
     WHERE id = record_id AND tenant_id = record_tenant
    RETURNING document INTO archived;
    -- Parents before the rows that point at them. The names are fixed here, never from the record.
    FOREACH part IN ARRAY ARRAY['orders', 'order_items', 'order_item_modifiers',
        'order_status_history', 'payments', 'refunds', 'refund_items', 'disputes', 'deliveries',
        'delivery_events', 'audit_events', 'integration_events']
    LOOP
        CONTINUE WHEN jsonb_typeof(archived -> part) IS DISTINCT FROM 'array';
        SELECT string_agg(quote_ident(a.attname), ', ' ORDER BY a.attnum) INTO present
          FROM pg_attribute a
         WHERE a.attrelid = to_regclass('public.' || part) AND a.attnum > 0
           AND NOT a.attisdropped AND a.attgenerated = ''
           AND archived -> part -> 0 ? a.attname;
        EXECUTE format('INSERT INTO public.%1$I (%2$s) '
                       'SELECT %2$s FROM jsonb_populate_recordset(NULL::public.%1$I, $1)',
                       part, present)
          USING archived -> part;
    END LOOP;
END
$$;

-- The application may archive and restore through these functions and read the archive, and no more.
DO
$$
DECLARE
    runtime_role constant text := '${runtime_role}';
    allowed text;
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON archived_records FROM %I', runtime_role);
    FOREACH allowed IN ARRAY ARRAY[
        'archive_orders(interval, integer, boolean)',
        'archive_audit_events(interval, integer)',
        'archive_integration_events(interval, integer)',
        'restore_archived_record(uuid, uuid, timestamptz)'
    ]
    LOOP
        EXECUTE format('REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC', allowed);
        EXECUTE format('GRANT EXECUTE ON FUNCTION %s TO %I', allowed, runtime_role);
    END LOOP;
END
$$;
