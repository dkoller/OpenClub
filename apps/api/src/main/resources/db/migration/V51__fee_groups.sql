-- Fee groups (OpenAPI 1.46.0, ADR-0008 decision 96): a period remembers the amounts it was created with for children
-- under the adult age and for adult players; null means the base amount (amount_cents). A group with 0 pays no fee.
ALTER TABLE fee_periods
    ADD COLUMN child_amount_cents INTEGER CHECK (child_amount_cents BETWEEN 0 AND 10000000),
    ADD COLUMN player_amount_cents INTEGER CHECK (player_amount_cents BETWEEN 0 AND 10000000);
