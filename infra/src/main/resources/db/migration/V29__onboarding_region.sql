-- V29: the region step of onboarding (ROADMAP G2.8; PRODUCT_SPEC R-IDC-4,
-- R-IDC-8). A new account declares its region of residence from the short list
-- of BOT_UX step G before the notice; the account keeps it as a setting it can
-- change in /settings and the Mini App, and every consent event records the
-- region the account had declared when it was written. The adult attestation
-- needs no column: it is an 'attestation' event of the ledger, which V1 already
-- allows.
--
-- Both columns are nullable and have no default, so no existing account
-- changes: an account created before this migration has no declared region,
-- its earlier consent events keep none, and it is never asked again.

-- ---------------------------------------------------------------------------
-- Identity: the declared region of the account.
-- ---------------------------------------------------------------------------

ALTER TABLE users ADD COLUMN region text CHECK (region IN ('eu','ua','other'));

-- ---------------------------------------------------------------------------
-- Consent ledger: the region declared when the event was written.
-- ---------------------------------------------------------------------------

ALTER TABLE consent_events ADD COLUMN region text CHECK (region IN ('eu','ua','other'));
