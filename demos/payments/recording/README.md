# Recording kit of the payments review video

It records the acceptance run of [../SCRIPT.md](../SCRIPT.md) on the running demo stack and builds `../review.mp4` with the cards of [../cards.md](../cards.md).

## Record

Start from a clean commit. Nothing else may use the demo stack, or send commands to the edge from this machine, until the script ends: every run drops the data and starts again.

```
demos/payments/recording/run-all.sh
```

Needs what `make demo-up` needs, plus `ffmpeg` and the internet (for the typeface). It ends with the length and the size of the video. The chapter list is in `chapters.txt`.

| Run | What it records |
|---|---|
| R1 | Own accounts, another bank, a new payee, the repeat warning, PayNow |
| R2 | A shop QR, money by PayNow, a large payment, repair and trace, a bill and a bill over the bank's limit, a payment held for a call, trying again after a wait |
| R3 | "Pay Anyone" switched off and on, direct debit, the bank's limit, the customer's own limit |
| R4 | Approvals that run out, moves between own accounts (scripts only) |
| R5 | The family allowance type (script only) |
| R6 | Money Lock, then a customer whose payments are paused |
| R7 | `tools/demo-m2.sh` on its own stack, then the limits by channel |
| R8 | The hub's faults, money received, returned money |
| R9 | A rule change, bills, recall, matching |
| R10 | Scheduled payments |
| R11 | A PayNow payment that is held, let go by the bank, confirmed from Home and sent once. Then one payment abroad from quote to arrival, which runs `demo-m6.sh` and moves the clock of the hub two days |

The stacks run with the settings of `profiles/bank-a` for the checks of a payment, and `run-all.sh` stops if the running service does not have them. Every payment to someone who is not a saved payee then asks for the code, and a customer's sixth payment to a new payee within 24 hours is held for a call. That is why there are eleven short runs: none has more than five before a payment that must go through. Count again before you move a scene.

R11 needs the payee of the held payment in `PAYNOW_CHECK_SAME`, as `number|full name|masked name|bank`. Do not write the value into this repository or a log. The wait of about five minutes is cut, and a plain page says how long it was.

If a scene fails, the run stops and leaves a screenshot in `raw/real`. Fix the cause and repeat that run from its own reset, for example `run-all.sh R3`, then `run-all.sh assemble`. Do not repeat a single scene on a used stack: the bank warns about repeated payments and the balances differ. Optional scenes are skipped when they fail. All clips must come from the same product, or the assembly stops. A commit that changes only `demos/` does not count, so a fix to a scene needs only its own run again.

## Check on the first real run

`plan.mjs` marks five scenes with `check`:

- `held-then-sent` needs #716, #701, #698 and the check of PayNow payments (#717). Read the words on screen while the payment is held.
- `type-switch` needs #652. Satish starts his payment before the stop, because after it the Pay page no longer offers the type.
- `overseas` keeps the tracking page open while `demo-m6.sh` moves the clock. The page reads the steps again when the customer comes back to it, and the kit sends that signal of the browser.
- `bill-cap` shows the refusal of a bill over the bank's limit.
- `try-again` uses up the ten commands of the minute with requests that book nothing, then shows the refusal and the countdown of the edge.

## What is real in the picture

- Every scene of the app and the back office is the running product at 1440x900. The caption is on a strip of 100 pixels below it, so the video is 1440x1000.
- The pointer is drawn by the kit at the place of the real mouse events. Waits, sign-ins and page loads are cut.
- The painted sky of the customer app follows the hour. The kit holds it at daytime so that a long recording has one look. Times and words stay real. `SKY=real` turns this off.
- A check page lists checks that a script passed in the same recording. Its words are plainer than the script's. The assembly stops if a check is missing from the log or if the script failed.
- Clips from the mock servers never get into `review.mp4`: each clip knows where it comes from, and the assembly refuses them.

## Change it

Try a scene without a stack. The draft carries "DRAFT, mock data" on every caption.

```
npm ci --prefix channels/customer-web && npm run build --prefix channels/customer-web
npm ci --prefix channels/back-office-web && npm run build --prefix channels/back-office-web
node demos/payments/recording/record.mjs --mock --scene paynow
node demos/payments/recording/assemble.mjs --draft --card 2
```

`MOCK_REPO=<another checkout>` takes the channels of that checkout, to try a scene on a change that is not merged.

| File | Holds |
|---|---|
| `plan.mjs` | The order of the video, the scenes per run, the check pages |
| `customer.mjs`, `backoffice.mjs` | The scenes and their captions |
| `run-all.sh`, `capture.sh`, `build-id.sh` | The order of the stacks, the scripts and the waits, and the mark of the product a clip comes from |
| `at-22.sh`, `block-customer.sh`, `held-payment.sh`, `faults.sh` | Steps of SCRIPT.md that have no script of their own |
| `record.mjs`, `assemble.mjs`, `lib/` | Recording, cards, captions, one H.264 file of 40 MB or less |

To add a verdict line to the cards, write `verdicts.json`, for example `{ "1": "Accepted" }`, and run `run-all.sh assemble`.

`raw/` holds frames and logs. It is ignored by git.
