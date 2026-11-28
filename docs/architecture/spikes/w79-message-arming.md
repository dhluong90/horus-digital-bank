# Spike W79: does the engine keep a message that arrives before the catch is armed?

Issue #69. Engine: `horus-Agentic-BPM` 1.0.0 (the version this repository pins). Design: [section 3.4](../payment-process-design.md), [ADR-0007](../../adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md) D2.6.

## Question

When the rail answers before the process waits for the answer (the mock FAST answers inside the send step), is the message kept for later, lost, or delivered? Does the fork-then-arm pattern of section 3.4 catch it? Does the poll-loop fallback work without any message?

## Test

`process/payment-process/src/test/java/com/horus/bap/paymentprocess/EngineSpikeTest.java` (tests `W79_*`) on a real PostgreSQL, with the BPMN files in `src/test/resources/spike/`. The send step is a remote step that answers through `MessageService.correlate`, as the host's consumer does.

| Case | Process | Answer arrives |
|---|---|---|
| A | `spike-fork-wait` | before the instance exists |
| B | `spike-fork-wait` (fork: send on one branch, event-based gateway with the catch and a 2 s timer on the other) | inside the send step, right after the start |
| C | `spike-seq-wait` (send, then the event-based gateway) | inside the send step |
| D | `spike-fork-wait` | 500 ms later, from outside; and after the timer fired |
| E | `spike-poll-loop` (no message: 1 s timer, read, loop until `ACCEPTED`) | never |

## Result

Command, from the repository root:

```
mvn -o -pl process/payment-process -am package -Dtest=EngineSpikeTest -Dsurefire.failIfNoSpecifiedTests=false -DfailIfNoTests=false
```

Output (lines starting `SPIKE` are printed by the test; `Tests run` is from Maven):

```
SPIKE W79 before-start: COMPLETED variables=[mode, read, sent, paymentId]
SPIKE W79 fork+immediate: send saw {pmt-0002=DELIVERED}; instance COMPLETED variables={mode=immediate, sent={sent=true}, answer=ACCEPTED, paymentId=pmt-0002}
SPIKE W79 sequential+immediate: send saw {pmt-0003=REFUSED MESSAGE_NOT_CORRELATED}; instance COMPLETED variables={mode=immediate, read={reads=1, outcome=NOT_YET}, sent={sent=true}, paymentId=pmt-0003}
SPIKE W79 late-after-arm: MessageDelivery[outcome=DELIVERED, instanceId=..., nodeId=answered]; instance COMPLETED variables={mode=none, sent={sent=true}, answer=ACCEPTED, paymentId=pmt-0004}
SPIKE W79 after-timer: refused; instance COMPLETED variables={mode=none, read={reads=1, outcome=NOT_YET}, sent={sent=true}, paymentId=pmt-0005}
SPIKE W79 poll-loop: COMPLETED reads=2 variables={mode=store, read={reads=2, outcome=ACCEPTED}, sent={sent=true}, paymentId=pmt-0006}
[INFO] Tests run: 10, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 52.32 s -- in com.horus.bap.paymentprocess.EngineSpikeTest
[INFO] BUILD SUCCESS
```

| Case | Result |
|---|---|
| A | Refused with `MESSAGE_NOT_CORRELATED`. Nothing is stored. The process started afterwards never saw the answer and ended through its timer and the authoritative read. |
| B | `DELIVERED`. The catch was armed in the start transaction, before the send job ran. The timer path was not used. |
| C | Refused with `MESSAGE_NOT_CORRELATED`. The catch is armed only after the send step completes, so the answer is lost. Only the timer and the read ended the wait. |
| D | Delivered while the catch waited. Refused once the timer had fired and the instance had moved on. |
| E | Found on the second read, no message involved. |

So: **the engine does not buffer.** A message with no waiting catch is refused and forgotten (the `MessageService` contract says the same). The fork-then-arm pattern works on 1.0.0, so the fallback poll loop is not needed for the three subprocesses. It stays a verified second line (case E).

## What the design should do

- Section 3.4, "Waiting for a message": replace the `[VERIFY, spike W79]` text with this result (done in this change).
- Section 3.4, item 1 (arm first) stands. Add the rule that a send step and its catch must never be in sequence: case C loses the answer.
- Section 3.4, item 4 (consumer retry) is now required, not a precaution: a message that finds no catch is refused, so the consumer must retry the refusal 3 times over 5 s before it drops the message. Case A and the late answer of case D are the cases it covers.
- The last paragraph of 3.4 (W79 tests the three arrival orders) now records the result. No change to W31, W44 or W49 beyond using the fork pattern.
