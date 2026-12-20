-- Public menu search (KAN-86): words in an item's name, through a full-text index with the simple
-- configuration (no stemming, so it works for any language and for dish names), and exact tags.
CREATE INDEX ix_menu_items_name_search ON menu_items USING gin (to_tsvector('simple', name));
CREATE INDEX ix_menu_items_tags ON menu_items USING gin (tags);
