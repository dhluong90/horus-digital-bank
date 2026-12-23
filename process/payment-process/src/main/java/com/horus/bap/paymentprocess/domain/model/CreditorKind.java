package com.horus.bap.paymentprocess.domain.model;

/** Who the customer pays, which decides what the payment command must carry and what is checked before the process starts. */
public enum CreditorKind {
    /** Another account of the paying customer at this bank: {@code creditorAccountId} only. */
    OWN_ACCOUNT,
    /** An account at another bank: {@code creditorAccount} with the account number, bank code and the name the customer typed. */
    OTHER_BANK_ACCOUNT,
    /** A PayNow proxy or a scanned SGQR: {@code proxyLookupId} from a name check, and {@code qrPayload} for a QR; no account. */
    PROXY,
    /** A registered biller, or the bank's own card or loan: {@code billerCode} and {@code billReference}; no account. */
    BILLER,
    /** An overseas beneficiary on a firm FX quote (M6): {@code creditorAccount} with {@code kind=OVERSEAS}; no account id. */
    OVERSEAS
}
