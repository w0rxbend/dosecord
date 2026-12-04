# Dosegram agent instructions

## Mission and source of truth

Dosegram is a Telegram-native personal health record keeper: a private-chat
bot for the daily loop and a Telegram Mini App for configuration and
exploration, on one Scala 3 backend with PostgreSQL. It grew out of Dosecord, a
Discord medication-reminder bot; [ADR-014](docs/adr/ADR-014.md) records the
pivot. The delivery order and the only product-slice status table are in
[docs/ROADMAP.md](docs/ROADMAP.md) (Appendix B).

Read, in this order, before changing product code or product documentation:

1. This file.
2. The selected roadmap slice, its dependencies and its milestone gate
   (ROADMAP sections 0.5 and 3, Appendix B).
3. The requirement ids the slice names, in the document that owns them, and
   any ADR the slice names.
4. The source and tests that the slice changes.

Precedence (ROADMAP section 0.1):

| Topic | Winning document |
|---|---|
| Delivery order, slice status | [docs/ROADMAP.md](docs/ROADMAP.md) |
| Product behaviour, defaults, wave and tier of a capability | [docs/PRODUCT_SPEC.md](docs/PRODUCT_SPEC.md) |
| Module structure, data model, API conventions, security architecture | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| Chat flows, copy keys, message operations | [docs/BOT_UX.md](docs/BOT_UX.md) |
| Mini App screens, frontend stack, client budgets | [docs/MINI_APP.md](docs/MINI_APP.md) |
| Visual identity, image catalogue, metric and insight definitions | [docs/VISUALS_AND_ANALYTICS.md](docs/VISUALS_AND_ANALYTICS.md) |
| A recorded decision | The ADR in [docs/adr/](docs/adr/README.md). An accepted ADR is amended by an addendum, never rewritten |

[docs/MEDICATION_REMINDER_UX.md](docs/MEDICATION_REMINDER_UX.md) remains the
detailed medication specification, subordinate to `PRODUCT_SPEC.md`. The
research briefs in `docs/research/` are evidence, not requirements. Everything
under `docs/archive/` is history: the Dosecord roadmap and design keep the
evidence of the inherited slices and the detailed reference for the kept
engine, and they govern nothing.

## Current entry point

State of `main` on 2026-11-29 (`3705bcf` and the docs after it), after eighteen rounds of parallel tracks were merged and wired together (the
ninth: the new-user review and trends with the share builder, no
migration; the tenth: chat analytics, V23, and image round 4; the
eleventh: image round 5 and the Mini App go-live rehearsal, no
migration; the twelfth: analytics round 6, V26, and the animated mood
blob, V25; the thirteenth: the settings hub in chat and the mood
stickers, no migration; the fourteenth: the year in the Mini App and
images drawn ahead of their send time, no migration; the fifteenth: two
periods compared and the native Mini App, no migration; the sixteenth:
the rhythm of the day and corrections of past entries in the Mini App,
no migration; the seventeenth: version 2 of the record summary and one
reminders hub in the Mini App, no migration; the eighteenth: the month
in motion, V28, and a pattern card for every insight rule, no
migration), plus the fixes of the verifications of 2026-11-14 (V13),
2026-11-15 (V18) and 2026-11-27, and V22 (sealed file ids and export
parameters), and V24 (the order of an answer's messages, 2026-11-28),
and the leftovers of the verification of 2026-11-28 and of `9ac3b88`,
and the two fixes of the verification of the fifth round, and the
fixes of its open findings (reports never dropped for a nudge, one
restore of a deleted entry, a rollup day read while the worker holds it;
no migration).
The migrations are V1 to V19 and V22 to V30, 28 files
(`scripts/check-frozen-migrations.sh` prints `28 migrations unchanged
(V1 to V19, V22 to V30)`); V20 and V21 must never be added; the motion
track's V29 merged as V28 (supervisor decision, 2026-11-29). Cycle 22
then added V29 (nullable `users.region` and `consent_events.region`) and
V30 (insert-only: a medication row needs an active medication consent;
no new table). The next migration is V31. The highest action id in
use is 646 (`settings.region_set`; sleep history is 625 and 626). G2.8
stays `building`. The live database is at V30 and runs `125c3f5` (the deploy
of `docs/OPERATIONS.md` section 36, on 2026-12-01, from schema 28). Section 35
is the procedure that start followed (it replaces section 34, which replaced section
33, which replaced section 32, whose start of `e4da6d8` on 2026-11-29 ended on one failed `getMe`;
section 33.2 has the cause, a network failure at that moment, not a
code change, and the start now asks again; sections 8 to 31 the
earlier parts). The Mini App
is off on live; `docs/DEPLOY_MINIAPP.md` is the owner's switch to turn
it on.
Appendix B and its status notes are the record; this is the short form.

- Foundation: G0.3 (`d6a033d`), G0.4 (`b6530a3`) and G0.5 (`fb6b317`) are
  `green`. G0.2 is `building`. G0.1 is not performed: `docs/traceability.csv`
  and `scripts/traceability-check.sh` do not exist.
- Telegram (`adapter-telegram`, ADR-019): a hand-written Bot API client behind
  a transport seam, a fake wire, long polling, flood control. `app` selects it
  from the settings. Long polling and the webhook endpoint
  `POST /tg/webhook/{path_secret}` (`TELEGRAM_UPDATES_MODE=webhook`) both
  store each update in `inbound_inbox` (V3, ADR-017) before acknowledging it;
  `InboxProcessor` applies each chat's updates in order (G1.7).
- Images (`report-renderer`, `report-renderer.resvg`, ADR-022): cards are drawn
  from a scene tree through SVG and a resvg child process, each with a text
  equivalent. `app` draws the mood, water and daily summary cards and keeps
  their bytes in `render_assets` for at most one hour and their file ids in
  `telegram_file_cache`; it needs `RESVG_PATH` and `RENDER_FONTS_DIR`, and
  without them every image is sent as its text. The container image has
  resvg 0.49.0 (built from its pinned source) and the font pack, checked by
  `scripts/image-render-check.sh`. Chat images follow the image theme and discreet
  mode set in the Mini App; a discreet personal card goes behind a spoiler.
  The sleep regularity card (IMG-12) is sent from `/sleep`. The blob is
  revision `dg-blob-2`. "Show as image" on the seven-day `/stats` sends the
  week at a glance (IMG-19), on `/today` the daily summary. The seven-day
  `/stats` also sends IMG-20 to IMG-22 (Water, 7 days; Sleep, 7 nights; Mood
  by weekday). With "Animated mood" on (Mini App settings, V25, off by
  default) a mood check-in is answered with the blob moving for 3 s, H.264
  in MP4 encoded in the JVM (`report-renderer.motion`, JCodec), sent with
  `sendAnimation`, the still card as its fallback. The scheduled reports
  (morning summary, weekly album, monthly pages) are drawn in the 30
  minutes before their send time by `ReportPrerender` (VA-PS-08); a
  report with a page not drawn ahead goes as its text. With "Animated
  recaps" on (`/settings`, V28, off by default) the monthly report's
  album is followed by the month in motion (IMG-31), a video drawn ahead
  with the pages and left out when it is not ready.
  `GreyscaleContrastSuite` keeps every mark of every review card at 3:1
  in greyscale, and the CI job `image-review` attaches the contact and
  vision sheets (G4.7; first green on the runner with `aa3c6c0`).
- Tracking and statistics (`core`, `infra`, ADR-024): hydration, mood, sleep
  (episodes, check-ins, goals; no rollup, read from the episodes), daily
  rollups with a worker that drains their queue, the `Stat` type, text
  statistics, one comparison rule, the sleep regularity figures, and the
  consent ledger (`consent_events`, `consent_state`). The tracking repositories and the ledger are groups of
  the one transaction handle (`Tx.tracking`, `Tx.consents`).
- Nutrition (G8.1 to G8.4, ADR-026 Proposed, V4 `meals` and `meal_plans`):
  the `nutrition` consent, a meal journal by type with optional words (plain
  text until G2.4b), the regular-meal view by the user's plan, a nutrition
  rollup of counts, the food day card (IMG-09) and meal nudges. No numbers,
  photos or estimates.
- Month and insights (analytics track, V5): the month's figures with the
  14-day gate, food included; insight rules IR-01, IR-02, IR-06 behind the
  cross-domain consent, IR-07 and IR-11; month pages, mood calendar and
  timeline; weekly and monthly reports sent by the prompt loop, the weekly
  card with a food row. `/stats year` per area and month with the one-year
  card (IMG-30), IR-05 (mood on days every planned meal was logged), and
  the "What's new" note after a release (`/whatsnew`, V26). Every shown
  insight has its pattern card from one source (`PatternCards.of`): IMG-13
  in the chat (one album from "Show as image" on `/insights`) and the
  chart of each `GET /insights/correlations` item in the Mini App.
- Export (G3.10, G10.4, V6 `export_jobs`, `export_download_tickets`): one ZIP
  of every account-owned table (`ExportCoverage` decides each table), download
  tickets, the file into the chat after one tap on the warning, and the record summary PDF
  (DOC-01) with a food section of counts. Version 2 of the record summary
  (G10.3, 2026-11-29): "Record summary (PDF)" on `/export`, the last row of
  every `/stats` card and S-14; the last 30, 90 or 365 days or a month of the
  last twelve; a cover, page numbers, tagged as far as PDFBox allows, the
  chat's cards (IMG-19, IMG-24, IMG-23, IMG-27, IMG-28, IMG-07) as figures,
  each followed by its text; in discreet mode "Item N" unless the user
  includes the names (kept in the sealed export parameters); at most 8 MB.
- Medication depth (G9.8 to G9.10, G9.12, V8 `medication_inventory`,
  `inventory_events`, `medication_schedules.resume_on`): every N days and
  cycles with presets in the chat and the Mini App builder, a count per
  medication deducted by taken doses, the refill notice with its card
  (IMG-15), "Pause for..." days, and as-needed limits stated as the user's
  own facts.
- Language (G2.22): every catalogue entry, card, API sentence and Mini App
  string is an English and Ukrainian pair, chosen by the account's stored
  locale, else the client's `language_code`, else English; `/language` and
  the Mini App settings switch it. The Ukrainian text has had no
  native-speaker review.
- Encryption at rest (G2.4, G2.4b in part, V10, V11): every Class A column
  that held a value (medication name, alias, instructions, dose snapshots,
  dose notes, meal words, export files, render bytes, stored API answers) is
  sealed with AES-256-GCM under a per-account data key wrapped by `KEK`
  (`infra/crypto`, `core/ports/KeyService`); `SchemaUpgrade` seals old values
  at start. V13 seals outbox payloads and stored replies too (account key, or
  the `transport` service key before the account exists) and the start seals
  and empties the old ones, then vacuums. V19 does the same for the inbox,
  sessions, form runs, callback slots, domain events, reminder titles and
  dose units, and keeps display names empty. V22 seals file ids and export
  parameters; V27 the button labels kept with sent messages and the pages
  of a card waiting to be drawn.
- Audit and deletion (G2.16, G2.17, G5.7, V12): `audit_log` is append-only,
  codes only, written on the transaction of each consent, export, step-up,
  session, settings, deletion and key event. `/privacy` deletes one domain
  or the account (`ErasureCoverage` lists every table); account deletion
  destroys the data keys first, writes the purge list (`PURGE_LIST_PATH`)
  and keeps the audit rows under a tombstone. It also deletes the onboarding
  rows of the account's chat (`chat_key`, V13); a domain deletion deletes the
  export files. Every start replays the purge list (`PurgeReplay`).
- Row-level security (G2.3, V14, V17, ADR-021): every account-owned table
  has forced row-level security with four policies; `RlsSuite` fails for a
  new table that neither calls `dosegram_protect_account_table` in its
  migration nor is listed with a reason. `UnitOfWork.transactionAs(account)`
  and `Tx.actAs` run as `dosegram_app` with the claim; `transaction` runs as
  `dosegram_worker` for the cross-account work. Every Mini App route binds to
  the session's account; a chat update binds once its sender is known.
- Imports (G10.5, G10.7, V15): the Dosegram CSV template and the Apple
  Health export (sleep and water, desktop only), read on the device, with a
  preview, duplicates found by a keyed hash, commit and undo, behind the
  `import` consent; the hidden `/import` points to the Mini App. Imported
  entries are labelled in the API and Mini App lists.
- Sleep, food and report depth (G7.2, G9.2, G9.4, V16): bedtime mode, the
  touchpoint cards, "Adjust times", bedtime chips and nap check-ins; meals
  counted the same way everywhere, food on the month pages, the Mini App
  month and the history calendar; the report offer, the adaptive pause, the
  weekly report on Monday 09:00, the monthly pages as one album; the "Counts
  in reports" switch; "Share a card" from the seven-day `/stats` (IMG-17).
- Operations (G0.8, G2.18 and G2.19 in part): `/readyz` and `/metrics` on the
  health listener, one owner alert per hour for dead outbox rows and
  quarantined updates, `scripts/backup.sh`, `restore-drill.sh`,
  `live-smoke.sh`, gitleaks secret scanning and actions pinned by commit.
  `ProductionPathSuite` starts from `/start` on the fake wire and scans
  every column and a `pg_dump` for the canaries it typed.
  `docs/PERFORMANCE.md` has the probes and the measured hot paths.
- Trends and new-user review (2026-11-27): `/stats trends` and "Trends" on
  the 30-day `/stats` (action id 411) with 30 and 90 days and the card
  IMG-23, one source (`StatsQueryService.trends`) for the chat, the card
  and `GET /insights/overview`; the Mini App share builder
  (`GET /report-cards/{kind}/preview`). `NewUserWalkSuite` walks a new
  user's first day on the production assembly in Ukrainian and English;
  `docs/verification/new-user-review-2026-11-27.md` lists the findings,
  fixed and open.
- Chat analytics and image round 4 (2026-11-27): the morning summary
  (`report_daily`, V23, off by default, from `/reminders`), `/stats meds`
  with the per-medication strip (IMG-07, action ids 442, 443), the share
  preview limits, the colour-vision check of every card, generic captions
  under discreet images, and the month in one image (IMG-24) after the
  monthly pages.
- Image round 5 and the Mini App go-live rehearsal (2026-11-27): the dark
  Rye and Beet that keep every domain hue at 3:1 for every reader (R5),
  the week highlights as the second photo of the weekly report (IMG-25),
  `/mood history` with its blob gallery (IMG-26, action id 474);
  `scripts/miniapp-env.sh`, `miniapp-preflight.sh` and
  `miniapp-rehearsal.sh`, the Caddy and nginx files in `docker/proxy/`,
  and `pnpm --dir miniapp run e2e:https`, the browser suite over TLS.
- Settings hub and mood stickers (2026-11-28): `/settings` (listed, and
  "Settings" in the `/menu` account menu) is one card with every setting
  the account has, each tap edited in place (BOT_UX section 17.1, action
  ids 518 to 533), the chat's only switch for "Animated mood"; one writer,
  `AccountSettingsEdits`, for the chat and the Mini App, audited with field
  codes only. `/mood stickers` makes the account's own set of five blob
  stickers through the vendor-neutral `StickerSets` port, deleted with the
  account; an animated mood answer has its own 9 s deadline
  (`CardDelivery.MotionDeadline`) and a late answer whose picture is stored
  is still sent as the image.
- Two periods and the native Mini App (2026-11-28): `/stats compare`
  (also "Compare periods" on the trends card; action ids 576 to 578)
  sets last week beside this week, last month beside this month, or two
  picked months of the last twelve, per area behind the period's gate,
  the difference in the comparison rule's words, the card IMG-27 and
  `GET /insights/compare` from one source (`StatsQueryService.compare`),
  the Compare tab of Insights. The Mini App paints Telegram's header,
  background and bottom bar, follows fullscreen insets, keeps the
  Insights period or Year tab in CloudStorage, saves the meal sheet on
  MainButton, confirms leaving changed forms, and offers quick actions on
  Today (the dose due now, the default vessel, a mood check-in).
- Rhythm of the day and corrections (2026-11-28): `/stats rhythm` (also
  "Rhythm of the day" on the 30-day `/stats`; action ids 589, 590) shows
  when in the local day each consented area's records fall over 30 days,
  per area behind the 14-day gate, with the card IMG-28 and
  `GET /insights/rhythm` from one source (`StatsQueryService.rhythm`), the
  Rhythm tab of Insights. The Mini App's day detail changes and deletes
  past water entries, check-ins (with a sealed note), nights and meals,
  with Undo (`PATCH` and `restorations` routes), and corrects a dose's
  taken time (`corrected`); each change supersedes the old row, requeues
  its rollups and writes `record.updated` with field names only.
- Reminders hub (2026-11-29): `ReminderSettings` is the one writer of
  reminder plans for the chat and the Mini App, and every change records
  one `audit_log` row of codes (`record.updated` on `reminders`; the
  prompt loop's own turn-off on `scheduler`); `/reminders quiet` goes
  through `AccountSettingsEdits`. The Mini App's Reminders hub lists every
  reminder (water with a custom interval, the morning summary to the
  minute, quiet hours, the day); quiet hours off are stored as the chat
  stores them; "Animated mood" needs the mood consent; "Vibration" and
  "Reduce motion" per device; MainButton on Sleep, Water, Reports and the
  day page.
- Consent: `/start` asks the one-tap enrollment for the one domain the user
  chose before the account exists. Without the `medication` consent no
  medication command, button or API route records or shows anything, and
  withdrawing it pauses every schedule and cancels every open dose in the
  same transaction. `Application.handler` is the one handler composition.
- Chat: besides the medication flows, `/water`, `/mood`, `/sleep`, `/food`,
  `/stats` (with `/stats month`) and `/privacy` with the same one-tap enrollment at
  first use, the hidden `/insights` and `/export`, quick-capture text
  ("250 ml", "mood 4", "slept 23:30 7:10", "lunch: soup"), the mood image as the answer to a
  check-in, and the vessel, daily summary and sleep images on request
  (`core/application/capture`). Typed times, lengths, days, doses and zones
  are read leniently (`core/domain/input`, BOT_UX 15.6).
- API and Mini App (`api`, `miniapp`, ADR-016, ADR-020): session exchange,
  Today read, the medication and schedule registry, water, mood, sleep and
  meal routes, the history calendar, settings, consents, exports and download
  tickets, `GET /insights/overview`, `/insights/month` and
  `/insights/correlations` behind `MINIAPP_ENABLED`, which production accepts only with an https
  `MINI_APP_URL` and an explicit `HTTP_PORT` (ADR-016 addendum).
  Sessions and idempotency records are rows of `miniapp_sessions` and
  `idempotency_keys`. Screens: Today, medications, Log, water, mood, sleep,
  food, Insights (a 7, 30 and 90-day dashboard with the previous period in
  words, month, the year from `GET /insights/year` with week heat charts,
  and patterns with the IR-05 card), reports and export, history and day detail,
  settings with the day profile page and the chat's "Counts in reports" and
  "What's new" switches, and set-up (S-19); the domain colours are the R5
  image hues. The app records and withdraws
  no consent. Today answers a dose (`POST /occurrences/{id}/actions`, the
  chat's `DoseCommands`, vendor `miniapp`) and Insights shares a card
  through the report queue (`/report-cards`). The container image
  serves the built Mini App, `docs/DEPLOY_MINIAPP.md` is the deploy guide,
  and `pnpm --dir miniapp run e2e` is the browser suite with an axe scan of
  every screen (G3.12).

Every slice these touch is `building`, none is `green`. The owner runs the
bot on real data since 2026-11-15 (`dba2825`, V17). Agents build and test
against the fake wire and hand-written fixtures and make no live sends. The
spikes G1.1 to G1.3, every live smoke and every owner action from OA-2 on
are open.

Useful next, in this order:

1. Owner: a staging bot (OA-4). Then G1.1 (replace the hand-written fixtures
   and error strings with recordings), live smoke LS-1 for G1.6, and G1.3.
2. The image gate with rendering on, now that the Dockerfile has the resvg
   stage, the font pack and the built Mini App (G1.2, G1.9).
3. What G1.7 left open: live smoke LS-2 after G1.8 and OA-6, OA-7; TG-05
   under load; rotation with two header secrets.
4. What the seventh round left open: of G2.3 the `SECURITY DEFINER` claim
   functions for the loops, a fail-closed `transaction`, the chat-keyed
   tables and the unbound idempotency and session stores; of G9.2 the 60-day
   simulation and pre-rendering; of G10.7 keeping a device night next to a
   self-reported one, the device name and G10.6 (OA-12); checkpoints CP2-a, CP10-a, CP10-b; live sends of the album, the
   share card and the report offer.
5. What the fourth round left open: the step-up, `/privacy` button and e2e
   flow of the export (G3.10).
6. What the fifth round left open: the native-speaker review of the
   Ukrainian copy; every N weeks, interval from a fixed start and several day
   groups (G9.8, G9.9); the refill notice against the nudge budget, the
   course-finished message and pause with a date in the Mini App (G9.10,
   G9.12).
7. What the consent and store work of 2026-11-13 left open: of G2.8,
   the owner must set `ONBOARDING_REGIONS` before a new signup (empty
   turns every new person away), plus live sends and the native-speaker
   review; the coded steps are in and the slice stays `building`. Still
   open: the `StorageError` port of G2.1, and of G2.4b the file ids, step-up
   parameters, the WAL half of the dump test and the scheduled rotation of
   the inbox key, each schema change as a new versioned migration. ARCHITECTURE section 10.17 lists the
   schema areas and the rules for adding a table; a new table also needs an
   `ErasureCoverage` and an `ExportCoverage` entry.
8. What the sixth round left open: the CI run of G0.8 on a pushed branch;
   the purge-list replay and canary decryption of the restore drill (G2.19);
   the 7-day deletion delay, menu-button reset and `deleteMessage` of
   BUX-DEL-04, the 13-month audit retention (G11.8) and the hash chain
   (G11.6b); the rest of G2.18; dropping the emptied plaintext columns; the
   image gate after the compose change. G2.6 (English catalogue) is eligible
   by dependency and untouched.
9. What the eighth round left open: the contact-sheet review by another
   reviewer and the greyscale check; the unfixed hot spots of
   PERFORMANCE.md; live checks of the dose answer (MA-TODAY-4), the share
   card and the images. On main since the ultracode merge: IMG-20 to IMG-22
   buttons, the refill golden, a medication-only weekly report, the Today
   occurrence sheet for the actions the API already accepts (no Taken-at
   field), the as-needed sheet, one inline mood check-in, insight blocks
   that load near the viewport, and a week-chart tap that opens the day.
10. What the ninth round left open: live sends of the trends message,
    IMG-23 and a builder card; the IMG-23 contact-sheet review and greyscale
    check; a PERFORMANCE.md probe for the share preview; the open findings
    of the new-user review (two image consent cards from two taps, two
    keyboards at once for the goal card and water-plan offer, re-edits of
    every earlier card of a dose, one Ukrainian word for Undo and Cancel, a
    Back with nowhere to go, no default zone, terse `/stats`, no export
    button on `/privacy`, repeat cards not replacing the old one); the old
    plan names in `miniapp/src/mock/reminders.ts`.
11. What the tenth round left open: live sends of the morning summary,
    `/stats meds`, the poster and a discreet caption.
12. What the eleventh round left open: the owner's go-live of the Mini
    App (public host, certificate, BotFather, OA-8) and live check LS-6;
    the share builder offered without `RESVG_PATH` (its preview answers
    404, DEPLOY_MINIAPP.md); live sends of the weekly album with
    highlights and the mood gallery; their contact-sheet review by another
    reviewer.
13. What the twelfth round left open: live sends of `/stats year`, the
    one-year card (IMG-30), the "What's new" note and the animated mood
    (`sendAnimation` playback on every client); the TGS sticker (spike S5); contact-sheet reviews of
    IMG-30 and the motion by another reviewer; the load flakes of
    `NewUserWalkSuite`, `TelegramLaunchSuite` and `SessionApiSuite`
    (ROADMAP Appendix B, integration of 2026-11-28; the `freePort()`
    collision between test JVMs is fixed, `cc8058d`),
    and from the verification of 2026-11-28: the deploy of V27, which
    seals the `/meds` button labels and the waiting card pages that held
    medication names in plaintext (G2.4b, OPERATIONS section 23, owner's
    step; the same start rebuilds the daily rollups now that every dose
    counts on its scheduled day, ADR-012 addendum; done); the hang of
    `WorkerLoopCancelPgSuite` is reproduced and fixed (`313c7a0`, ROADMAP
    Appendix B, verification of 2026-11-29).
14. What the thirteenth round left open: live sends of `/settings` and
    its edits, of the sticker set and of the animated answer on real
    clients; the settings BOT_UX section 17.1 lists as not built (time
    zone by shared location is refused by PRODUCT_SPEC R-IDC-12), quiet
    hours off only by `/reminders quiet off`, no audit of anchors and work
    hours; the acceptance criteria of G2.14 itself (deferral modes, the
    discreet canary scan, silent snooze); for the stickers: no removal row
    in a purge-list replay, the set kept when the images consent is
    withdrawn, sticker calls outside the flood gate, `/mood stickers` named
    nowhere but itself, video and TGS stickers; the child-kill race of
    `ResvgWorkerPoolSuite` (ROADMAP Appendix B, integration of 2026-11-28,
    second round).
15. What the leftovers of the verification of 2026-11-28 left open
    (ROADMAP Appendix B): a rollback to `4a9b03a` still kills its
    `sticker_set_removal` rows; live sends of the late note. Fixed on
    2026-11-28 (fourth round, OPERATIONS sections 27 and 28): the claim leaves a
    newer op's rows queued, and the month card names the outage days; and
    (`3276a3e`, OPERATIONS section 29) a row that follows an unknown-kind or
    unknown-op row goes 30 minutes after it fell due, without it.
16. What the fourteenth round left open (ROADMAP Appendix B,
    integration of 2026-11-28, third round): the deploy of the head
    (OPERATIONS section 30, which replaces section 29; CI is green again
    since `88aedce`); of G4.7
    the pixel goldens inside the production image, the seeded one-pixel
    change and the contact-sheet review by another reviewer; of VA-PS-08
    the 0 to 600 second per-account offset and pre-rendering a report
    decided late after downtime (it goes as text); IMG-12's typical times
    over the nights; no Ukrainian alias for `summary`; the Mini App's
    summary picker in whole hours only (the pattern cards of every rule
    are on `main` since `3705bcf`, item 21);
    "Animated mood" shown in the Mini App without the mood consent; the
    Year tab, pattern card and new switches unchecked live (OA-8, LS-6);
    the native-speaker review of the new Ukrainian copy.
17. What the fifteenth round left open (ROADMAP Appendix B,
    integration of 2026-11-28, fourth round): live sends of
    `/stats compare`, its picker and IMG-27; IMG-27's contact-sheet review
    by another reviewer; a PERFORMANCE.md probe for
    `GET /insights/compare`; no Back on the month picker; pairs only from
    January 2025 to October 2045 (the 16-bit code of a consent card);
    `/stats compare` absent from the "What's new" note; of the native Mini
    App the live check on real clients (frame colours, insets, haptics,
    CloudStorage, quick actions; OA-8, LS-6), the "Vibration" and "Reduce
    motion" switches, SecondaryButton and MainButton on Sleep, Water,
    Reports and the day profile; initial JavaScript at 69.79 of the
    70 KB budget; the native-speaker review of the new Ukrainian copy.
    From the verification of `9ac3b88` (ROADMAP Appendix B, leftovers of
    that verification): the `ProductionPathSuite` half of the
    tampered-button flake was a handler toast later than the 300 ms grace
    (fixed, `471d81b`); the `TelegramLaunchSuite` half can only be the
    1.5 s watchdog firing before the mediator's check, a stall of the test
    JVM, and stayed unreproduced in 54 loaded runs; live sends of the
    every-tap toasts (`tap.*`, BOT_UX section 4.4).
18. What the sixteenth round left open (ROADMAP Appendix B,
    integration of 2026-11-28, fifth round): the deploy of the head
    (OPERATIONS section 31, which replaces section 30); live sends of `/stats rhythm`, its button
    and IMG-28; IMG-28's contact-sheet review by another reviewer; a
    PERFORMANCE.md probe for `GET /insights/rhythm`; `/stats rhythm`
    absent from the "What's new" note; of the corrections the live check
    once the Mini App is on (OA-8, LS-6), the note on the check-in screen
    itself, mood tags, moving a water entry to another day in the sheet,
    cursor paging of the history (G9.11), the field-level merge of
    MA-CONC-4, a mood-note canary in `ProductionPathSuite`, and the
    `import_job_id` lost by restoring an imported entry; initial
    JavaScript at 69.84 to 69.89 of the 70 KB budget after `271f631`
    (70.01 on `330d96d` in a clean build); `InsightsScreen.svelte` at
    197 of the 200-line component rule; the native-speaker review of the
    new Ukrainian copy. In the first full test run of the edits merge,
    on a host loaded by other sessions (load average up to 39 on 16
    cores), the retired-key tap of `ProductionPathSuite` got no
    stale-button toast within 60 s and the Ukrainian `NewUserWalkSuite`
    summary came without its daily card; both suites were green alone
    and in the next full run (cause not proven; the 1.5 s watchdog and
    the card deadline are wall-clock bounds a stalled JVM misses).
19. What the verification of the fifth round left open (ROADMAP
    Appendix B, verification of 2026-11-28, fifth round, and its fixes):
    fixed on 2026-11-28 and 2026-11-29 (supervisor decision, PRODUCT_SPEC
    section 3.2, BOT_UX BUX-NOTIF-11): a scheduled report is never
    dropped for a nudge, the nudge yields, and a report held back goes
    later the same morning (`34fb7b4`, the 60-day
    `ReportDeliverySimulationSuite`); two concurrent restorations of one
    deleted entry insert one copy (`5ba6568`, a row lock, no migration);
    a read of a rollup day the worker holds computes it from its records
    (`44ae569`, found by that simulation on a loaded host). Open: the
    deploy of the head to live (owner's step, now section 32); the retired-key tap of `ProductionPathSuite` (not
    reproduced in 9 full runs and 312 more runs of its test under load; the
    callback answer's timeline is now printed when it fails, `fbecd37`);
    a held report whose hold outlasts the morning is recorded `stale`,
    not with the reason that held it; a nudge before a report later the
    same morning is not reserved against the budget; a second restore
    with the same key while the first is uncommitted answers "unknown
    entry" instead of the replay; the image deadlines of
    `NewUserWalkSuite` on a loaded host; live sends of "Sent below." and
    of a report held past quiet hours.
20. What the seventeenth round left open (ROADMAP Appendix B,
    integration of 2026-11-29): the deploy of the head (OPERATIONS
    section 32, which replaces section 31, rehearsed on 2026-11-29 with
    `14d1f7f`; the verification's fixes `313c7a0` and `383c025` after it
    are a test and the order of two reads of the rollups; now section
    33, after the failed start of 2026-11-29: transient start-up
    failures are asked again for up to 5 minutes of pauses, and
    `TelegramStartSuite` starts the production `main` against a local
    Bot API; the record summary is drawn between two transactions);
    live sends of
    the record summary buttons on `/export` and `/stats`, the month
    picker, the names question and the PDF in the chat; of DOC-01 a
    PDF/UA checker (spike S8), the cross-representation test VA-DOC-01a,
    the notes, name-on-report, section and language options; of the
    reminders hub a preview of a custom water interval, quiet hours off
    in place, sound per kind, the daily budget control, "Pause everything
    until", SecondaryButton, a `turn_on` audit row written by re-resuming
    a plan already on, and the live check once the Mini App is on (OA-8,
    LS-6); initial JavaScript at 69.38 of the 70 KB budget; the
    native-speaker review of the new Ukrainian copy.
21. What the eighteenth round left open (ROADMAP Appendix B,
    integration of 2026-11-29, second round): the deploy of the head
    with V28 (OPERATIONS section 34, which replaces section 33; checked
    with Flyway, not rehearsed with the jars); of the month in motion
    (IMG-31, "Animated recaps") live playback on real clients, a
    contact-sheet review of its key frames by another reviewer, the
    recap on `/stats month`, a moving preview in the Mini App, the
    "What's new" line, a retry of a video that timed out in the
    pre-render, a PERFORMANCE.md probe of laying out its frames on the
    prompt loop's transaction; of the pattern cards (IMG-13 for every
    rule, `GET /insights/correlations` with `chart`, `period` and
    `evidence`) a contact-sheet review of the 7 new fixtures by another
    reviewer, live sends of the `/insights` album and empty state, a
    PERFORMANCE.md probe of the route; the Mini App checks on real
    clients (OA-8, LS-6); initial JavaScript at 69.64 of the 70 KB
    budget; the native-speaker review of the new Ukrainian copy; the
    Ukrainian `NewUserWalkSuite` summary without its daily card on a
    loaded host, seen again once (cause not proven).

## Agent workflow

Use the process in [docs/AGENTIC_DEVELOPMENT.md](docs/AGENTIC_DEVELOPMENT.md).
For every product slice:

1. Take exactly one roadmap slice. State its dependencies and acceptance
   criteria before editing.
2. Check the dependencies and the milestone gate in Appendix B. Where a slice
   needs a live check or an owner action, build everything up to it and record
   the remaining live step; never mark it passed.
3. Make the smallest vertical change that satisfies the slice. Do not bundle
   adjacent cleanup, later roadmap work, or a design change.
4. Write the test first for behaviour. Run the slice's stated verification and
   the standard gate of ROADMAP section 0.6, each command separately, and
   record the executed test count per module. Do not replace the stated
   acceptance criteria with narrower checks, and do not weaken or skip a test
   to get a green run.
5. Owner's standing instruction (2026-11-13, push added 2026-11-30): work is
   committed directly to `main`, in small conventional commits, each after a
   green standard gate, and that commit is pushed to `origin/main`. A change
   that cannot be made green is not committed and not pushed; report the
   decisive output instead. Never force-push. Live sends, secret access and
   deployments still need the owner's separate authorisation.
6. Update Appendix B only when the roadmap's definition of the status is met.

## Boundaries

- Keep `core` and `contracts` vendor-neutral. `scripts/check-vendor-symbols.sh`
  is a release gate, not an optional convention; it also keeps the retired
  vendor and product names out of code and configuration.
- The Python prototype, its broker-based compose stack, the Discord adapter
  and the Zulip and Matrix profiles are deleted and must not return. Treat
  them as git history, not as a pattern to extend.
- Never log credentials, the bot token, `initData`, request URLs, message
  bodies, medication names, photos, or notes of any kind (dose, food, mood,
  sleep). Do not collect passwords in chat. Do not read or print `.env` or any
  secret file.
- Keep all copy and insights non-clinical and non-causal. The product records
  what the user did and reminds the user of what the user configured; it must
  not prescribe, advise a dose, interpret a value or compute a health score.
- Every generated image has a text equivalent.
- The schema baseline is frozen (ADR-002 addendum of 2026-11-13): the owner's
  live database holds real data. Never edit a committed migration,
  `V1__baseline.sql` included, and never run `flyway repair`. Every schema
  change is a new versioned migration (`V2`, `V3` and so on), listed in
  `scripts/frozen-migrations.sha256` in the commit that adds it;
  `scripts/check-frozen-migrations.sh` enforces this in the standard gate.
  ARCHITECTURE section 10.17 has the rules. Never drop, truncate or recreate
  a database that holds the owner's data.
- Do not add a product slice absent from the roadmap. A user-directed
  repository-governance change may be separate, but must not alter the
  roadmap's product status.

## Handoff standard

A handoff must name the roadmap slice, files changed, verification performed,
and the next dependency-unblocked slice. Leave the worktree clean apart from
the intentional change. Do not claim completion without evidence for every
acceptance criterion.
