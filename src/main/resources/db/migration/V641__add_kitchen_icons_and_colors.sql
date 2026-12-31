-- An icon and a color for a category or a dish on the kitchen's tickets, and the colors of
-- the comments under a dish. A dish without its own follows its category; none of them is a label a
-- guest sees. Every column is empty at first, so nothing on a ticket changes until someone chooses.
ALTER TABLE menu_categories
    ADD COLUMN kitchen_icon  text,
    ADD COLUMN kitchen_color text,
    ADD CONSTRAINT ck_menu_categories_kitchen_icon CHECK (kitchen_icon IN (
        'FLAME', 'TIMER', 'STAR', 'LEAF', 'MEAT', 'FISH', 'BREAD', 'POT', 'BOWL', 'COLD', 'DRINK',
        'DESSERT')) NOT VALID,
    ADD CONSTRAINT ck_menu_categories_kitchen_color CHECK (kitchen_color IN (
        'RED', 'ORANGE', 'GREEN', 'TEAL', 'BLUE', 'PURPLE', 'PINK', 'BROWN')) NOT VALID;

ALTER TABLE menu_items
    ADD COLUMN kitchen_icon  text,
    ADD COLUMN kitchen_color text,
    ADD CONSTRAINT ck_menu_items_kitchen_icon CHECK (kitchen_icon IN (
        'FLAME', 'TIMER', 'STAR', 'LEAF', 'MEAT', 'FISH', 'BREAD', 'POT', 'BOWL', 'COLD', 'DRINK',
        'DESSERT')) NOT VALID,
    ADD CONSTRAINT ck_menu_items_kitchen_color CHECK (kitchen_color IN (
        'RED', 'ORANGE', 'GREEN', 'TEAL', 'BLUE', 'PURPLE', 'PINK', 'BROWN')) NOT VALID;

-- comment_words is a list such as [{"word": "spicy", "color": "RED"}].
ALTER TABLE kitchen_setups
    ADD COLUMN comment_color text,
    ADD COLUMN comment_words jsonb NOT NULL DEFAULT '[]',
    ADD CONSTRAINT ck_kitchen_setups_comment_color CHECK (comment_color IN (
        'RED', 'ORANGE', 'GREEN', 'TEAL', 'BLUE', 'PURPLE', 'PINK', 'BROWN')) NOT VALID,
    ADD CONSTRAINT ck_kitchen_setups_comment_words
        CHECK (jsonb_typeof(comment_words) = 'array') NOT VALID;
