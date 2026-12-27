# Payments guide

For bank teams who configure, demo or integrate the HORUS Digital Bank payments. A Singapore retail customer pays, tracks and protects payments in the app, and schedules bills and payments to an account. An operator repairs and traces every one of them. The bank's payment hub executes and settles; HORUS does not.

Every payment, whatever its type, runs through one process, one API (Payment Order v2) and one data object. The payment type is a code from the bank profile (`profiles/bank-a/profile.yaml`), so a new type is configuration (see [add a payment type](../../how-to/add-a-payment-type.md)).

## Pages

| Page | What it covers | Milestone |
|---|---|---|
| [Pay anyone](pay-anyone.md) | Account, PayNow, SGQR, payees, own PayNow ID | M1 |
| [Controls](controls.md) | Limits, step-up, scam protection, kill switch, Money Lock | M2 |
| [Bills, pay later and direct debit](bills-and-pay-later.md) | Billers, scheduled and repeating bills and payments to an account, GIRO with eDDA | M3 |
| [Status and after payment](status-and-after-payment.md) | Pending words, recall, returns, alerts, receipts, activity | M4 |
| [Operations](operations.md) | Repair queue, trace, evidence, match with the hub | M5 |
| [Overseas](overseas.md) | Firm FX quote, PayNow cross-border, SWIFT, tracking | M6 |
| [Add a payment type](../../how-to/add-a-payment-type.md) | A new PayNow type with no code | M7 |

Release notes: [payments M1 to M7](../../release-notes/payments-m1-m7.md).

## How the parts fit

```mermaid
flowchart LR
  subgraph Public_Zone ["Public Zone"]
    App["Customer app (PWA)"]:::client
    BO["Back office web"]:::client
  end
  subgraph DMZ_Zone ["Banking DMZ"]
    Edge["Edge gateway :8080"]:::host
  end
  subgraph Internal_Zone ["Internal Trusted Zone"]
    BFF["payments-bff :8085"]:::host
    Proc["payment-process :8081<br/>Process and Rule Engine"]:::engine
    Pay["payments :8082<br/>order, limits, audit"]:::host
    Iam["iam :8087<br/>step-up"]:::host
    DB[("PostgreSQL")]:::db
    Aud["Audit, outbox events"]:::obs
  end
  subgraph Core_External ["Core and External"]
    Hub["payment-hub-acl :8092<br/>payment hub"]:::external
    Core["core-acl :8091<br/>core banking"]:::external
  end
  App -- "1. HTTPS, session cookie" --> Edge
  Edge -- "2. route" --> BFF
  BFF -- "3. exchanged token" --> Proc
  Proc -- "4. order commands" --> Pay
  BFF -. "5. step-up" .-> Iam
  Pay -- "6. submit once" --> Hub
  Pay -- "7. balances, liens, entries" --> Core
  Pay -- "8. ACID write" --> DB
  Pay -. "events" .-> Aud
  BO -- "9. operator token" --> Pay
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  style Public_Zone fill:none,stroke:#9E9E9E,stroke-dasharray:5 5
  style DMZ_Zone fill:none,stroke:#EF6C00,stroke-dasharray:5 5
  style Internal_Zone fill:none,stroke:#1565C0,stroke-dasharray:5 5
  style Core_External fill:none,stroke:#6A1B9A,stroke-dasharray:5 5
```

The back office calls `payments` directly until `backoffice-bff` exists (D-141).

## Start the demo stack

You need JDK 25, Maven 3.9, Node 22, Docker with Compose v2, `curl` and `jq`. From a fresh clone:

```
make demo-up
```

It builds the jars and the app, writes the dev keys, starts every container and waits until each is healthy. Then check the edge:

```
curl -s localhost:8080/actuator/health
```

Expected: `{"groups":["liveness","readiness"],"status":"UP"}`. `make demo-reset` drops every volume and starts again from the seed data. The demo stack is for a laptop only.

Demo users: customer `satish` (password `Satish-demo-1`, account `100-200001-1`), operators `op-maker` and `op-checker`, and back-office users `aisha` (maker), `daniel` (checker) and `mei` (viewer). Secrets in the compose files are demo defaults.

## Demo scripts

Each script prints one PASS or FAIL line per check.

| Script | Shows | Fresh stack |
|---|---|---|
| `tools/demo-m2.sh` | 55 checks: limits, scam holds, kill switch, cooling-off | builds its own fresh stack (`down -v`) |
| `tools/demo-m3.sh` | 31 checks: bills, scheduled payments, GIRO | no, but not after `demo-m6.sh` |
| `tools/demo-m4.sh` | 17 checks: pending, recall, return, alerts | no |
| `tools/demo-m5.sh` | 25 checks: repair, trace, match; the seeded case resolves once | once per seed |
| `tools/demo-m6.sh` | Overseas rate, order, sign, tracking | yes, and run it last |

`demo-m5.sh` uses up its seeded case, and `demo-m6.sh` moves the hub's clock two days and the clock never goes back. A later `demo-m3.sh` on that stack failed two bill payments with `REJECTED PAYMENT_DECLINED` (22 Dec 2026). Run `make demo-reset` between them. A run order that works: `demo-m4`, `demo-m5`, `demo-m3`, reset, `demo-m6`.
