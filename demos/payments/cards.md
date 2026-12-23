# Verdict cards: payments review video

One card before each capability. Title of 6 words or fewer, a 2-line outcome, the AT ids it covers. English only. Each card is shown for 4 seconds, then the clip.

| # | Title | Outcome (2 lines) | Covers |
|---|---|---|---|
| 1 | Pay yourself and other banks | Satish moves S$100.00 between his accounts and pays S$120.00 to another bank.<br>Both settle through the hub and the receipt shows its reference. | AT-01, AT-02 |
| 2 | Pay by PayNow and QR | The customer sees the masked registered name before he confirms.<br>A shop QR fixes the amount and an unknown mobile is refused in words. | AT-03, AT-04 |
| 3 | Payees ask once | The first payment to a new payee asks "Confirm it's you".<br>The second payment to the same payee does not. | AT-05 |
| 4 | Receive money with PayNow | Satish links his mobile and another customer sees his masked name.<br>He removes the link and the name is gone. | AT-06 |
| 5 | Limits that need two people | One operator lowers a bank cap and a second approves it.<br>The next payment above it is refused, and self-approval is not allowed. | AT-07 |
| 6 | Your own lower limit | The customer lowers his limit and is refused above it at once.<br>Raising it waits 24 hours and the old limit holds. | AT-08 |
| 7 | Sign large payments | A large payment shows its amount and payee for signing.<br>A token signed for one amount is refused for another. | AT-09 |
| 8 | Scam checks that hold | A new device is cooled off and a repeat payment is warned.<br>A risky payment is held for a call-back, with no reason given. | AT-10 |
| 9 | Kill switch and screening | Two operators switch a payment type off and it is refused.<br>A screening hit blocks or holds the order. | AT-11 |
| 10 | Money Lock | Locked funds cannot be sent.<br>Unlocking needs a check and a 48-hour wait. | AT-12 |
| 11 | Pay bills | A utility bill and the bank's own card are paid.<br>A wrong reference is refused before anything is sent. | AT-13 |
| 12 | Pay later and repeat | A scheduled payment re-checks every limit on its day and is refused after a cap change.<br>A monthly plan makes orders, and one can be skipped. | AT-14 |
| 13 | Direct debit with eDDA | The customer approves a direct debit with a limit and is alerted to each debit.<br>After cancel the next debit is refused. | AT-15 |
| 14 | Always know where money is | A payment the hub holds reads "Pending", then "Sent".<br>The bank asks the hub for the outcome and never sends twice. | AT-16 |
| 15 | Ask for money back | The customer recalls a payment and an operator approves.<br>The hub returns it, the order is RETURNED and he is alerted. | AT-17 |
| 16 | Money received | A credit from another bank alerts the customer once.<br>It shows in his activity, read from the core. | AT-18 |
| 17 | Repair, trace and match | A second operator approves the repair of an unknown payment, with hub evidence, in the back office.<br>Search, trace with rule versions, evidence export and match show a planted mismatch. | AT-19, AT-20 |
| 18 | Pay abroad with a firm rate | A SWIFT payment shows the firm rate and fees before confirm.<br>An expired quote and a PayNow India payment over the cap are refused. | AT-21 |
| 19 | New and changed payment types | A new type is offered by configuration. A maker and a checker change a limit at run time.<br>No code, no rebuild, and the next payment follows the new version. | AT-22, AT-23 |
| 20 | When the hub fails | No answer goes to repair, a reject ends in plain words.<br>A return after settlement alerts the customer. | AT-24, AT-25, AT-26 |

Run order of the recording: R1 (customer app, customer scripts, back-office repair and search), R2 (Money Lock after a reset), R3 (`tools/demo-m2.sh`), R4 (`tools/demo-payments.sh full`, `demo-m6` last). Cards are cut back into the order above.

Opening card: "Payments acceptance run. 26 cases, 20 capabilities." Closing card: "Your verdict per case goes in REVIEW-PO.md." The product manager's verdict line is added under each outcome after the product manager's review, before the video goes to the product owner.
