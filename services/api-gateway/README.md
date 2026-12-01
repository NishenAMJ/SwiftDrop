# API Gateway

Spring Cloud Gateway on port **8080**. It forwards existing SwiftDrop API paths to
their owning services without rewriting paths or request headers. Services continue
to validate tokens and enforce their own role and ownership rules.

## Payment routing and security

`/api/v1/payments` and `/api/v1/payments/**` are forwarded unchanged to the payment
service on port 8085. The gateway preserves `Authorization` and `Idempotency-Key`;
there are no payment POST retry filters. The only payment route available without a
customer JWT is `POST /api/v1/payments/callbacks/payhere`. It remains protected by
PayHere's callback signature validation in the payment service. The gateway preserves
the callback's `application/x-www-form-urlencoded` content type and body.

JWTs are validated with Identity's JWKS, issuer and audience. The Authorization
header remains on the proxied request so the destination service validates it too.
Public routes are limited to Identity login/registration/refresh/token endpoints,
OAuth login redirects, the JWKS GET, public Tracking GETs, the PayHere callback POST,
and gateway health. Other requests require a valid access token. Role and resource
ownership decisions remain in each service.

## AI chat (`POST /api/v1/ai/chat`)

The gateway answers this endpoint itself (Gemini, `GEMINI_*` settings); it is not proxied.

- **Authentication required.** Any valid access token is accepted; there is no role check.
- **Request:** `Content-Type: application/json`, body `{"message": "..."}`. The message
  is no longer read from the query string, so it does not appear in access logs.
- **Response:** `{"answer": "...", "code": "..."}`. `code` is present only on errors.

| Situation | Status | `code` |
|---|---|---|
| Missing or blank message | 400 | `MESSAGE_REQUIRED` |
| Message longer than `AI_CHAT_MAX_MESSAGE_LENGTH` after trimming | 400 | `MESSAGE_TOO_LONG` |
| No or invalid token | 401 (from Spring Security, no body) | — |
| More than `AI_CHAT_RATE_LIMIT_REQUESTS` in `AI_CHAT_RATE_LIMIT_WINDOW` | 429 + `Retry-After` | `RATE_LIMITED` |
| User already has `AI_CHAT_MAX_CONCURRENT_PER_USER` requests running | 429 | `REQUEST_IN_PROGRESS` |
| Instance already running `AI_CHAT_MAX_CONCURRENT_TOTAL` requests | 503 + `Retry-After: 5` | `ASSISTANT_BUSY` |
| `GEMINI_API_KEY` not set | 503 | `NOT_CONFIGURED` |
| Gemini rejects the key or fails permanently | 502 | `AI_UNAVAILABLE` |

Defaults: 1000 characters, 10 requests per `1m` sliding window, 1 concurrent request
per user, 8 concurrent requests per instance. Invalid values (zero, negative) stop the
gateway at startup. Rejected and invalid requests do not use up the rate limit.

Limits are keyed on the `sub` claim of the validated JWT. Headers such as `X-User-Id`,
`X-Forwarded-For` or `X-Real-IP`, and any extra body fields, are never used to pick the
key, so a client cannot move into a fresh allowance by changing them.

**Limitations with several gateway instances.** Counters live in each instance's memory:

- With N instances behind a load balancer, a user can get up to N times the rate limit
  and N concurrent requests, and total concurrency is N × `AI_CHAT_MAX_CONCURRENT_TOTAL`.
- Counters reset when an instance restarts or is redeployed.
- The limit is per account, not per person: someone with several accounts gets several
  allowances. There is no per-IP limit; add one at Caddy if needed.

For a shared limit across instances, move the counters to a shared store such as Redis
(for example Spring Cloud Gateway's Redis rate limiter, or a Redis-backed bucket) and
size the per-instance concurrency limit to the Gemini quota divided by the instance count.
The current production compose file runs one gateway instance, so the limits apply as
configured there.

If a client disconnects after the Gemini call has started, the call runs to completion
(up to the HTTP timeouts) and holds its concurrency slot until then.

## Routes

| Path | Destination |
|---|---|
| Identity auth, user, dispatcher, merchant, courier, OAuth and JWKS paths | Identity, `:8081` |
| `/api/v1/bookings/**`, `/api/v1/customer/profile/**`, `/api/pricing/**`, `/api/zones/**`, merchant order paths | Parcel & Pricing, `:8082` |
| `/api/v1/sorting-records/**`, `/api/v1/transfers/**`, `/api/v1/warehouses/**`, `/api/v1/warehouse-parcels/**`, `/api/v1/courier-categories/**`, `/api/v1/courier-profiles/**`, `/api/v1/assignments/**`, `/api/v1/delivery-issues/**` | Delivery Operations, `:8083` |
| `/api/v1/public/tracking/**`, `/api/v1/tracking/**`, `/api/v1/reports/**` | Tracking & Reporting, `:8084` |
| `/api/v1/payments` and `/api/v1/payments/**` | Payment & Settlement, `:8085` |
| `/api/v1/cod-handovers`, `/api/v1/merchant-ledger`, `/api/v1/merchant-settlements` and their subpaths | Payment & Settlement, `:8085` |
| `/api/v1/webhooks` and its subpaths | Notification & Webhook, `:8086` |

The API contracts are under `contracts/openapi`. Add routes when an owning service
publishes its API contract; do not invent or shadow service paths.

## Configuration and run

Defaults target services running on localhost. In Docker Compose, set service URIs to
container DNS names where services share the Compose network, and configure
`IDENTITY_JWKS_URI` to an Identity URL reachable from the gateway container.

`NOTIFICATION_SERVICE_URI` defaults to `http://localhost:8086` for local runs.
Compose uses `http://notification-webhook-service:8086`, overridable with
`GATEWAY_NOTIFICATION_SERVICE_URI` in the root `.env`. COD, ledger, settlement and
webhook routes require a valid access token; service-level role checks still apply.

```powershell
cd D:\Projects\EAD\SwiftDrop\services\api-gateway
mvn spring-boot:run
```

The public gateway URL is `http://localhost:8080`. Only `/actuator/health` is
exposed without authentication; other Actuator endpoints are not exposed.
