-- Storefront search over item names and tags (KAN-86) with PostgreSQL's built-in full-text search,
-- so no extension is needed. The 'simple' configuration lower-cases words without stemming, which
-- suits dish names in any language; a name word ranks above a tag.
--
-- array_to_string is only STABLE in general, but for text[] its result never changes, so the
-- wrapper may be IMMUTABLE, which a generated column requires.
CREATE FUNCTION menu_item_search_document(name text, tags text[])
    RETURNS tsvector
    LANGUAGE sql
    IMMUTABLE
    PARALLEL SAFE
    RETURN setweight(to_tsvector('simple', name), 'A')
        || setweight(to_tsvector('simple', array_to_string(tags, ' ')), 'B');

ALTER TABLE menu_items
    ADD COLUMN search_document tsvector
        GENERATED ALWAYS AS (menu_item_search_document(name, tags)) STORED;

CREATE INDEX ix_menu_items_search_document ON menu_items USING gin (search_document);
