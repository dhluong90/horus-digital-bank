# Business capability model: HORUS Digital Bank

_Status: draft for product owner review, 8 Dec 2026. Banking domain review. This model comes first: the outcome roadmap and the microservice architecture are derived from it. Market: Singapore retail first. Stance (D-002, D-003): HORUS is the digital layer over the bank's core, not a core bank; products of record stay in the core, the card processor or partner systems; HORUS owns journeys, controls, the payment sub-ledger and customer engagement. Web and PWA first._

Every regulation, scheme rule and number below is from memory unless it is already in [payments-singapore.md](../architecture/payments-singapore.md); anything to check before a bank relies on it is marked [VERIFY]. Each rule is classed as regulation (must), market practice (should) or one bank's habit (may). BIAN service domain names follow the BIAN Service Landscape v12; spot-check names before the architecture uses them as service boundaries [VERIFY BIAN].

Sections: 1 how to read it, 2 capability map, 3 who owns what, 4 the capability hierarchy (16 capabilities), 5 cross-cutting enablers, 6 Singapore regulatory and market notes, 7 coverage summary, 8 changes from the reference landscape, 9 open questions.

## 1. How to read this model

| Level | Meaning | Example |
|---|---|---|
| L1 capability | What the bank can do, stable for years | 06 Payment Management |
| L2 sub-capability | A coherent part of a capability, the unit the roadmap and architecture plan against | 06.4 Proxy payment |
| L3 journey | An end-to-end goal of a customer or a staff member | Pay a mobile number with PayNow |

**Columns in section 4.** Actor is the primary actor: Customer, Branch, Ops (payment and account operations), Back office (compliance, fraud, finance, product and service staff). Record is the system of record for the data the journey changes: HORUS (journey state, controls, payment sub-ledger, preferences, cases), Core (customer master, accounts, balances, deposits, loans, statutory GL), Card processor, Rail (FAST, GIRO, MEPS+, PayNow addressing), or a named Partner. Where two are named, the first is the record and the second is HORUS's working copy or journey state.

**MVP coverage**, checked against `main` at commit `00b7ec2` (8 Dec 2026), the [features](../features.md) list and the open issues:

| Status | L2 meaning | Journey tag |
|---|---|---|
| Built | Every listed journey is merged and demoable end to end | `[B]` |
| Partial | At least one journey is built, or backend parts (API, rule set, subprocess) are merged but no journey is usable end to end | `[P]` |
| Planned | Committed in the MVP or Slice 6 ([features](../features.md), D-057 to D-075) and not merged | `[M]` |
| Not started | Nothing built and nothing committed, or moved to after the MVP | no tag |
| The bank's | The bank's hub or core does it, not this product; counted as not started in section 7 | "the bank's", no tag |

Scope corrected on 28 Dec 2026: features that left the MVP or belong to the bank no longer carry a tag.

What is on `main` today, in one line: the POC (sign-in, balances, own-account transfer with push status, daily limit by rule, cockpit instance view, sub-ledger post and core sync) is built; the MVP backend has merged parts (limit counters, kill switch and operator blocks, proxy lookup, billers, FAST participants, screening port, holds with expiry, posting schemes, eligibility, validation, reservation, on-us rail, posting and notify subprocesses, stage toggles); the FAST rail adapter, the back-office BFF and the PWA screens for PayNow, bills, activity and payees are not built yet.

## 2. Capability map

L1 and L2 only. Colours: blue for customer-facing capabilities, green for protection and control capabilities HORUS owns, grey for staff operations, purple for capabilities whose products of record sit outside HORUS.

```mermaid
flowchart LR
  subgraph CUST["Customer relationship"]
    direction TB
    C01["01 Identity and Access<br/>01.1 Login authentication<br/>01.2 Multifactor authentication<br/>01.3 Credential management<br/>01.4 Digital token and device management<br/>01.5 Transaction authentication<br/>01.6 Reverse authentication<br/>01.7 Security preference management<br/>01.8 Staff identity and access"]:::host
    C02["02 Customer Onboarding<br/>02.1 New customer registration<br/>02.2 Existing customer digital enrolment<br/>02.3 Product onboarding<br/>02.4 Onboarding journey management<br/>02.5 Customer due diligence at onboarding"]:::client
    C03["03 Customer Information<br/>03.1 Personal information<br/>03.2 Contact information<br/>03.3 Communication preferences<br/>03.4 Customer consent<br/>03.5 Periodic KYC review"]:::client
    C11["11 Customer Communication<br/>11.1 Customer message delivery<br/>11.2 Customer alert management<br/>11.3 Service notification management<br/>11.4 Marketing communication"]:::client
    C15["15 Customer Servicing<br/>15.1 Customer 360 for staff<br/>15.2 Service requests and complaints<br/>15.3 Assisted servicing<br/>15.4 Vulnerable and deceased customers<br/>15.5 Help and chat"]:::client
  end
  subgraph MONEY["Accounts and money movement"]
    direction TB
    C04["04 Account Management<br/>04.1 Account information<br/>04.2 Account transaction information<br/>04.3 Account documents<br/>04.4 Account relationships<br/>04.5 Account servicing and closure<br/>04.6 Account restrictions"]:::client
    C06["06 Payment Management<br/>06.1 Internal funds transfer<br/>06.2 Domestic payment<br/>06.3 Cross-border payment<br/>06.4 Proxy payment<br/>06.5 QR payment<br/>06.6 Bill payment<br/>06.7 Scheduled and recurring payment<br/>06.8 Deferred payment<br/>06.9 Beneficiary management<br/>06.10 Direct debit management<br/>06.11 Payment proxy management<br/>06.12 Electronic cheque management<br/>06.13 Payment control management<br/>06.14 Receive money<br/>06.15 Payment tracking"]:::host
  end
  subgraph PROD["Products of record outside HORUS"]
    direction TB
    C05["05 Deposit Management<br/>05.1 Deposit product opening<br/>05.2 Term deposit<br/>05.3 Special-purpose deposits<br/>05.4 Interest and rate information"]:::external
    C07["07 Card Management<br/>07.1 Card lifecycle<br/>07.2 Card security<br/>07.3 Card limit<br/>07.4 Card usage control<br/>07.5 Card financing<br/>07.6 Digital wallet tokens<br/>07.7 Card fee<br/>07.8 Card statement and payment"]:::external
    C16["16 Lending, proposed<br/>16.1 Personal loan application<br/>16.2 Credit line servicing<br/>16.3 Loan account servicing"]:::external
    C10["10 Wealth Management<br/>10.1 Investor suitability<br/>10.2 Product discovery<br/>10.3 Investment account<br/>10.4 Investment order<br/>10.5 Portfolio<br/>10.6 Investment reporting<br/>10.7 Insurance distribution"]:::external
  end
  subgraph ENG["Engagement"]
    direction TB
    C08["08 Personal Financial Management<br/>08.1 Financial insight<br/>08.2 Expense management<br/>08.3 Budget management<br/>08.4 Savings goal management<br/>08.5 Financial data aggregation"]:::client
    C09["09 Loyalty and Rewards<br/>09.1 Reward account<br/>09.2 Reward catalogue<br/>09.3 Reward redemption<br/>09.4 Points payment<br/>09.5 Offer management<br/>09.6 Voucher management"]:::client
  end
  subgraph PROT["Protection and operations"]
    direction TB
    C12["12 Dispute and Scam Case Management<br/>12.1 Scam and fraud reporting<br/>12.2 Card transaction dispute<br/>12.3 Payment dispute and recovery<br/>12.4 Dispute status management<br/>12.5 Shared responsibility assessment"]:::engine
    C13["13 Fraud and Financial Crime Controls<br/>13.1 Customer self-protection<br/>13.2 Anti-scam transaction controls<br/>13.3 Sanctions screening<br/>13.4 AML monitoring and reporting<br/>13.5 Operator payment blocks<br/>13.6 Session and device risk"]:::engine
    C14["14 Payment and Ledger Operations<br/>14.1 Payment repair and exceptions<br/>14.2 Returns and recalls<br/>14.3 Reconciliation<br/>14.4 Sub-ledger posting and core sync<br/>14.5 Suspense and GL control<br/>14.6 Business calendar and cut-offs<br/>14.7 Payment trace and audit evidence"]:::obs
  end
  CUST --> MONEY
  MONEY --> PROD
  PROT --> MONEY
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
```

## 3. Who owns what

HORUS sits between the channels and the bank's systems of record. The model only works if every journey knows where its data of record lives.

```mermaid
flowchart TB
  CUS["Customer<br/>PWA and web"]:::client
  STAFF["Staff<br/>ops, back office, branch"]:::client
  subgraph HZ["HORUS digital layer"]
    J["Journeys and BFFs<br/>01, 02, 03, 04, 06, 08, 09, 11, 15"]:::host
    P["Process and Rule Engine<br/>payment process, cases, limits, controls"]:::engine
    L["Payment sub-ledger<br/>holds mirror, clearing, suspense, fees"]:::db
    C["Cases, consents, preferences,<br/>devices, payees, alerts"]:::db
  end
  subgraph SOR["Systems of record"]
    CORE["Core banking<br/>CIF, accounts, balances, deposits,<br/>loans, statutory GL"]:::external
    CARD["Card processor<br/>cards, limits, tokens, chargebacks"]:::external
    PART["Partners<br/>Singpass MyInfo, screening, fraud,<br/>wealth platform, rewards, SMS"]:::external
    RAIL["Rails<br/>FAST, PayNow, GIRO, MEPS+, SWIFT"]:::external
  end
  CUS -->|"1. customer goal"| J
  STAFF -->|"2. staff goal, maker-checker"| J
  J -->|"3. start or signal"| P
  P -->|"4. reserve, post"| L
  P -->|"5. read and write"| C
  L -->|"6. hold, post, sync"| CORE
  J -->|"7. card actions"| CARD
  P -->|"8. verify, screen, score"| PART
  P -->|"9. send, receive"| RAIL
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
```

Rule of thumb for the architecture: HORUS never becomes the record for a customer balance, a card or an investment holding in an existing bank (operating model E, [payments-singapore.md](../architecture/payments-singapore.md) section 5). It reads them through adapters, earmarks through the core, and records only what it originates: payment orders, controls, cases, consents and its own sub-ledger detail.

## 4. Capability hierarchy

### 01 Identity and Access Management

Who may act, from which device, and how a risky action is confirmed. Record: HORUS IAM (wraps Keycloak), with Singpass as an external identity provider.

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 01.1 | Login authentication | Sign the customer in to the PWA and keep the session safe | Sign in with password and passkey [B]; Log out [B]; Sign in with the Singpass app; Session times out after inactivity | Customer | Party Authentication | HORUS | Partial: F-001 built |
| 01.2 | Multifactor authentication | Second factor at sign-in, bound to a registered device | Use a passkey as the second factor [B]; Get challenged when signing in from a new browser; Fall back when the passkey device is lost | Customer | Party Authentication | HORUS | Partial: passkey at sign-in built with F-001 |
| 01.3 | Credential management | Reset and change the things the customer signs in with | Reset a forgotten password with Singpass; Change password; Retrieve a forgotten user id; Unlock after too many failed attempts | Customer | Party Authentication | HORUS | Not started |
| 01.4 | Digital token and device management | Activate the digital token on a device and manage trusted devices (renamed from Authentication Token Management) | Activate the digital token on a new phone [P]; View and remove my devices; Unbind a lost phone at once | Customer | Party Authentication, Issued Device Administration | HORUS | Partial: device binding facts (#101) |
| 01.5 | Transaction authentication | Confirm a risky action with a signature bound to what the customer saw (amount, payee) | Approve a payment with step-up [P]; Approve a high-risk change such as a new payee or higher limit [M]; Approve a web sign-in from my phone | Customer | Party Authentication | HORUS | Partial: `pay-step-up` rule set (#118), authorise endpoint (#119); F-010 planned |
| 01.6 | Reverse authentication | Let the customer check that a call, message or link really comes from the bank | Verify a bank caller in the app; Check whether a message or link is genuine | Customer | Contact Handler | HORUS | Not started |
| 01.7 | Security preference management | Customer's own security settings (moved here from 03.5) | Choose which actions need step-up above the bank minimum; Turn sign-in alerts on; Allow or block overseas transfers | Customer | Customer Profile | HORUS | Not started |
| 01.8 | Staff identity and access | Staff sign-in, roles and separation of duties for every back-office capability (new) | Staff signs in with SSO and MFA [M]; Assign maker or checker role [M]; Quarterly access review; Grant and expire privileged access | Back office | Customer Access Entitlement (internal), Party Authentication | HORUS | Planned: F-016 |

### 02 Customer Onboarding

Turning a person into a known, screened customer with an account. Record: Core (customer master and account), HORUS (application state), Partner (Singpass MyInfo, identity verification, screening).

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 02.1 | New customer registration | Open a first account for someone new to the bank | Open an account with Singpass MyInfo; Open an account as a resident foreigner without MyInfo data; Resume an abandoned application | Customer | Party Lifecycle Management, Know Your Customer | Core, HORUS | Not started |
| 02.2 | Existing customer digital enrolment | Give a branch customer access to digital banking | Register for digital banking with card and PIN; Register for digital banking with Singpass; Activate digital banking after a branch opening | Customer, Branch | Party Authentication, Customer Access Entitlement | HORUS | Not started |
| 02.3 | Product onboarding | Let an existing customer open another product with data pre-filled | Open another savings account; Open a foreign currency account; Apply for a credit card; Apply for a personal loan | Customer | Customer Product and Service Eligibility, Customer Agreement | Core, Card processor | Not started |
| 02.4 | Onboarding journey management | Staff work applications that need a person | Review an application referred for manual KYC; Request more documents from the applicant; See drop-off by step and follow up | Ops | Customer Case Management | HORUS | Not started |
| 02.5 | Customer due diligence at onboarding | Screen, risk-rate and record tax status before an account opens (new) | Screen the applicant for sanctions and PEP; Assign a customer risk rating; Apply enhanced due diligence to a high-risk applicant; Capture FATCA and CRS self-certification | Back office | Know Your Customer, Regulatory Compliance | Core, Partner | Not started |

### 03 Customer Information Management

Keeping what the bank knows about the customer correct and used lawfully. Record: Core (customer master), HORUS (preferences and consents).

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 03.1 | Personal information management | Keep identity and profile data current | Refresh my details from MyInfo; Update occupation and income; Update my ID after renewal | Customer | Party Reference Data Directory, Customer Profile | Core | Not started |
| 03.2 | Contact information management | Change mobile, email and address, with notice to old and new contact | Change my mobile number; Change my email address; Change my mailing address | Customer | Party Reference Data Directory | Core | Not started (the alert on change is planned under 11.2) |
| 03.3 | Communication preference management | Channels, language and quiet hours for non-mandatory messages | Choose my notification channels; Choose my language; Opt in or out of marketing | Customer | Customer Profile | HORUS | Not started |
| 03.4 | Customer consent management | Record, show and withdraw consents with their version | Accept terms and conditions version; Give or withdraw marketing consent; Consent to share data with MyInfo or SGFinDex; View my consents | Customer | Customer Agreement | HORUS | Not started |
| 03.5 | Periodic KYC review | Refresh due diligence on a cycle set by risk rating (new; replaces Customer Security Preference Management, moved to 01.7) | Complete a KYC refresh in the app; Ops reviews an expired identity document; Restrict a customer who does not respond | Customer, Back office | Know Your Customer | Core, HORUS | Not started |

### 04 Account Management

What the customer sees and does with an account that lives in the core. Record: Core; HORUS shows, enriches and checks.

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 04.1 | Account information management | Show accounts, balances and account details | See my accounts and balances [B]; See available versus ledger balance and holds; Share my account details | Customer | Current Account, Savings Account, Position Keeping | Core | Partial: F-002 built |
| 04.2 | Account transaction information | Show transaction history with payment detail added | View transaction history; Search and filter transactions; View a payment receipt [M]; See pending payments and holds | Customer | Customer Event History, Position Keeping | Core, HORUS | Planned: receipt only (F-020); the Activity tab is a placeholder |
| 04.3 | Account document management | Statements and letters the customer can download | Receive a monthly eStatement; Download a past statement; Request a bank confirmation letter; Download an interest certificate | Customer | Correspondence, Document Directory | Core | Not started |
| 04.4 | Account relationship management | Who holds and who may operate an account | Check who may act on an account [P]; Add a joint holder; Add or remove an authorised person; Open an account for a minor | Customer, Branch | Customer Agreement | Core | Partial: relationship and mandate lookup (#81) |
| 04.5 | Account servicing and closure | Everyday account changes, dormancy and closure (new) | Rename an account; Set a primary account; Reactivate a dormant account; Close an account | Customer, Ops | Current Account, Savings Account | Core | Not started |
| 04.6 | Account restrictions | Legal and risk restrictions applied by staff and honoured by every digital journey (new) | Refuse payments from a frozen or dormant account [P]; Apply a restriction order from the police; Apply a court or garnishee order; Freeze funds on a sanctions hit [P] | Back office | Current Account, Regulatory Compliance | Core, HORUS | Partial: eligibility subprocess (#78, #79), freeze hold (#111); F-027 planned |

### 05 Deposit Management

Deposit products the core holds; HORUS provides the journeys. Record: Core.

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 05.1 | Deposit product opening | Open savings and current accounts online | Open a savings account; Open a current account; Open a foreign currency account | Customer | Savings Account, Current Account | Core | Not started |
| 05.2 | Term deposit management | Place, view and end fixed deposits | Place a fixed deposit; Set the maturity instruction; Withdraw a fixed deposit early with penalty; View deposits and rates | Customer | Term Deposit | Core | Not started |
| 05.3 | Special-purpose deposit servicing | Singapore special accounts: SRS and CPF investment, plus savings pockets | Open an SRS account; Contribute to SRS; Withdraw from SRS; Create a savings pocket inside an account | Customer | Savings Account | Core | Not started |
| 05.4 | Interest and rate information | Explain interest and bonus-interest conditions (new) | See interest earned this month; See progress on bonus-interest conditions; See deposit insurance coverage | Customer | Savings Account, Product Directory | Core | Not started |

### 06 Payment Management

Moving money out of and into the customer's accounts. This is where HORUS is strongest today. Record: HORUS (payment order, controls, sub-ledger detail), Core (customer balance and hold), Rail (scheme message).

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 06.1 | Internal funds transfer | Move money inside the bank, no rail | Transfer between my own accounts [B]; Pay another customer of the same bank [P] | Customer | Payment Order, Payment Execution | HORUS, Core | Partial: F-003 built; on-us rail and posting subprocesses (#87, #89), F-026 planned |
| 06.2 | Domestic payment | Pay an account at another Singapore bank | Pay an other-bank account over FAST [P]; Send a high-value payment over MEPS+ | Customer | Payment Order, Payment Execution | HORUS, Rail | Partial: FAST participants and account formats (#123, #125); FAST rail planned (F-011) |
| 06.3 | Cross-border payment | Send money abroad | Pay an overseas proxy through a PayNow linkage; Pay an overseas QR code; Send a telegraphic transfer over SWIFT; See the rate and fees before sending; Track an overseas transfer | Customer | Payment Order, Correspondent Bank | HORUS, Rail | Not started |
| 06.4 | Proxy payment | Pay a PayNow proxy after seeing the registered name | Pay a mobile number with PayNow [P]; Pay an NRIC or FIN with PayNow; Pay a business UEN with PayNow | Customer | Payment Order | HORUS, Rail | Partial: proxy lookup record (#122); F-009 planned |
| 06.5 | QR payment | Pay or get paid by QR (renamed from QR Merchant Payment) | Scan an SGQR or PayNow QR to pay a merchant (C scan B) [M]; Show my QR for a merchant to scan (B scan C); Show my PayNow QR to receive money | Customer | Payment Order, Point of Service | HORUS, Rail | Planned: SGQR decode (#148) |
| 06.6 | Bill payment | Pay billers and the bank's own credit products | Pay a billing organisation [P]; Pay my own credit card or credit line; Pay another person's card or loan at this bank; Pay a credit card at another bank | Customer | Payment Order | HORUS, Core | Partial: billers and settlement modes (#124), bill posting (#89); F-013 planned |
| 06.7 | Scheduled and recurring payment | Pay on a later date or on a cycle, with checks re-run on the day | Schedule a payment for later [M]; Split an over-limit payment [M]; Set up a recurring transfer; View and cancel scheduled payments | Customer | Standing Order, Payment Order | HORUS | Planned: F-022 (#218, #219) |
| 06.8 | Deferred payment | Kept from the reference as Electronic Deferred Payment; meaning to confirm (see DB-Q-07) | Pay on a deferred date agreed with the payee | Customer | Payment Order | HORUS | Not started |
| 06.9 | Beneficiary management | Save, check and maintain payees; staff maintain the bank and biller lists | View my payees [P]; Add a same-bank payee [M]; Add an other-bank payee [M]; Add a PayNow payee [M]; Add a biller [M]; Add an overseas account payee; Add an overseas proxy payee; Rename a payee; Delete a payee; First payment to a new payee needs step-up [P]; Maintain the bank list [P]; Maintain the biller list by maker-checker [M] | Customer, Back office | Party Reference Data Directory, Payment Order | HORUS | Partial: payee list API (#97), payee facts (#102), FAST participant table (#123); F-017, F-014 planned |
| 06.10 | Direct debit management | GIRO and eDDA mandates for billers to debit the account | Set up a GIRO arrangement online with eDDA; Change the limit of a GIRO arrangement; Cancel a GIRO arrangement; View GIRO debits | Customer | Direct Debit Mandate, Direct Debit | Core, Rail | Not started |
| 06.11 | Payment proxy management | Register the customer's own PayNow proxies to receive money | Register my mobile or NRIC for PayNow; Change the account linked to my proxy; Deregister a proxy; Set the name payers see | Customer | Party Reference Data Directory | Rail, HORUS | Not started (the MVP seeds proxy registrations) |
| 06.12 | Electronic cheque management | Kept from the reference; Singapore is phasing out cheques (see DB-Q-06) | Stop a cheque; Check a cheque's status | Customer | Cheque Processing | Core | Not started |
| 06.13 | Payment control management | Bank caps and the customer's own lower limits per payment type | Set my transfer limit [M]; Set my PayNow limit [M]; Set my bill payment limit [M]; Set my overseas transfer limit; Set my transaction-signing threshold; Bank sets limits per type by maker-checker [P] | Customer, Back office | Payment Order, Customer Profile | HORUS | Partial: `pay-limits` (#107), atomic counter (#106), payment controls API (#103); F-018, F-015, F-032 planned |
| 06.14 | Receive money | Alert the customer to incoming money; the bank's hub and core credit it and return what fits no account (new, D-076) | Receive a PayNow or FAST credit [M]; Return an unapplied credit (the bank's, D-076); Receive a GIRO credit such as salary; Receive an overseas remittance | Customer, Ops | Payment Execution, Position Keeping | HORUS, Core | Planned: F-034, alert only (#321) |
| 06.15 | Payment tracking | Show the customer where a payment is, including when the bank does not know yet (new) | See a payment's status pushed to me [B]; See "we are checking" when the outcome is unknown [M]; Get told a failed payment was reversed [M]; See a returned payment [M] | Customer | Payment Order | HORUS | Partial: F-004 built; F-030, F-012, F-048 planned |

### 07 Card Management

Cards live at the card processor; HORUS shows them and passes controls through. Record: Card processor.

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 07.1 | Card lifecycle management | Issue, activate, replace and close cards | Activate a new card; Get a virtual card at once; Replace a damaged card; Renew an expiring card; Cancel a card | Customer | Issued Device Administration, Credit Card | Card processor | Not started |
| 07.2 | Card security management | Lock and PIN actions | Lock and unlock a card; Report a card lost or stolen; Set or change the PIN; View card details securely | Customer | Issued Device Administration | Card processor | Not started |
| 07.3 | Card limit management | Credit and spending limits | View my credit limit; Request a temporary limit increase; Request a permanent limit increase with income documents; Set a daily spend limit on my debit card | Customer, Back office | Credit Card, Customer Credit Rating | Card processor | Not started |
| 07.4 | Card usage control | Where and how a card can be used | Turn overseas use on or off; Turn online use on or off; Turn contactless on or off; Turn overseas ATM withdrawal on or off | Customer | Issued Device Administration, Card Authorization | Card processor | Not started |
| 07.5 | Card financing management | Turn card spend into instalments | Convert a purchase into instalments; Apply for a balance transfer; Take a cash advance | Customer | Credit Card | Card processor | Not started |
| 07.6 | Digital wallet management | Card tokens in phone and web wallets | Add my card to Apple Pay, Google Pay or Samsung Pay; View and remove tokens | Customer | Issued Device Administration | Card processor | Not started |
| 07.7 | Card fee management | Fee waivers, often rule-based | Request an annual fee waiver; Request a late fee waiver; Staff approve a waiver above the auto-approve rule | Customer, Back office | Credit Card | Card processor | Not started |
| 07.8 | Card statement and payment | Statements, unbilled items and paying the card (new) | View my card statement; View unbilled transactions; Set up automatic card repayment | Customer | Credit Card, Correspondence | Card processor | Not started |

### 08 Personal Financial Management

Insight built from the customer's own data. Record: HORUS (derived data), Partner (SGFinDex for other institutions). Out of the MVP by D-044.

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 08.1 | Financial insight management | Spending patterns and upcoming money events | See my spending this month; See upcoming bills and scheduled payments; See a cash-flow forecast | Customer | Customer Behavior Insights | HORUS | Not started |
| 08.2 | Expense management | Categorise transactions | See spending by category; Recategorise a transaction | Customer | Customer Behavior Insights | HORUS | Not started |
| 08.3 | Budget management | Monthly budgets and alerts | Set a monthly budget; Get an alert near the budget | Customer | Customer Behavior Insights | HORUS | Not started |
| 08.4 | Savings goal management | Goals and automatic saving | Create a savings goal; Save automatically by rule or round-up | Customer | Customer Behavior Insights, Savings Account | HORUS, Core | Not started |
| 08.5 | Financial data aggregation | See holdings at other institutions with consent (new) | Link my other banks, CPF and tax data through SGFinDex; See my net worth | Customer | Customer Behavior Insights | Partner | Not started |

### 09 Loyalty and Rewards Management

Record: Partner rewards engine or card processor. Out of the MVP.

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 09.1 | Reward account management | Points balance and expiry | See my points and when they expire | Customer | Reward Points Account | Partner | Not started |
| 09.2 | Reward catalogue management | What points can buy | Browse the rewards catalogue; Staff publish a reward by maker-checker | Customer, Back office | Loyalty Program | Partner | Not started |
| 09.3 | Reward redemption management | Redeem points | Convert points to airline miles; Redeem for a voucher; Redeem for cash rebate | Customer | Reward Points Account | Partner | Not started |
| 09.4 | Points payment management | Use points at the point of sale | Pay with points at a merchant; Offset a card transaction with points | Customer | Reward Points Account | Partner | Not started |
| 09.5 | Offer management | Merchant and bank offers | See offers for me; Enrol in a campaign | Customer, Back office | Customer Offer, Customer Campaign Execution | Partner | Not started |
| 09.6 | Voucher management | Vouchers the customer holds | View and use my vouchers; Gift a voucher | Customer | Loyalty Program | Partner | Not started |

### 10 Wealth Management

Record: Partner wealth platform or custodian. HORUS would host the journey only. Out of the MVP.

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 10.1 | Investor suitability management | Risk profile and knowledge checks before selling | Complete my risk profile; Take the customer knowledge assessment; Declare accredited investor status | Customer | Customer Investment Profile [VERIFY BIAN] | Partner | Not started |
| 10.2 | Investment product discovery | Find products the customer may buy | Browse unit trusts; Buy Singapore Savings Bonds or T-bills; Compare products | Customer | Product Directory | Partner | Not started |
| 10.3 | Investment account management | Open and fund investment accounts | Open an investment account; Link my CDP account; Fund from CPF or SRS | Customer | Investment Portfolio Management | Partner | Not started |
| 10.4 | Investment order management | Buy, sell and regular plans | Buy or sell units; Switch funds; Set up a regular savings plan | Customer | Investment Portfolio Management | Partner | Not started |
| 10.5 | Portfolio management | Holdings and performance | See my holdings and returns; Rebalance my portfolio | Customer | Investment Portfolio Management | Partner | Not started |
| 10.6 | Investment reporting | Statements and contract notes | Download contract notes; Download investment statements | Customer | Investment Portfolio Management, Correspondence | Partner | Not started |
| 10.7 | Insurance distribution | Sell partner insurance through the bank (new) | Buy travel insurance; View my policies | Customer | Product Directory | Partner | Not started |

### 11 Customer Communication Management

Getting the right message to the customer on time, including the alerts the anti-scam rules make mandatory. Record: HORUS (notification records), Partner (SMS, push and email gateways).

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 11.1 | Customer message delivery | Push, SMS, email and in-app inbox | Receive a push notification [P]; Read my in-app inbox; Send a secure message to the bank | Customer | Correspondence, Contact Dialogue | HORUS | Partial: alerts module (#91), notification adapter (#90), `pay-notify-v1` (#93) |
| 11.2 | Customer alert management | Mandatory and chosen alerts | Get a real-time alert for an outgoing payment [P]; Set my alert threshold; Get an alert on a high-risk change with a "not you" action [M]; Get an alert when a new device is activated [M] | Customer | Correspondence | HORUS | Partial: `pay-notification` (#92); F-020, F-037 planned |
| 11.3 | Service notification management | Service notices that are not alerts | Get notice of a fee or terms change; Get notice of planned downtime; Get told my statement is ready | Customer | Correspondence | HORUS | Not started |
| 11.4 | Marketing communication | Consent-checked campaigns (new) | Receive a campaign message I consented to; Unsubscribe from marketing | Customer, Back office | Customer Campaign Execution | HORUS, Partner | Not started |

### 12 Dispute and Scam Case Management

Renamed from Card Dispute Management and widened: in Singapore the scam and unauthorised-payment duties cover every payment type, not only cards. Record: HORUS (case), Card processor (chargeback).

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 12.1 | Scam and fraud reporting | 24x7 reporting of scams and unauthorised transactions (renamed from Fraudulent Transaction Reporting) | Report a scam or unauthorised payment in the app; Freeze my digital payments while reporting | Customer | Fraud Resolution [VERIFY BIAN], Customer Case Management | HORUS | Not started: F-049 is after the MVP (#208) |
| 12.2 | Card transaction dispute management | Dispute a card transaction and run the chargeback | Dispute a card transaction; Receive a provisional credit; Staff file a chargeback with the scheme | Customer, Back office | Card Case | Card processor, HORUS | Not started |
| 12.3 | Payment dispute and recovery | Mistaken and disputed account-to-account payments (new) | Report a payment sent to the wrong person; Ops recalls an outgoing payment [M]; Receive returned funds [M] | Customer, Ops | Payment Order, Customer Case Management | HORUS | Planned: F-052, F-048 |
| 12.4 | Dispute status management | Track a case against its deadline | Track my case and its deadline; Ops work the scam and dispute queue; Receive the outcome letter | Customer, Ops | Customer Case Management | HORUS | Not started: F-049 is after the MVP (#209) |
| 12.5 | Shared responsibility assessment | Decide who bears a phishing loss under the Shared Responsibility Framework (new) | Assess which duties were met for a scam case; Pay out when the bank's duty was breached; Pass the claim to the telco | Back office | Fraud Resolution [VERIFY BIAN] | HORUS | Not started |

### 13 Fraud and Financial Crime Controls

New capability. The reference landscape has no home for the controls that sit inside every payment; a Singapore risk team looks for them first. Record: HORUS (controls and decisions), Partner (screening list provider, fraud engine), the bank's AML system (alerts and STRs).

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 13.1 | Customer self-protection | Tools the customer uses to stop money leaving | Freeze all digital payments with the kill switch [P]; Pause my payments [P]; Lock funds with Money Lock [M]; Unlock Money Lock with verification [M] | Customer | Customer Profile, Position Keeping | HORUS, Core | Partial: kill switch API (#103); F-035, F-018, F-050 planned |
| 13.2 | Anti-scam transaction controls | Checks inside the payment that stop scams | Cooling-off after a new device [P]; Confirm the payee name before paying [P]; Warn on a duplicate payment [M]; Hold a suspicious payment for call-back [M]; Score drain, burst and mule payees [P] | Customer, Back office | Fraud Detection [VERIFY BIAN] | HORUS, Partner | Partial: `pay-cooling-off`, `pay-scam-signals` (#104), payee confirmation (#125); F-036, F-028, F-045, F-046 planned |
| 13.3 | Sanctions screening | Screen payees and payments before they leave | Screen a payment before it reaches the rail [P]; Compliance clears a possible hit [M]; Freeze funds on a true hit [P] | Back office | Regulatory Compliance | Partner, HORUS | Partial: screening port, adapter, rule set (#109, #110, #112), freeze hold (#111); F-038 planned |
| 13.4 | AML monitoring and reporting | Feed the bank's transaction monitoring and support reports | Publish every payment state to the bank's monitoring system; Supply evidence for a suspicious transaction report | Back office | Regulatory Compliance, Regulatory Reporting | Bank AML system, HORUS | Not started: F-047 is after the MVP (#207) |
| 13.5 | Operator payment blocks | Staff stop a customer's payments at once, approved afterwards | Block a customer's payments urgently [P]; Second person approves the block [P]; Lift a block [P]; Review a lapsed block | Back office | Fraud Resolution [VERIFY BIAN] | HORUS | Partial: blocks API with approve and lift (#103); F-019 planned |
| 13.6 | Session and device risk | Signals from the browser and session feed step-up and scam checks (new) | Detect a remote-access or emulator session; Raise risk on an unusual sign-in location | Back office | Fraud Detection [VERIFY BIAN] | Partner, HORUS | Not started |

### 14 Payment and Ledger Operations

New capability for the operations floor. Without it a bank's operations and audit teams will not sign off. Record: HORUS (sub-ledger, repair cases), Core (statutory GL).

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 14.1 | Payment repair and exceptions | Payments that need a person land in one four-eyes queue | Resolve an unknown outcome [M]; Retry, release, force-complete or return from the repair queue [M]; Release an expired hold [P]; Release a hold by four-eyes action [P] | Ops | Payment Execution, Customer Case Management | HORUS | Partial: hold expiry sweep (#84), reviewed release (#111); F-041, F-040 planned |
| 14.2 | Returns and recalls | Scheme returns and recalls after a payment completed | Apply an inbound FAST return [M]; Request a recall of an outgoing payment [M]; Settle a recall answer [M] | Ops | Payment Execution | HORUS, Rail | Planned: F-048, F-052 (#212 to #215) |
| 14.3 | Reconciliation | Each day, our orders matched with the hub's report | Match our orders to the hub's report [B]; Match executions to the FAST cycle report [M]; Match settlement to the camt.053 statement (the bank's, D-076); Work a reconciliation break | Ops | Account Reconciliation [VERIFY BIAN] | HORUS | Partial: F-042 built (#734); the FAST cycle report match is planned |
| 14.4 | Sub-ledger posting and core sync | Balanced postings per payment and sync to the core | Post a payment and sync it to the core [B]; Post fees and GST to the right accounts (the bank's, D-076, D-080); Keep paying through core close-of-business with stand-in (the bank's, D-081); Reject payments during close-of-business by policy (replaced by D-081) | Ops | Position Keeping, Financial Accounting | HORUS, Core | Partial: F-007 built; posting schemes (#88), close-of-business policy (#85) |
| 14.5 | Suspense and GL control | Age suspense, adjust by maker-checker, write off | Park a post-accept core refusal in suspense (the bank's, D-076); Age suspense and escalate; Post a manual adjustment by maker-checker; Write off an aged item | Ops, Back office | Financial Accounting | HORUS, Core | The bank's (D-076) |
| 14.6 | Business calendar and cut-offs | Business date, Singapore holidays and rail cut-offs | Load the business date and holiday calendar; Apply a rail cut-off; Produce end-of-day control totals | Ops | Position Keeping [VERIFY BIAN] | Core, HORUS | Partial: close-of-business policy (#85); cut-off rule set planned (#143) |
| 14.7 | Payment trace and audit evidence | Explain any payment to an auditor | Watch a payment instance in the cockpit [B]; Trace a payment with rule versions across layers [M]; Produce the audit evidence of a payment [M] | Ops, Back office | Customer Event History, Regulatory Compliance | HORUS | Partial: F-006 built; F-021, F-043 planned (#171, #172) |

### 15 Customer Servicing

New capability. Contact-centre and branch staff serve customers of the digital bank too. Record: HORUS (cases) or the bank's CRM (see DB-Q-10).

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 15.1 | Customer 360 for staff | One view of the customer for a service agent | Find a customer and verify the caller; See profile, accounts, payments, devices and open cases | Branch, Ops | Customer Relationship Management, Customer Workbench [VERIFY BIAN] | HORUS | Not started |
| 15.2 | Service requests and complaints | Requests and complaints with SLAs and escalation | Raise a service request; Log and resolve a complaint; Escalate an unresolved complaint to FIDReC | Customer, Ops | Servicing Order, Customer Case Management | HORUS | Not started |
| 15.3 | Assisted servicing | Staff act for a verified customer | Unlock a customer's sign-in; Reset a digital token after identity checks; Call back a customer to confirm a held payment | Branch, Ops | Servicing Order | HORUS | Not started |
| 15.4 | Vulnerable and deceased customers | Special handling the bank owes these customers | Flag a vulnerable customer for extra checks; Handle a deceased customer's accounts | Branch, Back office | Party Lifecycle Management | Core, HORUS | Not started |
| 15.5 | Help and chat | Self-help and conversation | Search help articles; Chat with an assistant; Chat with an agent | Customer | Interactive Help [VERIFY BIAN] | HORUS, Partner | Not started |

### 16 Lending Management (proposed, pending DB-Q-04)

New capability. The reference already pays "Cash Plus and loans accounts" under Bill Payment, so loans exist at the source bank; the landscape has no place to apply for or service them. Record: Core or loan system.

| Id | Sub-capability | What it does | Journeys | Actor | BIAN | Record | MVP |
|---|---|---|---|---|---|---|---|
| 16.1 | Personal loan application | Apply for an unsecured instalment loan | Check my eligible amount; Apply for a personal loan; Receive the loan in my account | Customer, Back office | Consumer Loan, Customer Credit Rating | Core | Not started |
| 16.2 | Credit line servicing | Draw on and repay a revolving line | Transfer funds from my credit line; See my available credit | Customer | Credit Facility [VERIFY BIAN] | Core | Not started |
| 16.3 | Loan account servicing | Track and settle loans | See my repayment schedule; Settle a loan early | Customer | Consumer Loan | Core | Not started |

## 5. Cross-cutting enablers

Capabilities many L1s reuse. They should become shared services or libraries, not copies inside each journey. "Built today" is checked against `main`.

| Enabler | What it gives the journeys | Used by L1 | Built today | Likely home (architecture decides) |
|---|---|---|---|---|
| Maker-checker and approvals | Four eyes on every parameter, block, adjustment, release and reference-data change; self-approval refused at the service layer | 01, 06, 09, 13, 14, 15 | Partial: operator block approve (#103), reviewed hold release (#111) | Process Engine user tasks plus a service-layer check per domain |
| Case and task management | Queues, SLA timers, escalation, ageing, evidence on the case | 02, 12, 13, 14, 15 | Not started (repair queue planned, F-041) | Process Engine cases with a back-office queue UI |
| Limits and counters | Per type, per customer, per period limits; atomic counters with reservation and release | 06, 07, 13 | Partial: `pay-limits`, atomic counters (#106, #107, #114) | `payments` today; candidate shared limits service when cards and wallets arrive |
| Step-up and transaction signing | One challenge service bound to amount and payee, used by payments and high-risk changes | 01, 03, 06, 13 | Partial: `pay-step-up` rule set (#118) | IAM, decision in the Rule Engine (D-026) |
| Notification and alerts | Channel routing, templates, mandatory versus optional alerts, delivery evidence | 06, 11, 12, 13 | Partial: alerts module and adapter (#90, #91) | Notification service after the MVP (D-051) |
| Consent and preferences | Consent records with version and withdrawal; channel and language preferences | 02, 03, 08, 11 | Not started | Customer service |
| Audit and evidence | Immutable record of who, from where, what they saw, which rule version | All | Partial: control audits (#103), hold audits (#111); F-043 planned | Outbox events into an audit store |
| Product, pricing and reference data | Payment types, fees and GST, billers, FAST participants, holiday calendar, product parameters, effective dating | 05, 06, 07, 14 | Partial: billers (#124), FAST participants (#123), posting schemes (#88), bank profile and stage toggles (#137) | Payment-type configuration in `payments` (D-037); a product catalogue later |
| Document management | Generate, store and retrieve statements, letters, uploads, case evidence | 02, 04, 10, 12, 15 | Not started | Document service with a storage adapter |
| Screening and fraud ports | One port each for sanctions screening, fraud scoring and mule lists, reused by onboarding and payments | 02, 06, 13 | Partial: screening port and mock (#109, #110); fraud port planned (#203) | Adapters in `libs/adapter-sdk` |
| Holds and sub-ledger | Earmarks with expiry, balanced postings, suspense, clearing accounts | 06, 12, 13, 14 | Partial: holds, expiry, freeze, posting schemes, close-of-business policy (#84, #85, #88, #111) | `ledger` |
| Rules, process and bank profile | Configurable stages, decision tables, per-bank profiles, versioned and traced | All journeys with state | Partial: 9 rule sets, 7 BPMN definitions, stage toggles (#137) | Horus Process Engine and Rule Engine as packages |
| Search, trace and observability | Correlate one business event across layers by UETR or case id | 14, 15 | Partial: cockpit instance view (F-006) | Engine cockpit plus trace API (#171) |
| Business calendar | Business date, holidays, cut-offs, value dating | 05, 06, 14 | Partial: close-of-business policy (#85) | `ledger` or a small calendar module |

## 6. Singapore regulatory and market notes

Only where they bite. Class: R regulation (must), M market practice (should), H one bank's habit (may).

| L1 | Rule and source | Class | What it means for the model |
|---|---|---|---|
| 01 | MAS Technology Risk Management Guidelines (2021) and Notice 644 [VERIFY number] | R | MFA for sign-in and high-risk transactions; privileged and staff access reviewed (01.8); incident notice to MAS within 1 hour [VERIFY] |
| 01 | Industry move away from SMS OTP to digital tokens for sign-in and high-risk actions, 2024 onward [VERIFY scope] | M | 01.2 should not depend on SMS OTP; passkey or in-app token is the default |
| 01, 11, 13 | E-Payments User Protection Guidelines (EUPG), revised with the Shared Responsibility Framework, 16 Dec 2024 [VERIFY] | R | Notice to old and new contact on contact or security changes (03.2, 11.2); payee name shown before confirming (13.2); customer-set alert threshold (11.2); 24x7 reporting (12.1) |
| 01, 13 | Shared Responsibility Framework (MAS and IMDA) | R | Bank duties: 12-hour cooling-off after a new token or device (13.2), notice on token activation (11.2), real-time outgoing alerts (11.2), 24x7 report and self-service kill switch (12.1, 13.1). A breached duty puts the loss on the bank (12.5) |
| 02, 03 | MAS Notice 626 on AML/CFT for banks | R | CDD before account opening, screening, risk rating, ongoing review cycle (02.5, 03.5); records kept 5 years |
| 02 | Singpass and MyInfo for onboarding and sign-in | M | MyInfo pre-fill is the expected path for citizens, PRs and eligible foreign residents [VERIFY foreigner coverage]; non-MyInfo onboarding needs document and liveness checks |
| 02, 03 | FATCA and CRS (Income Tax Act regulations) | R | Tax residency self-certification at onboarding and on change of circumstances (02.5, 03.5) |
| 03, 11 | Personal Data Protection Act 2012 and Do Not Call provisions | R | Consent with purpose (03.4); marketing checked against DNC registry unless exempt (11.4); breach notice to PDPC within 3 days of assessment [VERIFY] |
| 03, 04, 15 | Banking Act section 47, banking secrecy | R | Customer information to third parties only under the Act's exceptions; staff 360 view access is logged (15.1) |
| 04, 05 | Singapore Deposit Insurance (SDIC), coverage per depositor per member bank [VERIFY current cap, about SGD 100,000] | R | Disclosure on deposit products and statements (05.4) |
| 04 | Protection from Scams Act 2025: police restriction orders on banking transactions [VERIFY commencement] | R | 04.6 must apply an order to every digital channel at once |
| 04 | Dormant accounts and unclaimed moneys under the Banking Act [VERIFY rules] | R | 04.5 dormancy flag, reactivation checks and transfer of unclaimed moneys |
| 05 | Supplementary Retirement Scheme regulations and CPF Investment Scheme rules | R | 05.3 SRS contribution caps and withdrawal penalties come from the scheme, not the bank |
| 06 | FAST, PayNow and GIRO scheme rules (ABS, SCHA, BCS) | R | Scheme caps (FAST SGD 200,000 per transaction [VERIFY]), status enquiry instead of resend, returns and recalls (06.2, 06.4, 14.2) |
| 06 | eDDA for online GIRO arrangements [VERIFY scheme name and status] | M | 06.10 mandate set-up in the app, not by paper form |
| 06 | SGQR and PayNow QR (EMVCo merchant-presented payload) | M | 06.5 decode and validate the payload before payment |
| 06 | Cheque phase-out: corporate cheques end around 2025, retail later [VERIFY dates] | R | 06.12 has little future; see DB-Q-06 |
| 06, 13 | MAS Notice 626 wire transfer rules and targeted financial sanctions | R | Originator and beneficiary data on every transfer; a true sanctions hit freezes, never returns (13.3) |
| 07 | MAS Notice 635 on unsecured credit and credit cards; income thresholds and the borrowing cap across banks via the credit bureau [VERIFY] | R | 07.3 limit increases need income documents and a bureau check; 16.1 likewise |
| 07, 12 | Card scheme dispute rules (Visa, Mastercard) | R (contract) | 12.2 chargeback windows and reason codes come from the scheme, about 120 days from transaction [VERIFY] |
| 10 | Securities and Futures Act, Financial Advisers Act, MAS Notice SFA04-N12 on Specified Investment Products (CKA and CAR) | R | 10.1 must gate complex products; advisory journeys need a licensed representative |
| 12 | EUPG investigation timeline: customer report within 30 days, bank investigates within 21 business days [VERIFY] | R | 12.4 SLA timers and escalation |
| 12, 15 | MAS Guidelines on Fair Dealing and the ABS Code of Consumer Banking Practice; FIDReC as the dispute resolution body | R, M | 15.2 complaint handling with escalation route shown to the customer |
| All | MAS Outsourcing Guidelines and Notice 658 for banks [VERIFY] | R | HORUS as a vendor gives MAS audit access, exit plan and data location disclosure |
| All | No general data localisation rule for banks; data location disclosed and MAS access kept | R | Hosting choice is the bank's; HORUS must run in a Singapore region if the bank asks |

## 7. Coverage summary

Counts are taken from the tables in section 4. Journeys tagged `[B]` are built, `[P]` partly built, `[M]` planned in a committed MVP slice; the rest are not started.

| L1 | L2 | L2 built | L2 partial | L2 planned | L2 not started | Journeys | Journeys built | Journeys partial | Journeys planned | Journeys not started |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 01 Identity and Access Management | 8 | 0 | 4 | 1 | 3 | 26 | 3 | 2 | 3 | 18 |
| 02 Customer Onboarding | 5 | 0 | 0 | 0 | 5 | 17 | 0 | 0 | 0 | 17 |
| 03 Customer Information Management | 5 | 0 | 0 | 0 | 5 | 16 | 0 | 0 | 0 | 16 |
| 04 Account Management | 6 | 0 | 3 | 1 | 2 | 23 | 1 | 3 | 1 | 18 |
| 05 Deposit Management | 4 | 0 | 0 | 0 | 4 | 14 | 0 | 0 | 0 | 14 |
| 06 Payment Management | 15 | 0 | 7 | 3 | 5 | 60 | 2 | 8 | 15 | 35 |
| 07 Card Management | 8 | 0 | 0 | 0 | 8 | 28 | 0 | 0 | 0 | 28 |
| 08 Personal Financial Management | 5 | 0 | 0 | 0 | 5 | 11 | 0 | 0 | 0 | 11 |
| 09 Loyalty and Rewards Management | 6 | 0 | 0 | 0 | 6 | 12 | 0 | 0 | 0 | 12 |
| 10 Wealth Management | 7 | 0 | 0 | 0 | 7 | 18 | 0 | 0 | 0 | 18 |
| 11 Customer Communication Management | 4 | 0 | 2 | 0 | 2 | 12 | 0 | 2 | 2 | 8 |
| 12 Dispute and Scam Case Management | 5 | 0 | 0 | 1 | 4 | 14 | 0 | 0 | 2 | 12 |
| 13 Fraud and Financial Crime Controls | 6 | 0 | 4 | 0 | 2 | 20 | 0 | 10 | 5 | 5 |
| 14 Payment and Ledger Operations | 7 | 0 | 5 | 1 | 1 | 25 | 3 | 2 | 8 | 12 |
| 15 Customer Servicing | 5 | 0 | 0 | 0 | 5 | 13 | 0 | 0 | 0 | 13 |
| 16 Lending Management | 3 | 0 | 0 | 0 | 3 | 7 | 0 | 0 | 0 | 7 |
| **Total** | **99** | **0** | **25** | **7** | **67** | **316** | **9** | **27** | **36** | **244** |

**Headline.** 16 capabilities, 99 sub-capabilities, 316 journeys. No sub-capability is fully built; 25 are partial, 7 planned, 67 not started. Of the journeys, 9 are built, 27 partly built, 36 planned in the MVP and 244 not started. HORUS covers the payment core of a Singapore digital bank and almost nothing around it. Every built journey sits in identity, account information, payments and operations; the MVP plan deepens payments, anti-scam controls and operations. Onboarding, customer information, deposits, cards, PFM, rewards, wealth, servicing and lending have no committed work.

## 8. Changes from the reference landscape

The reference had 12 capabilities, 64 sub-capabilities and 36 journeys, with 52 sub-capabilities waiting for journeys. This model has 16 capabilities, 99 sub-capabilities and 316 journeys. Bank-specific names ("other account at the source bank") are replaced by bank-neutral ones ("same-bank payee").

| Change | Item | Reason |
|---|---|---|
| Renamed and widened | 12 Card Dispute Management to Dispute and Scam Case Management | Singapore scam and unauthorised-payment duties apply to every payment type; a card-only dispute capability leaves PayNow scams without a home |
| Renamed | 12.1 Fraudulent Transaction Reporting to Scam and fraud reporting | Same reason; the report is usually about a scam, not a card |
| Moved | 03.5 Customer Security Preference Management to 01.7 | Security settings belong with identity and step-up, which enforce them |
| Renamed | 01.4 Authentication Token Management to Digital token and device management | Device activation triggers the cooling-off duty; the name should say so |
| Renamed | 06.5 QR Merchant Payment to QR payment | It also covers person-to-person PayNow QR |
| Interpreted | 01.6 Reverse Authentication | Read as "the customer verifies the bank" (caller or message check); confirm with the source |
| Flagged | 06.8 Deferred Payment (EDP) | Overlaps scheduled payment; meaning to confirm (DB-Q-07) |
| Flagged | 06.6 journey "VTS API" | A technical interface, not a customer goal; kept out of the journey list (DB-Q-07) |
| Flagged | 06.9 journey "Add and manage bank list" | Read as staff maintaining the bank list for FAST, so the actor is back office |
| Flagged | 06.12 Electronic Cheque Management | Singapore is phasing out cheques (DB-Q-06) |
| Added L1 | 13 Fraud and Financial Crime Controls | Kill switch, Money Lock, cooling-off, payee name check, screening and AML feed had no home; a Singapore risk team reviews these first |
| Added L1 | 14 Payment and Ledger Operations | Repair, returns, recalls, reconciliation, suspense and audit; a bank cannot run or pass audit without them |
| Added L1 | 15 Customer Servicing | Service staff, complaints and assisted servicing |
| Added L1 | 16 Lending Management (proposed) | The reference pays loan accounts but cannot open or service them (DB-Q-04) |
| Added L2 | 01.8, 02.5, 03.5, 04.5, 04.6, 05.4, 06.14, 06.15, 07.8, 08.5, 10.7, 11.4, 12.3, 12.5 | Staff access, due diligence, KYC refresh, closure, restrictions, interest, receiving money, tracking, card statements, aggregation, insurance, marketing consent, payment disputes and SRF assessment are everyday banking work |
| Filled | All 52 sub-capabilities that had no journeys | Journeys added from Singapore retail practice |

## 9. Open questions for the product owner

Decided by the product owner on 9 Dec 2026 as recommended (D-086 to D-093 in the decision log); DB-Q-03, 04, 05 and 11 stay open.

| Id | Question | Recommendation | Why |
|---|---|---|---|
| DB-Q-01 (decided, D-086) | Retail only, or SME banking too? | Retail only for the next releases; keep the party model able to hold a business party | SME adds entitlements, approval matrices, bulk GIRO and payroll across every payment journey; designing the party model for it now is cheap, building it now is not |
| DB-Q-02 (decided, D-087) | Cards: owned or integrated? | Integrated: the card processor stays the record; HORUS owns the card journeys and passes controls through | Owning cards brings PCI DSS scope, scheme certification and a processor-grade authorisation path, none of which is our differentiator |
| DB-Q-03 | Is wealth (L1 10) in scope? | Out for the next releases; later as journeys over a partner wealth platform | Suitability checks and advice are regulated and the partner usually owns them; demand from the first bank should decide |
| DB-Q-04 | Keep the proposed Lending capability (L1 16)? | Keep it in the model, out of the near-term roadmap; ship "see my loan" and "pay my loan" first | The reference already pays loan accounts, so a bank will expect to see them; origination needs credit scoring and bureau access |
| DB-Q-05 | Which onboarding path first? | Singpass MyInfo first, non-MyInfo onboarding later | MyInfo covers most of the Singapore retail market with verified data and shortest drop-off; document and liveness checks add a partner and a manual review queue |
| DB-Q-06 (decided, D-088) | Drop Electronic Cheque Management (06.12)? | Drop it; keep only "stop a cheque" through the core if a bank asks | Singapore cheques are being phased out [VERIFY dates]; building for them is waste |
| DB-Q-07 (decided, D-089) | What do "Electronic Deferred Payment" and "VTS API" mean at the source bank? | Ask the source; until then merge EDP into scheduled payment (06.7) and treat VTS as an adapter, not a journey | Both look like one bank's product or interface names, not market capabilities |
| DB-Q-08 (decided, D-090) | Where does full transaction history (04.2) come from? | Read from the core through the adapter and enrich with HORUS payment detail; do not copy history into HORUS | The core is the record for every channel's transactions; a copy would drift and need reconciliation |
| DB-Q-09 (decided, D-091) | Notification as a shared service now, or after the MVP as D-051 says? | Keep D-051 for the MVP; make it a shared service before onboarding or cards start | Alerts are SRF duties used by almost every L1; one service gives one delivery record for auditors |
| DB-Q-10 (decided, D-092) | Case management on the HORUS Process Engine or the bank's CRM? | HORUS cases for money and scam cases (12, 13, 14); an adapter to the bank's CRM for general service (15) | Money cases need four eyes, SLA timers and audit tied to the payment; banks already run a CRM for general service |
| DB-Q-11 | How far do PFM (08) and Loyalty (09) go? | Defer both; PFM later through SGFinDex, rewards through the processor or a partner | They add engagement, not bank-grade control, and depend on partner data |
| DB-Q-12 (decided, D-093) | One back-office web app for all staff capabilities? | Yes: one back-office shell with role-based areas for operations, compliance, service and configuration | Staff need one sign-in, one queue model and one audit trail; separate apps multiply access reviews |
