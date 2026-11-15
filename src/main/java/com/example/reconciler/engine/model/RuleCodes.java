package com.example.reconciler.engine.model;

/** Controlled vocabulary of rule codes and reason codes (the project's "ontology" vocabulary). */
public final class RuleCodes {
    private RuleCodes() {}

    // scoring rules
    public static final String REF_INVOICE_NO_EXACT = "REF_INVOICE_NO_EXACT";
    public static final String REF_INVOICE_NUMERIC_CORE = "REF_INVOICE_NUMERIC_CORE";
    public static final String REF_INVOICE_NO_NEAR = "REF_INVOICE_NO_NEAR";
    public static final String CLIENT_ACCOUNT_KNOWN = "CLIENT_ACCOUNT_KNOWN";
    public static final String AMOUNT_EXACT = "AMOUNT_EXACT";
    public static final String AMOUNT_PARTIAL = "AMOUNT_PARTIAL";
    public static final String AMOUNT_FX_WITHIN_TOLERANCE = "AMOUNT_FX_WITHIN_TOLERANCE";
    public static final String NAME_EXACT_NORM = "NAME_EXACT_NORM";
    public static final String NAME_FUZZY = "NAME_FUZZY";
    public static final String DATE_IN_WINDOW = "DATE_IN_WINDOW";
    public static final String DATE_BEFORE_ISSUE = "DATE_BEFORE_ISSUE";
    public static final String DATE_LATE = "DATE_LATE";

    // informational / decision reason codes
    public static final String AMOUNT_EXCEEDS_OUTSTANDING = "AMOUNT_EXCEEDS_OUTSTANDING";
    public static final String NO_CANDIDATE = "NO_CANDIDATE";
    public static final String LOW_SCORE = "LOW_SCORE";
    public static final String BELOW_AUTO_THRESHOLD = "BELOW_AUTO_THRESHOLD";
    public static final String INSUFFICIENT_INDEPENDENT_SIGNALS = "INSUFFICIENT_INDEPENDENT_SIGNALS";
    public static final String NO_STRONG_SIGNAL = "NO_STRONG_SIGNAL";
    public static final String AMBIGUOUS_CANDIDATES = "AMBIGUOUS_CANDIDATES";
    public static final String CONFLICTING_EVIDENCE = "CONFLICTING_EVIDENCE";
    public static final String CURRENCY_MISMATCH = "CURRENCY_MISMATCH";
    public static final String NEGATIVE_AMOUNT = "NEGATIVE_AMOUNT";
    public static final String CANDIDATE_CAP_HIT = "CANDIDATE_CAP_HIT";
    public static final String MULTI_INVOICE_SUBSET = "MULTI_INVOICE_SUBSET";
    public static final String MULTI_INVOICE_PROPOSAL = "MULTI_INVOICE_PROPOSAL";
    public static final String MULTI_INVOICE_AMBIGUOUS = "MULTI_INVOICE_AMBIGUOUS";
    public static final String FX_OVERPAYMENT = "FX_OVERPAYMENT";
    public static final String FX_AMOUNT_MISMATCH = "FX_AMOUNT_MISMATCH";
    public static final String FX_RATE_MISSING = "FX_RATE_MISSING";
    public static final String FX_DIFFERENCE_WITHIN_TOLERANCE = "FX_DIFFERENCE_WITHIN_TOLERANCE";
    public static final String CLIENT_UNRESOLVED = "CLIENT_UNRESOLVED";
    public static final String AMBIGUOUS_CLIENT = "AMBIGUOUS_CLIENT";
    public static final String CLIENT_CONFLICT = "CLIENT_CONFLICT";
    public static final String ALLOCATION_CONFLICT = "ALLOCATION_CONFLICT";
    public static final String ENGINE_ERROR = "ENGINE_ERROR";
}
