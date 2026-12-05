-- Club colour and logo (OpenAPI 1.48.0, ADR-0008 addendum 56, decision 104): so the app looks like the club's own.
-- The colour is the main colour of buttons and highlights, as lowercase #rrggbb; the API also requires white text on it
-- to reach a 4.5:1 contrast. The logo is a PNG or JPEG of at most 200 KiB, kept here so it is in every backup; its
-- version changes with each upload or removal, so browsers revalidate it. No SVG: it can carry scripts.
ALTER TABLE clubs
    ADD COLUMN brand_color TEXT CHECK (brand_color ~ '^#[0-9a-f]{6}$'),
    ADD COLUMN logo BYTEA CHECK (octet_length(logo) BETWEEN 1 AND 204800),
    ADD COLUMN logo_type TEXT CHECK (logo_type IN ('image/png', 'image/jpeg')),
    ADD COLUMN logo_version INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT clubs_logo_with_type CHECK ((logo IS NULL) = (logo_type IS NULL));
