-- V21: the rest of onboarding and the course-finished notice (ROADMAP G2.8,
-- G9.12; PRODUCT_SPEC R-IDC-3, R-IDC-4, R-IDC-8, R-SCH-4; supervisor
-- decision, 2026-11-15). Columns are added, nothing is dropped or rewritten,
-- and no existing row changes: an account created before V21 keeps a NULL
-- region, and its consent rows keep a NULL region (ROADMAP G2.8 note on
-- existing accounts).

-- ---------------------------------------------------------------------------
-- Region of residence.
-- ---------------------------------------------------------------------------
-- The region the user declared at onboarding, from the offered list (BOT_UX
-- section 5.3 step G). Only a served region is ever stored: a region that is
-- not served ends onboarding and stores nothing (AC-IDC-15).

ALTER TABLE users ADD COLUMN region text CHECK (region IN ('eu_eea','ua'));

-- Each consent event records the account's region at the time of the event
-- (R-IDC-8). NULL for the events written before V21 and for an account
-- created before it.

ALTER TABLE consent_events ADD COLUMN region text CHECK (region IN ('eu_eea','ua'));

-- ---------------------------------------------------------------------------
-- No medication without the medication consent.
-- ---------------------------------------------------------------------------
-- ROADMAP G2.8 acceptance 1, AC-IDC-1: the database refuses a medication row
-- for an account whose medication consent is not on, whatever the write path.
-- The application checks the consent first (MedicationConsentGate); this rule
-- holds when a path forgets to. The function runs as the inserting role, whose
-- row-level security already limits it to the account of the new row.

CREATE FUNCTION dosegram_require_medication_consent() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM consent_state
                 WHERE account_id = NEW.user_id AND purpose = 'medication' AND granted) THEN
    RAISE EXCEPTION 'dosegram: no medication consent for this account'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'medications_require_consent';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER medications_require_consent BEFORE INSERT ON medications
  FOR EACH ROW EXECUTE FUNCTION dosegram_require_medication_consent();

-- ---------------------------------------------------------------------------
-- Course finished.
-- ---------------------------------------------------------------------------
-- R-SCH-4: after the last occurrence of a schedule with an end date resolves,
-- one silent "course finished" message is sent. The instant it was queued is
-- kept, so it is sent once; "Extend" clears it with the new end date.

ALTER TABLE medication_schedules ADD COLUMN finished_notice_at timestamptz;
