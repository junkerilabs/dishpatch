-- The menu page's layout on each restaurant's website look (KAN-343).
--
-- Empty means nobody picked one: the application fills in the layout the theme was drawn with, so
-- rows saved before this column existed need no change. Like the other parts of the look, the names
-- are listed once, in the application's enum.
ALTER TABLE site_designs ADD COLUMN menu varchar(30);
