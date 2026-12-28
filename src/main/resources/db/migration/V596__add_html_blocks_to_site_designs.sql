-- The HTML blocks a platform operator adds to a restaurant's home page (KAN-345): a list of
-- {id, name, width, html, frameSources}. The HTML is cleaned by the application before it is saved.
--
-- One list for the draft and the published page, whose sections point at a block by its id, so an
-- operator's edit is live at once and the owner's draft never holds an old copy of it.
ALTER TABLE site_designs
    ADD COLUMN html_blocks jsonb NOT NULL DEFAULT '[]'::jsonb;
