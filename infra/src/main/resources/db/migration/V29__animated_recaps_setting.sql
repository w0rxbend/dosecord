-- V29: the "Animated recaps" setting (VISUALS IMG-31, supervisor decision of
-- 2026-11-28). With it on, the monthly report ends with the month in motion,
-- a short silent MP4 sent with sendAnimation after the month's pages, drawn in
-- the 30 minutes before the report; the pages stay the still month cards when
-- the video is not ready. Off by default, so no existing account changes what
-- it receives.

-- ---------------------------------------------------------------------------
-- Identity: the account's animated recaps switch.
-- ---------------------------------------------------------------------------

ALTER TABLE users ADD COLUMN animated_recaps boolean NOT NULL DEFAULT false;
