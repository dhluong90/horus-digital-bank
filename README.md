# HORUS Digital Bank

A digital banking layer for a licensed bank, decoupled from the bank's core. The bank keeps its core as the book of record. HORUS adds the channels, the payment processes and a sub-ledger beside the core, and talks to the core through an adapter.

## What it is

- **Four layers.** Edge (thin gateway), Experience (one BFF per channel, web and PWA first), Process (stateful journeys as BPMN on the HORUS Process Engine, decisions in the HORUS Rule Engine) and System (domain services, the Ledger as sub-ledger, core and rail adapters). Calls go downward only.
- **One configurable payment process.** Every payment runs the same `payment-order` process. Differences between payment types are rule sets, changed by bank staff under maker-checker with no release.
- **Singapore payments first.** The MVP covers an own-account transfer, PayNow over FAST, and bill payment, on a mock core, mock FAST, mock PayNow directory and mock biller registry. The demo bank is Harbour Bank.
- **Decoupled from the core.** The core is reached only through a port behind the Ledger. A different core means a different adapter, not a different process.

```mermaid
flowchart LR
  APP["PWA"]:::client --> E["Edge"]:::host
  E --> X["Experience<br/>BFF per channel"]:::host
  X --> P["Process<br/>payment-order, rules"]:::engine
  P --> S["System<br/>payments, Ledger"]:::host
  S --> C["Core adapter"]:::external
  C --> CORE["Bank core<br/>book of record"]:::external
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
```

## Status

Planning. The POC is next: one own-account transfer through the four layers on a mock core, at most 2 working days from the moment the design direction is picked. The design direction is pending the product owner's pick; the recommendation is B, Harbour Line. There is no code yet, so there is nothing to build or run. Run instructions will appear here with the POC.

## Documents

| Document | What it answers |
|---|---|
| [docs/roadmap.md](docs/roadmap.md) | What the POC and MVP contain, the demos, the day-based plan, the gates and the kill criteria |
| [docs/features.md](docs/features.md) | The 25 features DBK-F-001 to 025, with stage, layers, rule sets and acceptance criteria |
| [docs/business-flows.md](docs/business-flows.md) | The three payment use cases step by step, with postings, rule cards and demo seed data |
| [docs/architecture/overview.md](docs/architecture/overview.md) | Layers, call rules, the payment process, sub-ledger and core adapter, channels, stack, repository layout |
| [docs/architecture/payments-singapore.md](docs/architecture/payments-singapore.md) | Rails, regulatory notes, variation matrix, posting scheme, core adapter capabilities |
| [docs/adr/](docs/adr/) | Four architecture decision records |
| [docs/decisions.md](docs/decisions.md) | Decision log D-001 onward |
| [design/directions/README.md](design/directions/README.md) | Three visual directions for the customer app |

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## Licence

Proprietary. All rights reserved.
