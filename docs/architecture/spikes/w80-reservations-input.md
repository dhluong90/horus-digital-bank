# Spike W80: the `reservations` input of a call activity

Issue #70. Engine: `horus-Agentic-BPM` 1.0.0. Design: [section 4](../payment-process-design.md) ("The `reservations` variable"), [ADR-0007](../../adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md) D2.5.

## Question

The parent calls `pay-compensation-v1` with `reservations { limitReservationId, holdId, freezeHoldId }` taken from the persisted outputs of the stages `limit`, `reserve` and `screen`. Can a call activity input carry that, including when one stage never ran? If not, does the fallback step work?

## Test

`EngineSpikeTest`, tests `W80_*`, BPMN in `src/test/resources/spike/`. Two local stages return `limit.facts.limitReservationId = LR-7781` and `reserve.facts.holdId = H-4410`. A child process records the inputs it receives.

| Case | Parent input |
|---|---|
| 1 | one input holding the object expression `{ limitReservationId: limit.facts.limitReservationId, holdId: reserve.facts.holdId }` |
| 2 | two flat inputs, `${instance.limit.facts.limitReservationId}` and `${instance.reserve.facts.holdId}` |
| 3 | as 2, with a path to an id that was never set |
| 4 | fallback step `record` (a local step, no network) builds the map, then `reservations = ${instance.reservations}` |
| 5 | as 4, but the step takes whole stage results (`limit`, `reserve`), and `reserve` starts as an empty map because that stage never ran |

## Result

Same command as W79. Output:

```
SPIKE W80 literal: COMPLETED captured=[{reservations={ limitReservationId: limit.facts.limitReservationId, holdId: reserve.facts.holdId }}]
SPIKE W80 flat: COMPLETED captured=[{limitReservationId=LR-7781, holdId=H-4410}]
SPIKE W80 absent: StepFailedException: Step release failed (INPUT_VARIABLE_MISSING): see the engine log captured=[]
SPIKE W80 fallback: COMPLETED captured=[{reservations={holdId=H-4410, limitReservationId=LR-7781}}]
SPIKE W80 tolerant: COMPLETED captured=[{reservations={limitReservationId=LR-7781}}]
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 52.32 s -- in com.horus.bap.paymentprocess.EngineSpikeTest
[INFO] BUILD SUCCESS
```

1. An input value is either one `${instance.path}` reference or a literal string. An object expression is passed through as **text**. It does not build a map.
2. Dotted paths into stage outputs work, one id per input, with no deploy-time refusal.
3. A path whose value is missing fails the step with `INPUT_VARIABLE_MISSING`. In a call input this is the compensation call itself, so compensation fails exactly when a stage did not run or a child crashed before returning its id.
4. A map built by a local step crosses the call intact. Whole stage results are accepted as inputs, and an empty map is a present value.

## What the design should do

- Section 4, "The `reservations` variable": the input expression `{ ... }` does not work. Use the step form instead: a local step `build-reservations` (no network, no write to the case) takes the whole stage results as inputs and returns the map of the ids that exist, and the call passes `${instance.reservations}`. Case 5 shows it tolerates a stage that never ran, provided the parent sets each stage result to `{}` at start (the launcher adds three defaults).
- Section 4 and ADR-0007 D2.5: the fallback `record-reservation` through the process's own API is no longer needed to carry ids into a call. It is not removed from the safety net: release by originating key stays, because a child can crash before its result.
- Work items W80 and W61a: the `pay-compensation-v1` contract (`reservations { limitReservationId, holdId, freezeHoldId }`, any id may be absent) is unchanged.
