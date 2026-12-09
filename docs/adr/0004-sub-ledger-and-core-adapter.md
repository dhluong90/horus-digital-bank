# ADR-0004: Ledger as sub-ledger beside the core, one core adapter per core family

- Status: Proposed; amended and under review by [ADR-0008](0008-channel-stops-at-payment-hub.md) (D-076, D-077, 8 Dec 2026). Rail clearing, settlement, GL batches and the three reconciliation matches leave the digital bank; whether the Ledger keeps holds at all is ADR-0008 Q1 (proposed: drop the sub-ledger, keep a thin register in `payments`, park this design for model F).
- Date: 2026-11-26
- Deciders: product owner (decides), architecture (proposes)
- Scope: the Ledger product, `services/reconciliation`, `adapters/core-*`, `libs/adapter-sdk`

## Context
The product owner's direction of 26 Nov 2026 sets the scope. HORUS does not build a core bank. A sub-ledger sits beside the core's general ledger and syncs to it, and different cores are supported through adapters. Instant rails run 24x7, but cores have close-of-business windows and their own hold semantics. Other channels (branch, cards, batch) spend the same customer balance as the digital layer.

[payments-singapore.md](../architecture/payments-singapore.md) section 5 defines two operating models: model E (an existing bank, where the core owns balances and holds) and model F (a fintech on a partner bank, where the HORUS Ledger owns customer balances). It also sets a minimum core adapter capability set of twelve operations and the three reconciliation matches. Architecture detail is in the [architecture overview](../architecture/overview.md) section 4.

## Decision
The core is the book of record for customer accounts and the statutory GL. The HORUS Ledger is the sub-ledger of record for the digital layer: payment-level legs, rail clearing, suspense, fees and FX, each mapped to a core GL code, plus a mirror of every earmark. Model E or F is a per-tenant Ledger setting.

The core is reached only through a `CorePort` behind the Ledger, never from the Process layer. The port has twelve capabilities: `getAccount`, `getAvailableBalance`, `placeHold`, `amendHold`, `releaseHold`, `postTransfer`, `reversePosting`, `queryPosting`, `getBusinessDate` with the calendar, `availability`, `postGlBatch`, and a posting feed or statement extract with account events. `getCustomer` is optional. Each core family gets one anti-corruption adapter: for example core families A, B and C, and a mock core with a close-of-business mode. Every adapter passes the same contract tests and declares capability flags.

In model E, customer legs sync per transaction (the hold at reserve, the post at capture), GL legs sync by micro-batch per FAST cycle, and end-of-day control totals follow. Stand-in during close of business is bounded by a per-tenant limit with a default of zero. A `reconciliation` service matches the sub-ledger against the core, the rails and the central bank statement.

## Options considered
1. **Sub-ledger beside the core, port behind the Ledger, one ACL per core family, mixed sync (chosen).** The payment process is unchanged on any core and in either model; only the adapter, its flags and the GL mapping change, and a second mock-core profile proves it. Customer balances stay correct for other channels, and GL netting cuts core calls at peak. Costs: the Ledger takes on core-sync state and stand-in logic, and every adapter needs a contract test suite and a simulator.
2. **The process calls the core adapter directly.** One hop fewer on reserve and post. But the process learns which model and core capabilities apply, so a core change becomes a process change, and the Ledger's mirror can drift from the core.
3. **The HORUS Ledger as the ledger of record for customer balances in every deployment.** It is native 24x7 with no stand-in, but an existing bank rejects it, because other channels spend the same balance and the statutory GL stays in the core. This is valid only as model F.
4. **No sub-ledger: post everything straight to the core.** Fewer components, but there is no 24x7 path through close of business, no payment-level detail for rail reconciliation, and nowhere to hold suspense when the core rejects after the rail accepted.
5. **End-of-day file sync only.** It is the cheapest integration, but an earmark held only in the sub-ledger lets other channels overspend in model E. Sync failures also surface the next morning.

## Consequences
- Easier: supporting a new core is one adapter deployable plus a mapping, with no change to the process, `payments` or rail adapters. A Singapore bank and a fintech on a partner bank run the same payment process. Zero-tolerance reconciliation has the detail it needs.
- Harder:
  - At high volume in model E every payment adds a core hold and a core post, which can exceed a core's online capacity [ASSUMPTION]. Measure this per core before any production commitment.
  - Stand-in creates credit exposure that the bank must own; the default is zero.
  - Each adapter's semantics for holds and posting idempotency differ, which is why capability flags and `queryPosting` exist.
  - The Ledger design is scoped as a sub-ledger: core sync state per journal, the GL mapping table, operating model, shadow available balance and the stand-in limit.
- Obligations if accepted:
  - Architecture defines `CorePort` in `libs/adapter-sdk` and the Ledger's sub-ledger design.
  - The backend engineer builds `adapters/core-mock` with COB mode and the contract test kit.
  - The product owner decides D-038 (the MVP sync pattern) and D-039 (simulator ownership).
  - The first real adapter is built for the first partner bank's core, once one exists (D-013).
