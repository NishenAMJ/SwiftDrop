# Production readiness status

Last updated: 2026-12-01.

**SwiftDrop is not yet verified as production ready.** CI passing shows the code compiles and the
automated tests pass. It does not show that the services work together on a real broker, database,
mail server and domain. Each item below says which of those two it has reached.

Status words used here:

- **Implemented**: code and automated tests are written.
- **CI verified**: the tests ran and passed in CI.
- **Runtime verified**: someone ran the manual checks below against a running stack and recorded the result.

## Release scope

- Payment is **Cash on Delivery (COD) only**. Online payment is switched off in the frontend
  (`ONLINE_PAYMENTS_ENABLED = false`) and the backend (`PAYMENT_ONLINE_ENABLED=false`). There are no
  PayHere credentials in this release.
- **No SMS** is sent. The notification service has only a mock SMS sender. Customers get email and the tracking page.
- **Refunds are not automatic.** Only bookings paid online before this release could need one. The
  payment team handles them manually from the dispatcher payments page.

## Status by area

| # | Area | Implemented | CI verified | Runtime verified |
|---|---|---|---|---|
| 1 | Identity outbox publishing reliably | Yes | Yes | **No** |
| 2 | AI chat: sign-in required, length/rate/concurrency limits | Yes | **Not yet** | **No** |
| 3 | Notification email tracking links open the right parcel | Yes | **Not yet** | **No** |
| 4 | AI and UI text match COD-only operation | Yes | **Not yet** | **No** |
| 5 | COD collection and cancellation events (contracts, duplicates, retry) | Yes | **Not yet** | **No** |

"Not yet" means the change exists in the working tree but its tests have not been run.

### 1. Identity outbox

Identity events are published through a transactional outbox with broker confirms. CI passed. Still
to check at runtime: events reach RabbitMQ after a broker restart.

### 2. AI chat (`POST /api/v1/ai/chat`, API gateway)

Implemented:

- A valid access token is required. The message is sent in a JSON body, not the URL.
- Maximum message length, a per-user sliding-window rate limit, a per-user concurrency limit and an
  instance-wide concurrency limit. All are configurable with `AI_CHAT_*` variables.
- Clear `400` / `429` + `Retry-After` / `503` responses with a `code` field.
- Limits are keyed on the JWT `sub` claim. `X-User-Id`, `X-Forwarded-For` and similar headers are ignored.

Known limitation: limits are held in memory **per gateway instance**. With N instances a user gets
up to N times the limit, and counters reset on restart. Today's compose files run one gateway. See
`services/api-gateway/README.md`.

### 3. Tracking links

Implemented: the Angular route `/tracking/:trackingNumber` loads that parcel. Notification emails link
to `<TRACKING_BASE_URL>/<tracking number>`, with the number path-encoded. The default base is now
`http://localhost:4200/tracking`; it was `/track`, which matched no Angular route.
`compose.production.yaml` already used `https://${APP_DOMAIN}/tracking`.

Action for anyone with a local `.env`: change `TRACKING_BASE_URL` from `.../track` to `.../tracking`.

### 4. COD-only guidance

Implemented:

- The AI system prompt states COD only, no automatic refunds and no SMS.
- Fallback answers about payment, refunds, SMS and cancellation give the same message.
- The cancellation screen no longer promises that a refund goes back to the card automatically.
- The booking form already hides online payment when it is disabled.

### 5. COD and cancellation events

How it works today:

- **Booking → dispatch → delivery:** Delivery Operations records status changes in its outbox.
  Parcel & Pricing applies them through an inbox, so a duplicate is applied once. It ignores delivery
  updates for a cancelled booking.
- **COD collection:** when a courier completes a COD delivery, Delivery writes `delivery.cod-collected`
  (merchant orders) or `customer-cod.collected` (direct customer bookings). Payment checks each event
  against Parcel & Pricing (`PAYMENT_COD_VERIFICATION_MODE=parcel`) before writing a ledger entry or a
  receipt. A customer receipt emits `payment.customer-cod-collected`, which Parcel uses to mark the booking paid.
- **Cancellation:** Parcel allows it only while the booking is `BOOKED`, and publishes `parcel.cancelled`.
  Delivery ends any open assignment. Payment records the cancellation in an inbox: a COD booking
  completes with nothing to refund; an online booking needs a manual refund decision.
- **Duplicates:** consumers dedupe by `eventId` and by booking. An identical replay is acknowledged.
  A conflicting one goes to the dead-letter queue.

Gaps fixed in this change:

| Gap | Fix |
|---|---|
| Delivery's outbox marked events as published even when no queue was bound, so they were dropped | Delivery publishes with mandatory routing (`publisher-returns: true`). Every returned event, including COD and delivery status events, stays unpublished and is retried with backoff until a queue is bound. The extension to all event types still awaits test execution. |
| Payment's merchant COD check accepted cash for a **cancelled** booking (the customer check already refused it) | `ParcelCodAmountVerifier.verify` rejects `status=CANCELLED`. |
| Two deliveries of the same COD event at once could hit a unique-key error, and the loser was dead-lettered | That case is now requeued. The retry takes the replay path, which acks an identical copy and dead-letters a conflicting one. |
| A temporary failure (database or Parcel down, or verification mode `pending`) requeued immediately in a tight loop | Payment's COD, customer-COD and cancellation listeners pause `PAYMENT_CONSUMER_RETRY_DELAY_MS` (default 5000) before requeueing. Messages are never dead-lettered for a temporary failure. |
| No example of `customer-cod.collected` | Added `contracts/examples/delivery-operations/customer-cod.collected.json`. |
| No check that producer output, schemas and consumer parsing agree | Contract tests in Delivery (`CodEventContractTest`) and Payment (`CodEventContractTest`) read the real files in `contracts/`. |

**Consumer settings are unchanged.** `PAYMENT_COD_CONSUMER_ENABLED` and
`PAYMENT_CANCELLATION_CONSUMER_ENABLED` default to `false` in `compose.yaml`. Enable them only after
the runtime checklist below passes. Note that `.env.production.example` already lists
`PAYMENT_COD_CONSUMER_ENABLED=true` with `PAYMENT_COD_VERIFICATION_MODE=parcel`; its comment says
to enable this only after the staging verification. That value was not changed here.

Still awaiting runtime verification:

- An end-to-end COD delivery on a real RabbitMQ and PostgreSQL: delivered, then ledger entry or receipt, then booking marked paid.
- Events published before Payment ever started are retained and processed once it starts.
- A cancellation crossing an assignment (courier assigned at the same moment).
- **Edge case, no automatic handling:** a booking cancelled after the courier has already collected
  cash. The COD event is dead-lettered as "booking was cancelled" and needs a manual decision from
  the payment team. Check the dead-letter queues.

## Commands to run (none have been run for steps 2–5)

PowerShell, from the repository root:

```powershell
cd services\api-gateway;                 .\mvnw.cmd verify; cd ..\..
cd services\notification-webhook-service; .\mvnw.cmd verify; cd ..\..
cd services\delivery-operations-service;  .\mvnw.cmd verify; cd ..\..
cd services\payment-settlement-service;   .\mvnw.cmd verify; cd ..\..
cd services\parcel-pricing-service;       .\mvnw.cmd verify; cd ..\..
cd frontend; npm test -- --watch=false; npx ng build; cd ..
```

Targeted runs:

```powershell
cd services\api-gateway; .\mvnw.cmd test "-Dtest=AiChat*"
cd services\notification-webhook-service; .\mvnw.cmd test "-Dtest=EmailTemplatesTest"
cd services\delivery-operations-service; .\mvnw.cmd test "-Dtest=OutboxPublisherTest,CodEventContractTest"
cd services\payment-settlement-service; .\mvnw.cmd test "-Dtest=CodListenersTest,ParcelCodAmountVerifierTest,CodEventContractTest,CancellationListenerTest"
```

Payment's broker-backed integration test runs only with `PAYMENT_TEST_RABBIT=true` and a reachable RabbitMQ.

## Manual runtime checklist (local stack)

Record the date, commit and result next to each item. Do this in a local or staging environment,
never against production data.

**Setup**

- [ ] `docker compose up -d --build` with the default `.env` (COD consumers still `false`), then
      `cd frontend; npm start` for the app on `http://localhost:4200`.
- [ ] RabbitMQ UI (`http://localhost:15672`): queues `payment-settlement-service.cod`,
      `.customer-cod`, `.cancellations` and their `.dlq` queues exist.

**AI chat**

- [ ] Signed out: `POST /api/v1/ai/chat` gives 401. Signed in as a customer, the chat answers.
- [ ] 11 quick messages give a 429 with `Retry-After`. Adding `X-User-Id: other` does not reset it.
- [ ] Asking "How can I pay?", "refund?" and "SMS?" gives COD-only answers that mention no SMS and no automatic refund.

**Tracking link**

- [ ] Book a parcel. In Mailpit (`http://localhost:8025`) the email link is `http://localhost:4200/tracking/SWD-…`.
- [ ] Opening the link shows that parcel's timeline without typing the number.
- [ ] `/tracking/reports` still opens the dispatcher reports (signed in as a dispatcher).

**COD, consumers still disabled**

- [ ] Complete a COD delivery as a courier. The message waits in `payment-settlement-service.cod`
      (merchant) or `.customer-cod` (customer); nothing is lost.
- [ ] Stop Payment, complete another COD delivery: Delivery's outbox row stays unpublished and retries
      if no queue exists (check `delivery_operations.outbox_events.attempts`). It publishes once Payment is up.

**COD, consumers enabled (staging only)**

Set `PAYMENT_COD_CONSUMER_ENABLED=true`, `PAYMENT_COD_VERIFICATION_MODE=parcel` and the same
`PARCEL_INTERNAL_API_KEY` on Parcel and Payment.

- [ ] The waiting messages are consumed. One ledger entry (merchant) or one receipt (customer) per booking.
- [ ] Customer booking now shows payment status paid.
- [ ] Republish the same message from the RabbitMQ UI: no second ledger entry or receipt.
- [ ] Stop Parcel & Pricing, deliver another COD parcel: Payment logs a retry about every 5 s (not a
      flood). After Parcel restarts the event is recorded once.
- [ ] A COD event for a cancelled booking ends up in `payment-settlement-service.cod.dlq` or `.customer-cod.dlq`.

**Cancellation**

- [ ] Cancel a `BOOKED` COD booking: the tracking page shows Cancelled, it cannot be assigned, and
      the customer is told nothing was charged.
- [ ] With `PAYMENT_CANCELLATION_CONSUMER_ENABLED=true`: the cancellation inbox row is `COMPLETED` with no refund.
- [ ] Try to cancel an `ASSIGNED` booking: refused.

**Sign-off**

- [ ] All dead-letter queues empty, or each message explained.
- [ ] Only after every item passes: decide whether to enable the consumers in production, and record that decision here.
