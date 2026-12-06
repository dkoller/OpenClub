-- Club style: how headings and buttons look, beyond the colours (OpenAPI 1.50.0). Both default to today's look.
ALTER TABLE clubs
    ADD COLUMN heading_style TEXT NOT NULL DEFAULT 'standard' CHECK (heading_style IN ('standard', 'slab')),
    ADD COLUMN button_shape TEXT NOT NULL DEFAULT 'standard' CHECK (button_shape IN ('standard', 'pill'));
