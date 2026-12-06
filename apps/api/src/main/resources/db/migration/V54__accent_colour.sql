-- Accent colour: an optional second brand colour for highlights, active states and badges (OpenAPI 1.49.0).
-- Unlike brand_color, it has no WCAG white-text constraint because the app auto-detects text colour.
ALTER TABLE clubs
    ADD COLUMN accent_color TEXT CHECK (accent_color ~ '^#[0-9a-f]{6}$');
