package com.example.reconciler.imports;

import com.example.reconciler.common.CurrencyUnits;
import com.example.reconciler.common.Money;
import com.example.reconciler.engine.normalize.ReferenceNormalizer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Strict CSV parser/validator for bank statements. Header (required, exact order):
 *   statement_account,bank_txn_id,booking_date,value_date,amount,currency,payer_account,payer_name,reference
 * Dates are ISO (yyyy-MM-dd); amounts are plain decimals with '.' and AT MOST the currency's minor-unit digits (never rounded).
 * Invalid rows are not repaired: they are rejected with a reason and kept in staging.
 */
public final class BankCsvParser {

    public static final String HEADER = "statement_account,bank_txn_id,booking_date,value_date,amount,currency,payer_account,payer_name,reference";
    private static final Pattern PLAIN_DECIMAL = Pattern.compile("-?[0-9]{1,15}(\\.[0-9]{1,6})?");

    /** Either row != null (valid) or rejectReason != null. */
    public record Parsed(int lineNo, String rawLine, BankRow row, String rejectReason) {
        public boolean valid() { return row != null; }
    }

    private final ReferenceNormalizer refs = new ReferenceNormalizer();

    public List<Parsed> parse(String content) {
        List<Parsed> out = new ArrayList<>();
        String[] lines = content.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        if (lines.length == 0 || !lines[0].trim().equalsIgnoreCase(HEADER)) {
            throw new IllegalArgumentException("Unexpected header. Expected: " + HEADER);
        }
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank()) continue;
            out.add(parseLine(i + 1, line));
        }
        return out;
    }

    Parsed parseLine(int lineNo, String line) {
        List<String> f;
        try {
            f = splitCsv(line);
        } catch (IllegalArgumentException e) {
            return reject(lineNo, line, e.getMessage());
        }
        if (f.size() != 9) {
            return reject(lineNo, line, "Expected 9 columns but found " + f.size());
        }
        String account = f.get(0).trim(), txnId = f.get(1).trim();
        if (account.isEmpty() || account.length() > 64) return reject(lineNo, line, "statement_account missing or too long");
        if (txnId.isEmpty() || txnId.length() > 64) return reject(lineNo, line, "bank_txn_id missing or too long");
        LocalDate booking, value;
        try {
            booking = LocalDate.parse(f.get(2).trim());
            value = LocalDate.parse(f.get(3).trim());
        } catch (DateTimeParseException e) {
            return reject(lineNo, line, "Invalid date (expected yyyy-MM-dd)");
        }
        String amountText = f.get(4).trim();
        if (!PLAIN_DECIMAL.matcher(amountText).matches()) return reject(lineNo, line, "Invalid amount '" + amountText + "'");
        Money amount;
        try {
            amount = Money.of(amountText, f.get(5).trim());
        } catch (ArithmeticException e) {
            return reject(lineNo, line, "Too many decimal places for currency " + f.get(5).trim());
        } catch (IllegalArgumentException e) {
            return reject(lineNo, line, e.getMessage());
        }
        if (amount.isZero()) return reject(lineNo, line, "Amount is zero");
        String payerAccount = blankToNull(f.get(6)), payerName = blankToNull(f.get(7)), reference = blankToNull(f.get(8));
        if (payerName != null && payerName.length() > 255) return reject(lineNo, line, "payer_name too long");
        if (payerAccount != null && payerAccount.length() > 64) return reject(lineNo, line, "payer_account too long");
        if (reference != null && reference.length() > 512) return reject(lineNo, line, "reference too long");
        String hash = contentHash(account, payerAccount, amount, value, reference);
        return new Parsed(lineNo, line, new BankRow(lineNo, account, txnId, booking, value, amount, payerAccount, payerName, reference, hash), null);
    }

    /**
     * Fingerprint of the economic content WITHOUT the bank's own transaction id: the same payment re-exported under a new id
     * produces the same hash and is flagged as a suspected duplicate.
     */
    String contentHash(String statementAccount, String payerAccount, Money amount, LocalDate valueDate, String reference) {
        String text = String.join("|", statementAccount, payerAccount == null ? "" : payerAccount,
                Long.toString(amount.minorUnits()), amount.currency().getCurrencyCode(), valueDate.toString(),
                refs.normalize(reference));
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** RFC 4180 style: quoted fields may contain commas and doubled quotes. */
    static List<String> splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; } else quoted = false;
                } else cur.append(c);
            } else if (c == '"' && cur.length() == 0) {
                quoted = true;
            } else if (c == ',') {
                out.add(cur.toString());
                cur.setLength(0);
            } else cur.append(c);
        }
        if (quoted) throw new IllegalArgumentException("Unterminated quote");
        out.add(cur.toString());
        return out;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static Parsed reject(int lineNo, String line, String reason) {
        return new Parsed(lineNo, line, null, reason);
    }

    static boolean knownCurrency(String code) {
        try { CurrencyUnits.parse(code); return true; } catch (IllegalArgumentException e) { return false; }
    }
}
