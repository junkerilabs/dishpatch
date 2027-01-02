-- How many chilis the kitchen's tickets show for a choice, such as "Hot".
ALTER TABLE menu_modifier_choices ADD COLUMN spice_level smallint NOT NULL DEFAULT 0;
-- Every existing row has the default, so nothing is checked now.
ALTER TABLE menu_modifier_choices ADD CONSTRAINT ck_menu_modifier_choices_spice_level
    CHECK (spice_level BETWEEN 0 AND 3) NOT VALID;

-- The choices that spice groups have today start as a new one does (SpiceLevel): by the whole name,
-- and never in another group, where "Medium" is a size and "Hot" a drink.
UPDATE menu_modifier_choices c
   SET spice_level = start.level
  FROM (VALUES ('medium', 1), ('spicy', 2), ('hot', 3), ('very spicy', 3), ('very hot', 3),
               ('extra spicy', 3), ('extra hot', 3)) AS start (name, level)
 WHERE lower(btrim(regexp_replace(c.name, '\s+', ' ', 'g'))) = start.name
   AND (EXISTS (SELECT 1 FROM menu_modifier_groups g
                 WHERE g.tenant_id = c.tenant_id AND g.id = c.group_id AND g.name ~* 'spic|heat')
        OR EXISTS (SELECT 1 FROM menu_modifier_choices other
                    WHERE other.tenant_id = c.tenant_id AND other.group_id = c.group_id
                      AND other.name ~* '\mspicy\M|^\s*mild\s*$'));
