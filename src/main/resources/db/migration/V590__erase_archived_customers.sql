-- What the archive (V582) still needs, PostgreSQL functions like the rest of it (KAN-188).

-- An archived order without who placed it and where it went: anonymized_order for the order itself,
-- the notes of its lines, and of a delivery its tracking page and what DoorDash answered, which can
-- quote the address.
CREATE FUNCTION anonymized_order_document(document jsonb) RETURNS jsonb
    LANGUAGE sql IMMUTABLE
    RETURN document || jsonb_build_object(
        'orders', jsonb_build_array(anonymized_order(document -> 'orders' -> 0)),
        'order_items', (
            SELECT jsonb_agg(line || '{"special_instructions": null}')
              FROM jsonb_array_elements(CASE jsonb_typeof(document -> 'order_items')
                                            WHEN 'array' THEN document -> 'order_items'
                                            ELSE '[]' END) line),
        'deliveries', (
            SELECT jsonb_agg(delivery || '{"tracking_url": null, "problem": null}')
              FROM jsonb_array_elements(CASE jsonb_typeof(document -> 'deliveries')
                                            WHEN 'array' THEN document -> 'deliveries'
                                            ELSE '[]' END) delivery));

-- One place for the rule: an order marked anonymized never keeps the person, whatever wrote it.
CREATE FUNCTION anonymize_archived_order() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, public, pg_temp AS
$$
BEGIN
    NEW.document := anonymized_order_document(NEW.document);
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_archived_records_anonymize
    BEFORE INSERT OR UPDATE ON archived_records
    FOR EACH ROW WHEN (NEW.anonymized AND NEW.kind = 'ORDER')
    EXECUTE FUNCTION anonymize_archived_order();

-- Takes who ordered out of a deleted customer's archived orders for good (KAN-69), the ones they
-- placed as a guest with their address too. The trigger above does the removing.
CREATE FUNCTION erase_archived_customer(record_tenant uuid, customer uuid, email text)
    RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS
$$
DECLARE
    erased integer;
BEGIN
    UPDATE archived_records a
       SET anonymized = true
     WHERE a.tenant_id = record_tenant
       AND a.kind = 'ORDER'
       AND (a.document -> 'orders' -> 0 ->> 'customer_id' = customer::text
            OR a.document -> 'orders' -> 0 ->> 'guest_email' = email);
    GET DIAGNOSTICS erased = ROW_COUNT;
    RETURN erased;
END
$$;

-- As in V582, but it locks the record first, so two restorations at once put its rows back once.
CREATE OR REPLACE FUNCTION restore_archived_record(
    record_tenant uuid, record_id uuid, until timestamptz)
    RETURNS void
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS
$$
DECLARE
    archived jsonb;
    is_back boolean;
    part text;
    present text;
BEGIN
    -- Waits for a batch being archived, which waits for this once it is here (V582).
    LOCK TABLE archived_records IN ROW EXCLUSIVE MODE;
    -- A second restoration at the same moment waits here and then sees that the rows are back.
    SELECT a.document, a.restored_until IS NOT NULL
      INTO archived, is_back
      FROM archived_records a
     WHERE a.id = record_id AND a.tenant_id = record_tenant
       FOR UPDATE;
    UPDATE archived_records
       SET restored_until = until
     WHERE id = record_id AND tenant_id = record_tenant;
    IF is_back THEN
        RETURN;
    END IF;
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

DO
$$
DECLARE
    runtime_role constant text := '${runtime_role}';
    erase constant text := 'erase_archived_customer(uuid, uuid, text)';
BEGIN
    EXECUTE format('REVOKE EXECUTE ON FUNCTION %s FROM PUBLIC', erase);
    EXECUTE format('GRANT EXECUTE ON FUNCTION %s TO %I', erase, runtime_role);
END
$$;
