-- V30: a medication row requires an active medication consent (ROADMAP G2.8,
-- AC-IDC-1). The chat, the Mini App route and ScheduleLifecycle.create already
-- refuse the write. This trigger is the database rule, so a direct insert
-- cannot bypass them. A withdrawn consent (granted = false) is not active.
-- Existing rows are left as they are: this is insert-only.

CREATE FUNCTION dosegram_require_medication_consent() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM consent_state
    WHERE account_id = NEW.user_id AND purpose = 'medication' AND granted
  ) THEN
    RAISE EXCEPTION 'dosegram: a medication requires an active medication consent';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER medications_require_consent
  BEFORE INSERT ON medications
  FOR EACH ROW EXECUTE FUNCTION dosegram_require_medication_consent();
