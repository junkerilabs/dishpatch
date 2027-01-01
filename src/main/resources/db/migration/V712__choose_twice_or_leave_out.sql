-- KAN-503: an extra chosen more than once, where the menu allows it, is one row for each time.
ALTER TABLE menu_modifier_groups ADD COLUMN repeatable boolean NOT NULL DEFAULT false;

CREATE INDEX ix_order_item_modifiers_tenant_id_order_item_id
    ON order_item_modifiers (tenant_id, order_item_id);
ALTER TABLE order_item_modifiers
    DROP CONSTRAINT uq_order_item_modifiers_tenant_id_order_item_id_modifier_choice_id;

-- Something staff leave out of a dish is no choice of the menu, and costs nothing.
ALTER TABLE order_item_modifiers ALTER COLUMN modifier_choice_id DROP NOT NULL;
-- Every existing row has its choice, so nothing is checked now.
ALTER TABLE order_item_modifiers ADD CONSTRAINT ck_order_item_modifiers_left_out
    CHECK (modifier_choice_id IS NOT NULL OR price_delta = 0) NOT VALID;
