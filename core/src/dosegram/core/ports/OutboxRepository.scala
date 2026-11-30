package dosegram.core.ports

import dosegram.contracts.ChoiceMapEntry
import dosegram.contracts.MessageHandle

import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Delivery op of an outbox row (DESIGN.md section 7.6, ADR-009). */
enum OutboxOp(val db: String):
  case Send extends OutboxOp("send")
  case Edit extends OutboxOp("edit")
  case Finalize extends OutboxOp("finalize")
  case Delete extends OutboxOp("delete")

object OutboxOp:
  def fromDb(db: String): OutboxOp =
    values.find(_.db == db).getOrElse(throw new IllegalArgumentException(s"unknown outbox op '$db'"))

enum OutboxStatus(val db: String):
  case Queued extends OutboxStatus("queued")
  case Sending extends OutboxStatus("sending")
  case Sent extends OutboxStatus("sent")
  case FailedRetry extends OutboxStatus("failed_retry")
  case FailedPermanent extends OutboxStatus("failed_permanent")
  case Cancelled extends OutboxStatus("cancelled")
  case Dead extends OutboxStatus("dead")

object OutboxStatus:
  def fromDb(db: String): OutboxStatus =
    values.find(_.db == db).getOrElse(throw new IllegalArgumentException(s"unknown outbox status '$db'"))

/** A row of `outbox_messages` as claimed by the dispatcher. `previousAttemptedAt` is the `attempted_at` value the row
  * carried *before* the claim that returned it (null for first attempts); it is what the `possible_duplicate` rule of
  * ADR-009 compares against, because the claim itself overwrites `attempted_at`.
  */
final case class OutboxMessage(
    id: UUID,
    sendKey: String,
    op: OutboxOp,
    kind: String,
    vendor: String,
    accountId: Option[UUID],
    occurrenceId: Option[UUID],
    channelId: Option[UUID],
    epoch: Option[Int],
    payload: String,
    target: Option[String],
    importance: String,
    status: OutboxStatus,
    attempts: Int,
    nextAttemptAt: Instant,
    leaseUntil: Option[Instant],
    attemptedAt: Option[Instant],
    previousAttemptedAt: Option[Instant],
    opsDone: Int,
    possibleDuplicate: Boolean,
    platformMessageId: Option[String],
    lastError: Option[String],
    createdAt: Instant,
    sentAt: Option[Instant],
    /** The chat an answer of the mediator was kept with (V13); `None` for every other row, and for the answer to an
      * update that deleted the account of its chat.
      */
    chatKey: Option[String] = None
)

/** What a producer enqueues. `payload` is an opaque JSON document to the core; the dispatcher's renderer interprets it.
  * `target` (non-send ops) is the encoded handle `chatId:messageId` of the message to act on. `chatId` is the chat of
  * an answer while the chat has an identity: account deletion deletes the answers of the chat with the account, the
  * ones queued before the account existed included (ARCHITECTURE SEC-16). `follows` is the row this one waits for: it
  * is claimed only once that row left the queue (V24, [[OutboxRepository.enqueueInOrder]]).
  */
final case class NewOutboxMessage(
    id: UUID,
    sendKey: String,
    op: OutboxOp,
    kind: String,
    vendor: String,
    accountId: Option[UUID] = None,
    occurrenceId: Option[UUID] = None,
    channelId: Option[UUID] = None,
    epoch: Option[Int] = None,
    payload: String,
    target: Option[String] = None,
    importance: String = "info",
    nextAttemptAt: Instant,
    chatId: Option[String] = None,
    follows: Option[UUID] = None
)

/** The outbox half of the per-event transaction (ADR-003). Claim/record are deliberately separate short transactions:
  * vendor calls happen with no lock held (ADR-009).
  */
trait OutboxRepository:
  /** A recorded delivery handle for stored-reply replay, including a partially completed edit. Recovery must reuse it
    * instead of recreating a missing-source replacement.
    */
  def recordedHandle(vendor: String, sendKey: String): Option[String]

  /** Existing interaction safety row only; replay must retain its durable bookkeeping identity. Never enqueue a new row
    * for expired/private stored replies.
    */
  def replyId(vendor: String, sendKey: String): Option[UUID]

  /** Insert; false when a row with the same `send_key` already exists (ON CONFLICT DO NOTHING). */
  def enqueue(msg: NewOutboxMessage): Boolean

  /** The messages of one answer, in the order the user reads them (V24): each row follows the last row inserted before
    * it, so the claim takes it only once that row left the queue, whatever retries the earlier one needs. One result
    * per message, as [[enqueue]] gives it.
    */
  def enqueueInOrder(messages: List[NewOutboxMessage]): List[Boolean] =
    messages
      .foldLeft((Option.empty[UUID], List.empty[Boolean])):
        case ((previous, results), message) =>
          val inserted = enqueue(message.copy(follows = previous))
          (if inserted then Some(message.id) else previous, inserted :: results)
      ._2
      .reverse

  /** The digest fold of DESIGN.md section 7.5 (ROADMAP M1.8): inserts the digest row, or merges the payload's `items`
    * into the still-queued row with the same `send_key` (one digest per account per 15-minute bucket) and pushes
    * `next_attempt_at` to the later instant. Returns false when the bucket's digest already left the queue (sent, dead,
    * or being sent): the late items are dropped by design — the bucket's digest was delivered.
    */
  def enqueueDigest(msg: NewOutboxMessage): Boolean

  /** Short claim (tx1 of DESIGN.md section 7.6): rows due for the owned vendors, `FOR UPDATE SKIP LOCKED`, flipped to
    * `sending` with `lease_until = now + lease`, `attempted_at = now` and `attempts + 1`. Rows stuck in `sending` are
    * re-claimable once their lease expired. A row whose `follows` row is still queued, retrying or being sent is not
    * due yet (V24).
    */
  def claim(now: Instant, vendors: Seq[String], limit: Int, lease: Duration): List[OutboxMessage]

  /** Records the primary handle right after the primary send; sets the send bit (0) of `ops_done`. */
  def recordHandle(id: UUID, encodedHandle: String): Unit

  /** Terminal write of a successful dispatch; always the last write. */
  def markSent(id: UUID, encodedHandle: String, now: Instant, possibleDuplicate: Boolean): Unit

  /** Reschedules after a retryable failure. The dispatcher routes the row to [[dead]] instead once
    * `OutboxDispatcher.MaxAttempts` is reached (ADR-009); the SQL keeps the same guard so a direct `retry` call cannot
    * exceed the attempt budget either.
    */
  def retry(id: UUID, at: Instant, possibleDuplicate: Boolean, error: String): Unit

  /** Hands a claimed row back as if it had not been claimed: `queued` again, due at `at`, the claim's attempt undone
    * and no error recorded. For a row this release cannot dispatch (a kind written by a newer release), which must
    * neither spend its attempt budget nor go `dead` (rollback safety, supervisor decision of 2026-11-28).
    */
  def leaveQueued(id: UUID, at: Instant): Unit

  /** Lets the rows that follow `id` go when they fell due at `dueBy` or earlier: `id` is a row this release cannot
    * dispatch, left queued for a newer release, which must not hold the rest of its answer for ever (verification of
    * 2026-11-28). Returns how many rows were let go.
    */
  def releaseFollowers(id: UUID, dueBy: Instant): Int

  /** Attempt budget spent or the channel is fatal (ADR-009): terminal `dead` status, the `dosegram_outbox_dead_total`
    * alert source (DESIGN.md section 10).
    */
  def dead(id: UUID, error: String): Unit

  /** Non-retryable, non-fatal failure (`failed_permanent`); no channel action (DESIGN.md section 7.6). */
  def failPermanently(id: UUID, error: String): Unit

  /** A sent answer to a chat whose account was deleted keeps no handle: its message id and target, which name the chat,
    * are cleared (ARCHITECTURE SEC-16).
    */
  def forgetHandle(id: UUID): Unit

  /** Epoch fencing (DESIGN.md section 7.6): the dispatcher cancels a claimed row whose epoch the occurrence has passed,
    * without a vendor call.
    */
  def cancel(id: UUID): Unit

  /** Delivery evidence for the missed/unknown decision (DESIGN.md section 7.3, ADR-012): whether any outbox row for the
    * occurrence has `sent_at` set.
    */
  def deliveredFor(occurrenceId: UUID): Boolean

  /** Epoch fencing (DESIGN.md sections 7.3/7.4): cancels the occurrence's queued rows below `epoch` — a catch-up or
    * edit decision replaces them with fresh `send_key`s. Returns the number of rows cancelled.
    */
  def cancelOlderQueued(occurrenceId: UUID, epoch: Int): Int

  /** Cancels the row of `sendKey` while it has not left the queue (`queued` or `failed_retry`): a replaced prompt is
    * never delivered late (ADR-023). False when the row was claimed, sent or never queued.
    */
  def cancelQueued(sendKey: String): Boolean

  /** The `send_key`s that start with `prefix` of the account's rows due at or after `since` (`next_attempt_at`, on the
    * application's clock), newest first: the earlier consent cards of a purpose, which a new one replaces (finding 11
    * of the review of 2026-11-27).
    */
  def recentSendKeys(accountId: UUID, prefix: String, since: Instant): List[String]

  /** Whether the row of `sendKey` is being sent now (`sending`): claimed, too late to cancel, and without its handle
    * yet. A double that never claims rows keeps this default.
    */
  def sendInFlight(sendKey: String): Boolean = false

/** A `rendered_messages` row as the mediator's resolution rules need it (DESIGN.md section 4.6 step 5): the
  * `choice_map` plus whether finalize already removed the controls.
  */
final case class RenderedChoiceMap(
    handle: MessageHandle,
    revision: Int,
    choiceMap: List[ChoiceMapEntry],
    controlsRemoved: Boolean
)

/** Records rendered handles with their `choice_map` so controls stay resolvable after a crash (DESIGN.md section 9,
  * ADR-009: the post-resolution finalize op edits every recorded handle).
  */
trait RenderedMessageRepository:
  /** Insert; false when this (vendor, chat, message) is already recorded. */
  def record(
      handle: MessageHandle,
      accountId: Option[UUID],
      kind: String,
      subjectType: Option[String],
      subjectId: Option[UUID],
      epoch: Option[Int],
      choiceMap: List[ChoiceMapEntry],
      now: Instant
  ): Boolean

  /** An edit that carries a new `choice_map` supersedes the recorded one (M1.10: the post-Taken finalize keeps
    * [Undo][Correct], which must stay resolvable on the numbered tiers); an edit with an empty map leaves the record
    * untouched, so a late tap still resolves to its token and the FSM answers the semantic no-op ("Already recorded",
    * DESIGN.md section 4.3).
    */
  def recordEdit(handle: MessageHandle, choiceMap: List[ChoiceMapEntry], now: Instant): Unit

  /** Every handle recorded for one subject (DESIGN.md section 7.6: the post-resolution finalize op is enqueued for
    * every recorded handle of the occurrence, ROADMAP M1.8).
    */
  def handlesForSubject(subjectType: String, subjectId: UUID): List[MessageHandle]

  /** Forgets that `handle` shows its subject: a card that is being deleted is no target of a later finalize (BOT_UX
    * section 9.5 rows 2 and 4). A double without subjects keeps this default.
    */
  def detachFromSubject(handle: MessageHandle): Unit = ()

  /** Quoted-reply numbers resolve through the target's `choice_map` unconditionally (DESIGN.md section 4.6 step 5).
    */
  def choiceMapFor(handle: MessageHandle): Option[RenderedChoiceMap]

  /** Bare digits and hotkeys resolve against the latest pending prompt of the chat only: the newest message with a
    * `choice_map` whose controls were not removed. Messages that share `sent_at` order by id length, then by the id, so
    * a growing vendor id stays newer.
    */
  def latestPendingPrompt(vendor: String, chatId: String): Option[RenderedChoiceMap]
