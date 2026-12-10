# API contracts

Every service owns its contracts inside its own folder, so the folder can become its own repository later. This folder holds only what all contracts share: the lint ruleset and the contract gate. The rules themselves are in [docs/architecture/api-design-principles.md](../docs/architecture/api-design-principles.md) (AP-01 to AP-25, CT-01 to CT-09).

## Where each contract lives

| Service | Layer | OpenAPI 3.1 | AsyncAPI 3.0 (topic) | Stage |
|---|---|---|---|---|
| `edge-gateway` | Edge | none: routes only, no API of its own | none | POC |
| `customer-bff` | Experience | `experience/customer-bff/api/openapi.yaml` | none (consumes `payments.events.v1` for the Home projection) | POC |
| `payments-bff` | Experience | `experience/payments-bff/api/openapi.yaml` | none (consumes `payments.events.v1` for status push) | POC |
| `backoffice-bff` | Experience | `experience/backoffice-bff/api/openapi.yaml` | none | MVP |
| `payment-process` | Process | `process/payment-process/api/openapi.yaml` | `process/payment-process/api/asyncapi.yaml` (`payment-process.events.v1`) | POC |
| `payments` | System | `services/payments/api/openapi.yaml` | `services/payments/api/asyncapi.yaml` (`payments.events.v1`) | POC |
| `ledger` | System | `services/ledger/api/openapi.yaml` | `services/ledger/api/asyncapi.yaml` (`ledger.events.v1`) | POC |
| `iam` | System | `services/iam/api/openapi.yaml` | `services/iam/api/asyncapi.yaml` (`iam.events.v1`) | MVP |
| `customer` | System | `services/customer/api/openapi.yaml` | `services/customer/api/asyncapi.yaml` (`customer.events.v1`) | MVP |
| `rail-fast` | System, adapter | implements `libs/adapter-sdk/api/rail-adapter.yaml` | `adapters/rail-fast/api/asyncapi.yaml` (`rail-fast.events.v1`) | MVP |
| Core adapter API (mock core now, `core-<family>` later) | System, adapter | `libs/adapter-sdk/api/core-adapter.yaml` | none | POC |

The engine APIs that `payment-process` embeds (`/api/bpm/rules/v1`, cockpit) are owned by the engines and versioned with the engine packages; they are not copied here.

Each contract is written in the pull request that builds the first operation of its service. A contract is one self-contained file: no `$ref` to another file, so it can be diffed against `main` and moved with its service.

## Shapes every contract repeats

Copy these exactly; the Java side is `common-money` and `common-web` in `libs/horus-commons`.

```yaml
components:
  parameters:
    IdempotencyKey:
      name: Idempotency-Key
      in: header
      required: true
      description: One key per user intent or engine job (AP-08).
      schema: { type: string, minLength: 1, maxLength: 64 }
    IfMatch:
      name: If-Match
      in: header
      required: true
      description: ETag of the version being changed (AP-09).
      schema: { type: string }
    CorrelationId:
      name: X-Correlation-Id
      in: header
      required: false
      description: Set by the edge, passed unchanged (AP-15).
      schema: { type: string }
  schemas:
    Money:
      type: object
      required: [currency, amountMinor]
      properties:
        currency: { type: string, pattern: '^[A-Z]{3}$', description: ISO 4217 alphabetic code }
        amountMinor:
          type: integer
          format: int64
          minimum: -9007199254740991
          maximum: 9007199254740991
          description: Amount in the currency's minor units; 20000 is SGD 200.00 (AP-12)
    Problem:
      type: object
      required: [type, title, status, code, correlationId]
      properties:
        type: { type: string, format: uri }
        title: { type: string }
        status: { type: integer, format: int32 }
        code: { type: string, pattern: '^[A-Z][A-Z0-9_]*$' }
        detail: { type: string }
        instance: { type: string }
        correlationId: { type: string }
        violations:
          type: array
          items:
            type: object
            required: [field, code]
            properties:
              field: { type: string }
              code: { type: string }
              message: { type: string }
```

## Checks

| Check | Command | When |
|---|---|---|
| Lint (CT-01) and breaking changes (CT-02, CT-07) | `api/check-contracts.sh origin/main` | Per pull request that touches a contract (`.github/workflows/contracts.yml`) |
| Lint one file while writing it | `npx -y @stoplight/spectral-cli@6.15.0 lint --ruleset api/.spectral.yaml <file>` | Locally |
| Provider verification and consumer contracts (CT-03 to CT-06) | `mvn -B -ntp verify` | Per pull request, in the Java build |

`api/check-contracts.sh` needs Node 22 and oasdiff 1.41 on the `PATH`. An `oasdiff-err-ignore.txt` next to a contract lists one-time, per-operation exceptions to the breaking-change check, each approved by the program architect with a reason in its pull request; a chore issue deletes it once the change is on `main`. `api/event-compat.mjs` classifies AsyncAPI changes, because the AsyncAPI CLI leaves payload changes unclassified.
