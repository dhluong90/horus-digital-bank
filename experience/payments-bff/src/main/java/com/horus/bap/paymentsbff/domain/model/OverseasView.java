package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The beneficiary abroad as the customer sees it: the country, the bank, the name and the account number masked by the process, the
 * quote and the credit amount. Nothing here is secret and nothing clear is ever read by the BFF.
 *
 * <p>{@link #caseVersion} names this view together with the order it belongs to. The app sends it back when it asks to sign, and the
 * BFF compares it with the view it has just read, so a customer never signs something other than what they confirmed (409 CASE_CHANGED).
 * It is a plain digest of what the customer sees, not of the creditor binding, and carries no secret. It is a staleness token only,
 * never an authorisation control: it is unkeyed and truncated, and what protects the money is the keyed creditor reference the server
 * derives from the stored order.
 */
public record OverseasView(String country, String bank, String nameMasked, String accountMasked, String quoteId, Money creditAmount) {

    public String caseVersion(String paymentId, String type, Money debit) {
        String text = String.join("\n", n(paymentId), n(type), debit.currency().getCurrencyCode(), Long.toString(debit.minorUnits()), n(country),
                n(bank), n(nameMasked), n(accountMasked), n(quoteId),
                creditAmount == null ? "" : creditAmount.currency().getCurrencyCode() + " " + creditAmount.minorUnits());
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the sheet shows as the payee: "S*** K*** ***9012, US". */
    public String payeeLine() {
        String line = String.join(" ", n(nameMasked), n(accountMasked)).trim();
        line = country == null ? line : line + ", " + country;
        return line.length() > 140 ? line.substring(0, 140) : line;
    }

    private static String n(String s) {
        return s == null ? "" : s;
    }
}
