# API design principles and contract testing

_Status: accepted by the product owner, 27 Nov 2026 (D-052 to D-055, [ADR-0006](../adr/0006-api-design-and-contract-testing.md)). Applies to every service in the [service catalogue](service-catalogue.md). Builds on the layer rules T-01 to T-10 in [overview.md](overview.md) section 1.1 and on D-020, D-031, D-032, D-033 and D-040._

Each principle has an id (AP-nn), a rule, the reason, an example and how it is enforced automatically. A principle that a machine cannot check is marked "review" and is on the pull-request checklist. Spectral rule ids refer to [api/.spectral.yaml](../../api/.spectral.yaml).

## Part A: API principles

### AP-01 Contract first: one OpenAPI 3.1 and one AsyncAPI 3 document per service

- **Rule.** Every service has `api/openapi.yaml` (OpenAPI 3.1) for its HTTP API and, if it publishes events, `api/asyncapi.yaml` (AsyncAPI 3.0) for its topic, both inside its own folder (`<folder>/<service>/api/`, see [api/README.md](../../api/README.md)). The contract is written and reviewed before the controller. Server stubs and clients are generated from it; hand-written DTOs that duplicate it are not allowed. `info.version` is the service's semver.
- **Why.** Non-negotiable 2: API first. A generated client cannot drift from the contract; a hand-written one can.
- **Example.** `services/payments/api/openapi.yaml`, `services/payments/api/asyncapi.yaml`.
- **Enforced.** Spectral `horus-openapi-3-1`, `horus-info-semver`; `asyncapi validate` in the contract job; provider verification (CT-04) fails if the implementation differs from the file.

### AP-02 Resource naming and URI style

- **Rule.** Plural kebab-case nouns, `{camelCase}` path parameters, lowerCamelCase JSON properties, lowerCamelCase `operationId`, UPPER_SNAKE_CASE enum values. No CRUD verbs in paths. No trailing slash. Nest at most one level (`/payees/{payeeId}`, not `/parties/{partyId}/payees/{payeeId}/limits`).
- **Why.** One style across nine services means a client author guesses paths right, and generated code reads the same everywhere.
- **Example.** `GET /api/v1/payment-orders/{paymentId}`, `status: COMPLETED`, `requestedExecutionDate`.
- **Enforced.** Spectral `horus-path-kebab-case`, `horus-no-crud-verbs-in-path`, `horus-operation-id-camel`, `horus-property-camel`, `horus-enum-upper-snake`, `path-keys-no-trailing-slash`.

### AP-03 One path prefix per layer, and the edge exposes BFF paths only

- **Rule.** BFF paths start `/v1`, Process `/process/v1`, System domain services `/api/v1`, the bank boundary ACLs `/core/v1` (`core-acl`) and `/hub/v1` (`payment-hub-acl`), other adapters `/notify/v1`, `/screening/v1` or `/fraud/v1` (`/rail/v1` is withdrawn by ADR-0008). The edge routes `/v1/**` to BFFs by path prefix: a journey BFF owns `/v1/<journey>/**` (`payments-bff` owns `/v1/payments/**`) and the channel shell BFF owns the rest (`customer-bff`); every other prefix returns `404` (T-02). Two BFFs never own the same prefix. Who may call whom follows T-01; an adapter is called only by the one System service that owns its port (`payment-hub-acl` and `core-acl` by `payments`, D-080). A BFF that needs a core balance asks `payments`, which reads it through `core-acl` and stores nothing (`POST /api/v1/accounts/balances:query`, D-098).
- **Why.** The prefix shows the layer in every log line and lets the edge and the network policy enforce T-01 and T-02 with a pattern, not a list.
- **Example.** `POST /v1/payments` (BFF) maps to `POST /process/v1/payments` (Process).
- **Enforced.** Spectral `horus-path-layer-and-major`; an edge route test asserts `404` for `/process/**`, `/api/**`, `/rail/**`, `/core/**`, `/hub/**` and that each `/v1/<journey>/**` prefix reaches exactly one BFF; Kubernetes network policies per layer from the Helm charts; ArchUnit rule that `adapter.out.<x>` packages exist only for allowed downstreams.

### AP-04 Versioning: the major version is in the URL

- **Rule.** The major version is a path segment (`/v1`). Minor and patch changes are additive and stay in `/v1`. A breaking change creates `/v2` beside `/v1`; both run until `/v1` is sunset. No version in headers or media types.
- **Why.** The edge, logs, network policies and the PWA service worker can all see a path; few of them can see a header. The program already uses `/v1` in every path (overview section 1). Option comparison in ADR-0006.
- **Example.** `/api/v1/payment-orders` and, after a breaking change, `/api/v2/payment-orders`.
- **Enforced.** Spectral `horus-path-layer-and-major`; oasdiff (CT-02) fails a pull request that makes a breaking change inside an existing major.

### AP-05 Backward compatibility, deprecation and sunset

- **Rule.** Inside one major version only additive changes are allowed. Breaking, and therefore forbidden inside a major:
  1. removing or renaming a path, operation, parameter, property, enum value in a response, or event field;
  2. changing a type, format, or the meaning or unit of a field;
  3. making an optional request field required, or adding a required request field;
  4. narrowing validation (shorter `maxLength`, smaller `maximum`, new `pattern`);
  5. adding an enum value to a request field a client must send, or removing one from a response;
  6. changing a success status code, or the error `code` for the same condition;
  7. changing the event partition key or the topic.

  Not breaking: a new optional request field, a new response field, a new operation, a new error `code` for a new condition, a new enum value in a response. Clients must ignore unknown fields and treat unknown enum values as "other" (tolerant reader). To retire an operation, mark it `deprecated: true` with `x-sunset: YYYY-MM-DD`; the service then returns `Deprecation` and `Sunset` headers (RFC 9745, RFC 8594). Minimum notice: one minor release of every consumer, and at least 30 days once a bank runs it [ASSUMPTION].
- **Why.** Independent deployability (non-negotiable 1) depends on old clients working against a new provider.
- **Example.** Adding `feeAmount` to `TransferStatus` is fine in `/v1`; renaming `status` to `state` needs `/v2`.
- **Enforced.** oasdiff `breaking --fail-on ERR` against `main` (CT-02); `asyncapi diff` for events, classified by `api/event-compat.mjs` (CT-07); Spectral `horus-deprecated-has-sunset`; the tolerant-reader setting (`FAIL_ON_UNKNOWN_PROPERTIES` off) is a `common-web` default with a unit test.

### AP-06 Commands and queries are separate; a state transition is a `:verb`

- **Rule.** `GET` reads and never changes state. A command is `POST` on a collection (create) or `POST` on `/{id}:verb` for a state transition (`:authorise`, `:execute`, `:capture`, `:release`, `:approve`). `PUT` replaces a whole configuration resource, with `If-Match`. `PATCH` is not used in the MVP. `DELETE` removes a resource that has no money state (a payee); money state is never deleted, only transitioned. A query that would put personal data in a URL is a `POST` marked `x-horus-query: true` (AP-16).
- **Why.** Transitions named as verbs map one to one onto the state tables and the audit events. A generic `PATCH status` hides which transition happened and who is allowed to do it.
- **Example.** `POST /api/v1/holds/{holdId}:capture`, `POST /api/v1/proxy-lookups` with `x-horus-query: true`.
- **Enforced.** Spectral `horus-path-kebab-case` (only a trailing `:verb`), `horus-no-crud-verbs-in-path`; review checks each `:verb` against the state table in the service design.

### AP-07 State-changing commands are asynchronous: `202` plus a status resource

- **Rule.** Event-driven first (D-020, T-07). A command that starts a journey or calls a rail or the core returns `202 Accepted` after it is durably recorded, with `Location` pointing to a status resource and a body with the id and current status. The outcome arrives as events and as a push (server-sent events or Web Push); the client polls the status resource only as a fallback, honouring `Retry-After`. A System step that completes inside one local transaction (create order, capture hold) may answer `201` or `200` because it is not a journey. Queries and short interactive steps (login, step-up verify) are synchronous. Every synchronous hop has a timeout: 2 s BFF to Process or System, 5 s to an adapter [ASSUMPTION].
- **Why.** No thread or connection waits on a rail or the core; one response shape per command.
- **Example.** `POST /v1/payments` returns `202`, `Location: /v1/payments/pmt_01JD2X...`, body `{ "paymentId": "pmt_01JD2X...", "status": "PENDING" }`.
- **Enforced.** Spectral `horus-202-has-location`; provider verification asserts `Location` on every `202` (CT-04); ArchUnit rule from `common-archrules` that no outbound client is called inside `@Transactional` (HEX rules, ADR-0002).

### AP-08 Idempotency key on every money-moving or state-changing POST

- **Rule.** Every `POST` requires `Idempotency-Key` (a UUID or ULID, at most 64 characters), except a read-only `POST` marked `x-horus-query: true`. The app mints one key per user intent; the BFF requires and forwards it; Process uses it as the business key `(tenant, processKey, key)`; Process calls System with the engine job id as the key, so retries and compensations reuse keys (T-05). The System service is the source of truth: `(tenant_id, operation, key)` unique in its own database, written in the same transaction as the effect, together with a hash of the request body.
  - Replay with the same key and the same body hash: the original status and body, no second effect, header `Idempotency-Replayed: true`.
  - Same key, different body: `422`, code `IDEMPOTENCY_KEY_REUSE_MISMATCH`. Not retryable.
  - Same key while the first request is still running: `409`, code `IDEMPOTENCY_IN_FLIGHT`, `Retry-After: 1`.
  - Retention: at least 24 hours for channel keys, and for the life of the case plus 7 days for step keys [ASSUMPTION]; a purge job deletes older rows.
  - The edge's cache pre-check is an optimisation only; it never answers in place of the service.
- **Why.** Every financial operation is idempotent (non-negotiable 4); mobile networks retry.
- **Example.** Sending `POST /v1/payments` twice with key `k1` returns the same `202` and one order (DBK-F-003).
- **Enforced.** Spectral `horus-post-idempotency-key`; a shared idempotency test kit in `common-web` that every money service runs (same key twice, different body, concurrent duplicate) at level 2; Cucumber scenario PAY-R-021 at level 3.

### AP-09 Optimistic concurrency with ETag and If-Match

- **Rule.** Every resource that a person edits (payment controls, a payee, a biller draft, a payment-type draft) returns `ETag` with its version. `PUT` and transitions on these resources (`:submit`, `:approve`) require `If-Match`. A stale version returns `412 Precondition Failed`, code `VERSION_CONFLICT`; a missing `If-Match` returns `428`. Engine-driven step calls use the idempotency key instead, because the engine serialises them. The engines' own APIs carry the version in the body and answer `409 VERSION_CONFLICT`; services in this repository use the HTTP precondition codes because the version travels in `If-Match`.
- **Why.** Two operators approving or editing the same record must not overwrite each other silently; maker-checker depends on approving the exact version that was submitted.
- **Example.** `PUT /api/v1/payment-controls/{partyId}` with `If-Match: "7"`.
- **Enforced.** Spectral `horus-put-patch-if-match`; review for `:submit` and `:approve`; a level-2 test per editable resource for `412` and `428`.

### AP-10 Errors are RFC 9457 problem details with a catalogued code

- **Rule.** Every `4xx` and `5xx` is `application/problem+json` with `type`, `title`, `status`, `code`, `detail`, `instance`, `correlationId` and, for validation, `violations[]` (`field`, `code`, `message`). `code` is stable UPPER_SNAKE_CASE from the service's error catalogue, and the catalogue lives in the contract as `x-horus-error-codes`. A BFF passes a downstream `code` through unchanged and may rewrite `title` and `detail` for the customer (T-09). No stack traces, SQL or internal hostnames in any response. Status codes: `400` malformed, `401` no or bad token, `403` not allowed, `404` not found or not yours, `409` in-flight duplicate or state conflict, `412` and `428` concurrency, `422` business rule (for example `LIMIT_EXCEEDED`), `429` rate limit, `503` dependency down with `Retry-After`.
- **Why.** Clients branch on `code`, never on text. One shape across layers keeps the BFF a pass-through.
- **Example.**
  ```json
  {
    "type": "https://errors.horus.bank/payments/limit-exceeded",
    "title": "Daily limit reached",
    "status": 422,
    "code": "LIMIT_EXCEEDED",
    "detail": "This payment would take today's total above your daily limit.",
    "instance": "/v1/payments",
    "correlationId": "01JD2X9KQ7M8T3V5R4N6P2B1CF"
  }
  ```
  Starting catalogue, owned by the service named: `LIMIT_EXCEEDED`, `PAYMENT_BLOCKED`, `PROXY_NOT_FOUND`, `BILL_REF_INVALID`, `INSUFFICIENT_FUNDS`, `STEP_UP_REQUIRED`, `STEP_UP_EXPIRED`, `PAYMENT_TYPE_INACTIVE` (`payments`, `payment-process`); `HOLD_NOT_FOUND`, `CORE_UNAVAILABLE` (`ledger`); `IDEMPOTENCY_KEY_REUSE_MISMATCH`, `IDEMPOTENCY_IN_FLIGHT`, `VERSION_CONFLICT`, `VALIDATION_FAILED`, `RATE_LIMITED` (all services, from `common-web`).
- **Enforced.** Spectral `horus-errors-problem-json`, `horus-problem-has-code`; Swagger Request Validator validates every error response body (CT-04); a `common-web` test that no response contains `Exception` or `at com.`.

### AP-11 Cursor pagination, whitelisted filters and sorting

- **Rule.** Lists take `cursor` (opaque, base64url) and `limit` (default 20, maximum 100) and return `{ "data": [], "nextCursor": "...", "hasNext": true }`. No `offset` or `page`. Filters are named query parameters on a whitelist per operation (`status`, `fromDate`, `toDate`); sorting is `sort=-createdAt` on a whitelist, with a stable tie-breaker on id. Personal data is never a filter in a query string.
- **Why.** Offsets scan and skip rows; cursors stay fast on history tables and give stable pages while new payments arrive.
- **Example.** `GET /v1/activity?status=COMPLETED&limit=20&cursor=eyJjIjoiMjAyNi0xMS0yNlQwOToxMjo0NFoiLCJpIjoiMDFKRDJYIn0`.
- **Enforced.** Spectral `horus-no-offset-pagination`, `horus-limit-has-maximum`; review for the filter whitelist.

### AP-12 Money: currency plus integer minor units

- **Rule.** Money in JSON is always the shared `Money` schema `{ "currency": "SGD", "amountMinor": 20000 }`: ISO 4217 alphabetic code and a signed int64 in the currency's minor units (ISO 4217 exponent). JSON `number` is forbidden in every contract; rates and percentages are decimal strings (`"0.0125"`). Java uses `Money` from `common-money`. The PWA formats with BigInt arithmetic and never parses into a float. ISO 20022 decimal amounts exist only inside rail adapters (AP-23). `amountMinor` stays within `±9007199254740991`, so a JavaScript client reads it exactly.
- **Why.** Floating point cannot hold 0.10 exactly; minor units are what the acceptance criteria already use (`20000` = SGD 200.00) and what the ledger stores. Option comparison in ADR-0006.
- **Example.** `"amount": { "currency": "SGD", "amountMinor": 8540 }` is SGD 85.40.
- **Enforced.** Spectral `horus-no-json-number`, `horus-integer-has-format`; `common-money` unit tests; HEX-09 keeps `double` and `float` out of domain code.

### AP-13 Time: RFC 3339 in UTC; dates are dates

- **Rule.** Instants are `date-time` in UTC with `Z` (`2026-11-26T09:12:44Z`), named `...At`. Business dates (value date, execution date) are `date` (`2026-11-27`), named `...Date`, in the bank's business calendar, which the core owns. Durations are ISO 8601 (`PT20S`). No epoch numbers, no local times without an offset.
- **Why.** Instant rails run 24x7 across time zones; the core's business date differs from the calendar date during close of business.
- **Example.** `"createdAt": "2026-11-26T09:12:44Z"`, `"valueDate": "2026-11-27"`.
- **Enforced.** Spectral `horus-timestamps-date-time`, `horus-dates-date`; Swagger Request Validator checks formats at runtime.

### AP-14 Identifiers are opaque, type-prefixed strings

- **Rule.** Public ids are strings: a short type prefix plus a ULID (`pmt_01JD2X9KQ7M8T3V5R4N6P2B1CF` payment, `hld_` hold, `jnl_` journal, `pye_` payee, `chl_` step-up challenge). Clients must not parse them. ISO identifiers keep their ISO form: `uetr` is a UUIDv4, `endToEndId` at most 35 characters. Sequential database keys are never exposed.
- **Why.** A prefix makes a mixed-up id fail fast and readable in logs; ULIDs sort by time without leaking volumes, as sequences would.
- **Example.** `GET /v1/payments/pmt_01JD2X9KQ7M8T3V5R4N6P2B1CF`.
- **Enforced.** Spectral `horus-ids-are-strings`; a `common-web` id type with a prefix check and its unit test; provider verification checks the `pattern` on each id.

### AP-15 Correlation and trace context on every hop

- **Rule.** Every request carries W3C `traceparent` (and `tracestate` if present); the edge starts a trace if none arrives. `X-Correlation-Id` (a ULID) is set by the edge, passed unchanged by every layer, written to every log line, returned on every response and copied into every problem body and every event (`correlationid` extension). Events also carry `causationid` (the event or command that caused them). The UETR links all records of one payment (overview 3.4).
- **Why.** One search on a payment's UETR or correlation id shows every hop (DBK-F-021).
- **Example.** `traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01`.
- **Enforced.** OpenTelemetry Java agent configuration in every chart; a `common-web` filter with a test that a response without `X-Correlation-Id` fails; provider verification checks the header; review for event extensions.

### AP-16 Security: OAuth 2.0 and OIDC through Keycloak, scopes per operation, mTLS inside, no personal data in URLs

- **Rule.** The channel authenticates with OIDC authorization code and PKCE; the BFF keeps tokens server-side and gives the browser a secure, HTTP-only, same-site cookie. The edge validates the token against cached JWKS. The BFF exchanges it per audience (RFC 8693, D-021). Every service validates the token again and checks a scope per operation, declared in the contract (`payments:write`, `payments:read`, `payees:write`, `config:approve`). Each BFF has its own audience and scope set and requests only those in the exchange: `customer-bff` holds `accounts:read`, `activity:read`, `payees:read`, `payees:write`; `payments-bff` holds `payments:read`, `payments:write`, `payment-controls:write`. No money scope reaches `customer-bff`. Maker-checker scopes are separate (`config:submit`, `config:approve`), and the service also checks that the checker is not the maker. Service to service inside the cluster uses mTLS. No personal data (phone number, NRIC or FIN, name, account number, e-mail) in a path or query string, because URLs end up in logs; such lookups are `POST` with an `x-horus-query` body. Step-up for a payment is a one-time iam token bound to the stored order (amount, payee, accounts); `payments` spends it once at iam with its own service token when it signs the order, and fails closed when iam is down (D-026, ADR-0010, #381).
- **Why.** Defence in depth: System never trusts filtering done above it (T-03). URLs are logged by proxies the bank does not control.
- **Example.** `security: [{ oidc: [payments:write] }]` on `POST /process/v1/payments`.
- **Enforced.** Spectral `horus-security-schemes-defined`, `horus-operation-security`, `horus-no-pii-in-url`; a level-2 test per operation that a token without the scope gets `403` (generated from the contract's `security` blocks); network policy and mesh mTLS in the charts.

### AP-17 Tenancy from the token only

- **Rule.** The tenant comes from the validated token in every layer (T-04). No `tenantId` in a path, query, header or request body. Responses may show it; requests never set it. Every table key and index starts with `tenant_id`.
- **Why.** A tenant in the request is a tenant an attacker can change.
- **Example.** None in any contract: that is the rule.
- **Enforced.** Spectral `horus-no-tenant-parameter`, `horus-no-tenant-in-body`; HEX-07 (no tenant from a web DTO); a level-2 cross-tenant test per resource that expects `404`.

### AP-18 Rate limits

- **Rule.** The edge limits per user and per device on each BFF route prefix separately, so a burst on `/v1/payments/**` cannot starve sign-in or Home (for example 10 payment commands a minute and 60 queries a minute per user [ASSUMPTION], set as Helm values) and answers `429` with `Retry-After` and `RateLimit-Policy` and `RateLimit` headers (IETF draft). PayNow proxy lookups have their own lower limit to stop directory harvesting. Internal services do not rate-limit each other; they rely on bulkheads and timeouts.
- **Why.** Protects the core and the directory from scripted abuse; one owner of the limit avoids double counting.
- **Example.** `429`, `Retry-After: 30`, `RateLimit-Policy: 10;w=60`.
- **Enforced.** Edge route configuration test; `429` documented in every BFF contract (Spectral `horus-errors-problem-json` checks its body); a Cucumber scenario for the proxy-lookup limit.

### AP-19 BFF rules: one channel shell, one BFF per isolated journey

- **Rule.** A BFF shapes data for one channel: it aggregates and trims, maps simple channel forms to the Process command (D-040), and holds short-lived state in Redis with a TTL. It has no business rule, no database, no retry (T-08) and no call to an adapter. It passes downstream error codes through (AP-10). A channel has one shell BFF (`<channel>-bff`) and may have journey BFFs (`<journey>-bff`) split by the criteria in ADR-0005 (D-049):
  1. **Routing.** A journey BFF owns `/v1/<journey>/**` at the edge; the shell owns the rest and serves the bundle.
  2. **No BFF-to-BFF call.** Ever. Cross-journey data on a shell page comes from a projection the shell builds from System events (Home shows recent payments from `payments.events.v1`), or from a System query.
  3. **One session.** The shell is the only writer of the session in Redis; journey BFFs read it through a read-only ACL and validate the token in it on every request. Journey step state (for example payment step-up) is written and read only by its journey BFF.
  4. **Own bulkheads.** Own deployment and autoscaling, own edge route and rate limit, own client pools and circuit breakers per downstream, own Kafka consumer group.
  5. **Own scopes and contract.** Each BFF has its own audience, scope set (AP-16) and `api/openapi.yaml`; the PWA generates one client per BFF.
- **Why.** The money journey gets its own failure and security boundary: a payment peak or a bug in a payment screen cannot take down sign-in or Home, and no money scope reaches the shell. Projections instead of BFF calls keep BFFs independently deployable.
- **Example.** `POST /v1/payments { paymentType, sourceAccountId, payeeId | proxy, amount, reference }` at `payments-bff` becomes the ISO-shaped `POST /process/v1/payments`; `GET /v1/home` at `customer-bff` combines `ledger` balances with its Redis projection of recent payments.
- **Enforced.** ArchUnit: no `adapter.out.persistence` package and no `JdbcClient` in a BFF, and no `adapter.out` package that targets another BFF; edge route test (AP-03); Redis ACL users per BFF in the Helm values with a startup check that a journey BFF cannot write `sess:*`; review for rules hidden in mappers.

### AP-20 Events: CloudEvents envelope, names and keys

- **Rule.** Every event is a CloudEvents 1.0 message in structured JSON mode with `specversion`, `id` (ULID), `source` (`/horus/dbk/<service>`), `type` (`<service>.<aggregate>.<event>.v<major>`, past tense, for example `payments.order.completed.v1`), `subject` (the aggregate id), `time` (UTC), `datacontenttype`, `dataschema` (registry URI) and extensions `tenantid`, `correlationid`, `causationid` and, for payments, `uetr`. One topic per producer, `<service>.events.v1` (D-031). The Kafka key is `tenantId:aggregateId`, so one aggregate's events stay in order. Payload money and time follow AP-12 and AP-13; no personal data beyond what a consumer needs (ids, masked names). An event says what happened; it never commands.
- **Why.** One envelope lets one consumer library handle tracing, tenancy and deduplication for every topic.
- **Example.** `type: payments.order.completed.v1`, `subject: pmt_01JD2X...`, key `bank-a:pmt_01JD2X...`.
- **Enforced.** `asyncapi validate`; the `common-events` publisher sets the envelope and rejects a missing extension (unit test); Spring Cloud Contract message contracts check the payload (CT-06); schema registry check (CT-07).

### AP-21 Event delivery: outbox, at least once, idempotent consumers

- **Rule.** A producer writes the event to its outbox table in the same transaction as the state change; a relay publishes it. Delivery is at least once, so every consumer deduplicates on CloudEvents `id` in its own table, in the same transaction as its effect. Consumers tolerate unknown fields and event types. A poison message goes to `<topic>.dlq` after the configured attempts and raises an alert. No consumer reads another service's tables to fill a gap; it calls the owner's API.
- **Why.** No lost and no doubled effects without distributed transactions.
- **Example.** `customer` clears the payee's `new` flag once per `payments.order.completed.v1` id.
- **Enforced.** `common-events` outbox and inbox with a level-2 Testcontainers test (publish twice, effect once); ArchUnit: Kafka producers only in `adapter.out.kafka` and only called from the outbox relay.

### AP-22 Schema registry and compatibility

- **Rule.** From the MVP, every event payload schema is registered under subject `<topic>-<type>` in a schema registry with compatibility `FULL_TRANSITIVE` (JSON Schema, open content model): fields are only added and optional. A breaking change is a new `type` version (`...v2`) and, if the key or ordering changes, a new topic `<service>.events.v2`, published side by side until consumers move. The POC publishes plain JSON with the envelope and no registry (roadmap section 3).
- **Why.** Producers deploy before consumers; both old and new consumers must read every message.
- **Example.** Adding `feeAmount` to `payments.order.completed.v1` registers version 2 of the subject; removing `uetr` is rejected.
- **Enforced.** `asyncapi diff` classified by `api/event-compat.mjs` in the pull-request contract job (CT-07); the registry's compatibility check in the nightly stack run; producers register with `auto.register.schemas=false` in every environment except local.

### AP-23 ISO 20022 only inside rail adapters

- **Rule.** Public REST at the BFF is simple (D-040). The Process command and the `payments` to `rail-fast` command are ISO-shaped (pain.001 and pacs.008 element meanings in camelCase JSON), with no XML and no ISO codes the domain does not need. XML, scheme profiles, BIC and clearing codes and the mapping to pacs.008, pacs.002, pacs.028, pacs.004 and camt messages live only in `adapters/rail-*`.
- **Why.** A new rail or a scheme release changes one adapter; the process and the channel stay unchanged.
- **Example.** The BFF's `reference` becomes `remittanceInformation.unstructured` in the Process command and `RmtInf/Ustrd` only inside `rail-fast`.
- **Enforced.** ArchUnit: only `adapters/rail-*` may depend on an ISO 20022 message library; adapter contract tests (CT-08).

### AP-24 Adapter contracts are HORUS APIs, and simulators implement them

- **Rule.** The core adapter API (`/core/v1`, the twelve `CorePort` capabilities of ADR-0004) and the rail adapter API (`/rail/v1`) are OpenAPI contracts in `libs/adapter-sdk/api/`. Every real adapter and every mock server implements the same contract and passes the same contract test kit. A mock declares the same capability flags as a real adapter.
- **Why.** Swapping the mock core for a real one is safe only if both pass one suite (D-009).
- **Example.** `libs/adapter-sdk/mock-servers/core` serves `/core/v1/accounts/{accountId}` exactly as `libs/adapter-sdk/api/core-adapter.yaml` defines it.
- **Enforced.** CT-08: the contract test kit runs against each mock server per pull request and against each real adapter when it exists.

### AP-25 Every operation is documented for its consumer

- **Rule.** Each operation has a summary, a description, a request and a response example, every error code it can return (in `x-horus-error-codes`) and its scope. Examples use the seed data (Satish Kumar, SGD amounts in minor units).
- **Why.** The frontend builds from the contract alone, without asking the backend.
- **Example.** The `POST /v1/payments` example is Satish's SGD 200.00 transfer from Everyday to Savings.
- **Enforced.** Spectral built-in `operation-description` and `operation-tags`; review for examples.

## Part B: Contract testing

### CT pyramid

| Id | Layer | What it proves | Tool | Where it lives | Runs |
|---|---|---|---|---|---|
| CT-01 | Lint | Every contract follows AP-01 to AP-25 | Spectral 6 with `api/.spectral.yaml`; `asyncapi validate` | `api/`, each `<service>/api/` | Per pull request, only when a contract changed (path filter), under 30 s |
| CT-02 | Breaking-change check | No breaking change inside a major version (AP-05) | oasdiff `breaking --fail-on ERR` against the file on `main` | `api/check-contracts.sh` | Per pull request, with CT-01 |
| CT-03 | Generated code | Server interfaces and clients compile from the contract | OpenAPI Generator (Maven plugin, `interfaceOnly`) | each service's `pom.xml` | Per pull request, in the normal Java build |
| CT-04 | Provider verification | The running service answers exactly as its OpenAPI says, including errors and headers | Swagger Request Validator (Atlassian, Apache 2.0) with Rest Assured, filter on every call; MockMvc at level 2, the running stack at level 3 (D-032) | `src/test` of each service | Level 2 per pull request; level 3 Cucumber nightly and before a demo |
| CT-05 | Consumer-driven HTTP contracts | What each consumer actually uses still works: BFF to Process, BFF to System, Process to System, System to adapter (never BFF to BFF) | Spring Cloud Contract: contracts written by the consumer team, stored in the provider at `src/test/resources/contracts/<consumer>/`; the provider build generates its verification tests and WireMock stubs; the consumer's tests run against those stubs with Stub Runner | provider and consumer `src/test` | Per pull request, in the Maven reactor build (all services are in one repository) |
| CT-06 | Consumer-driven event contracts | Each event consumer's expectation of a payload is met by the producer | Spring Cloud Contract messaging contracts (Kafka) | producer `src/test/resources/contracts/<consumer>/` | Per pull request |
| CT-07 | Event schema compatibility | An event change is additive (AP-22) | `asyncapi diff` against `main`, classified by `api/event-compat.mjs` (the CLI leaves payload changes unclassified); schema registry compatibility check | `api/check-contracts.sh`; stack test | `diff` per pull request; registry check nightly (MVP) |
| CT-08 | Adapter contracts | Each adapter and each mock server implements the core and rail APIs (AP-24) | Contract test kit in `libs/adapter-sdk` (JUnit 5, Rest Assured, Swagger Request Validator) run against the Node mock servers; WireMock for the real core's own API inside each real adapter | `libs/adapter-sdk` | Per pull request when the adapter or mock changes; nightly for all |
| CT-09 | End-to-end acceptance | The business flow works across all services | Cucumber, Rest Assured, Swagger Request Validator, Serenity (D-032) | `tests/acceptance` | Nightly and before each demo; not per pull request |

**Consumer-driven contracts: Spring Cloud Contract over Pact.** Every consumer and provider in this repository is Java and Spring Boot, all in one Maven reactor, and D-033 already chose WireMock for CI. Spring Cloud Contract generates provider tests and WireMock stubs from the same contract, needs no broker, and handles Kafka message contracts. Pact is the stronger choice for many languages and many repositories, with a broker and `can-i-deploy`. It comes back when a consumer outside this repository arrives (a partner, another HORUS product, a native app) or when services split into their own repositories. The PWA is a TypeScript consumer of `customer-bff` and `payments-bff`; each is covered by the client generated from that BFF's contract (CT-03) and by the BFF's provider verification (CT-04). The full comparison is in ADR-0006.

### Definition of done for contracts

A pull request that adds or changes an API or event is done only when:

1. the contract file changed in the same pull request as the code (AP-01);
2. CT-01 and CT-02 pass, or the breaking change goes to a new major version with the old one still served;
3. provider verification (CT-04 level 2) covers every new operation and every error code it declares;
4. every consumer that uses the changed operation or event has a Spring Cloud Contract contract in the provider, and it passes (CT-05, CT-06);
5. an adapter or mock change passes the adapter kit (CT-08).

### Per pull request and nightly

Fast mode keeps one slim Java leg per pull request. The contract checks add one small job that runs only when a contract changed.

| Per pull request | Nightly |
|---|---|
| CT-01 lint and CT-02 breaking check (path filter on `**/api/**`; about 30 s) | CT-04 level 3 and CT-09 Cucumber with Serenity on the full stack |
| CT-03, CT-04 level 2, CT-05, CT-06 inside the existing `mvn verify` | CT-07 schema registry compatibility on the running stack |
| CT-07 `asyncapi diff` with CT-01 | CT-08 adapter kit against every mock and adapter |
| CT-08 when `libs/adapter-sdk` changed | Full Java matrix |

### CI contract gate

```mermaid
flowchart LR
  PR["Pull request"] --> CHG{"Contract file changed?"}
  CHG -- "1. no" --> JAVA
  CHG -- "2. yes" --> LINT["CT-01 Spectral and asyncapi validate"]
  LINT -- "3. errors" --> FAIL["Gate fails, author fixes"]
  LINT -- "4. clean" --> DIFF["CT-02 oasdiff and CT-07 asyncapi diff<br/>against main"]
  DIFF -- "5. breaking in same major" --> FAIL
  DIFF -- "6. additive, or new major" --> JAVA["mvn verify: CT-03 generate,<br/>CT-04 provider level 2,<br/>CT-05 and CT-06 Spring Cloud Contract"]
  JAVA -- "7. red" --> FAIL
  JAVA -- "8. green" --> REVIEW["Architecture review<br/>AP checklist"]
  REVIEW -- "9. approved" --> MERGE["Merge to main"]
  MERGE -. "10. nightly" .-> NIGHT["CT-04 level 3, CT-07 registry,<br/>CT-08 all adapters, CT-09 Cucumber"]
  NIGHT -. "11. red opens a bug" .-> FAIL
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  class PR,REVIEW client
  class LINT,DIFF,JAVA engine
  class MERGE host
  class FAIL external
  class NIGHT obs
  class CHG client
```

### Stage by stage

| Stage | Contract tests that apply |
|---|---|
| POC (2 days) | CT-01, CT-02, CT-03 and CT-04 level 2 for the six POC services; CT-05 for `payments-bff` to `payment-process`, `customer-bff` to `customer` (to `payments` for balances, D-098) and `payment-process` to `ledger`; CT-08 for the mock core. No registry, no Cucumber |
| MVP | All of CT-01 to CT-09; the schema registry joins the compose stack |

### Tools and licences

| Tool | Licence | Role |
|---|---|---|
| Spectral CLI 6.15 | Apache 2.0 | CT-01 |
| oasdiff 1.41 | Apache 2.0 | CT-02 |
| AsyncAPI CLI 6.3 | Apache 2.0 | CT-01, CT-07 |
| OpenAPI Generator | Apache 2.0 | CT-03 |
| Swagger Request Validator | Apache 2.0 | CT-04, CT-08 |
| Rest Assured | Apache 2.0 | CT-04, CT-08, CT-09 |
| Spring Cloud Contract with WireMock | Apache 2.0 | CT-05, CT-06; its release train must match Spring Boot 4.1 [VERIFY on first use] |
| Apicurio Registry | Apache 2.0 | CT-07 registry (infrastructure; D-055) |
| Cucumber, Serenity | MIT, Apache 2.0 | CT-09 |
