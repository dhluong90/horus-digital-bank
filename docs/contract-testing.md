# Contract testing (D-052)

Spring Cloud Contract 5.0.3. The provider owns the contracts, in `src/test/resources/contracts/<consumer>/` as YAML. `mvn verify` does two things with them:

- Provider side: it generates JUnit tests that call the real service (MockMvc, real PostgreSQL, fakes only for what sits below) and fail when the answer drifts from the contract.
- Consumer side: it packages WireMock stubs as `<service>-stubs.jar`. The consumer's test loads that jar with the stub runner in classpath mode and drives its real HTTP adapter against it. There is no hand-written mock of the provider.

| Edge | Provider (generated tests) | Consumer (stub tests) | Contracts |
|---|---|---|---|
| payments-bff to payment-process | `process/payment-process`, base `ContractBase`, tests `PaymentsbffTest` | `PaymentProcessContractTest` in payments-bff | `start_transfer`, `status_completed`, `status_rejected_over_limit`, `status_unknown` |
| payment-process to ledger | `services/ledger`, bases `ContractBase`, `CoreDownBase`, tests `PaymentprocessTest`, `CoredownTest` | `LedgerContractTest` in payment-process | `place_hold`, `place_hold_insufficient_funds`, `place_hold_core_unavailable`, `capture_hold` |

Left for the MVP: customer-bff to ledger (accounts and balances), payment-process to payments (order lifecycle), edge-gateway to the BFFs, ledger to core, and the event `payment.status` (payments to payments-bff over Kafka, needs a messaging verifier). Authorization headers are not part of the contracts: the producer tests send the same kind of token the caller does, and the stubs ignore it.

Run from the repository root with `mvn -B -ntp verify`. A consumer module resolves the provider's stubs jar from the reactor, so run `verify` (not `test`), or `install` the provider first when you build one module alone with `-pl`.

A contract change starts in the provider's contracts folder. If the consumer's adapter no longer matches, its stub test fails in the same build.
