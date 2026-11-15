package com.example.reconciler.engine.client;

import static com.example.reconciler.engine.model.RuleCodes.*;

import com.example.reconciler.engine.model.ClientView;
import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.PaymentView;
import com.example.reconciler.engine.normalize.NameNormalizer;
import com.example.reconciler.engine.normalize.ReferenceNormalizer;
import com.example.reconciler.engine.similarity.TokenSetSimilarity;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Step 1 of reconciliation: which client does this payment belong to? Independent signals, strongest first:
 * registered bank account, invoice number in the reference, exact normalised name, very similar name.
 * Two strong signals pointing at DIFFERENT clients are a conflict -> unresolved (human decides), never a guess.
 * Lookups are hash-based, so the cost per payment is O(1); only the last-resort fuzzy name scan is O(C).
 */
public final class ClientResolver {

    public enum Method { ACCOUNT, REFERENCE, NAME_EXACT, NAME_FUZZY }

    /** clientId == null means unresolved; reasonCode then says why (CLIENT_UNRESOLVED / AMBIGUOUS_CLIENT / CLIENT_CONFLICT). */
    public record Resolution(Long clientId, Method method, String reasonCode) {
        public boolean resolved() { return clientId != null; }
    }

    private static final double FUZZY_MIN = 0.95;
    private static final double FUZZY_GAP = 0.03;
    private static final Pattern DIGIT_RUN = Pattern.compile("[0-9]{" + ReferenceNormalizer.MIN_NUMERIC_CORE_LENGTH + ",}");

    private final NameNormalizer names = new NameNormalizer();
    private final ReferenceNormalizer refs = new ReferenceNormalizer();
    private final Map<String, Set<Long>> accountToClients = new HashMap<>();
    private final Map<String, Set<Long>> nameKeyToClients = new HashMap<>();
    private final Map<String, List<InvoiceView>> coreToInvoices = new HashMap<>();
    // fuzzy name search is BLOCKED by an inverted token index: only clients sharing a rare token with the payer are compared
    private final List<Long> entryClient = new ArrayList<>();
    private final List<List<String>> entryTokens = new ArrayList<>();
    private final Map<String, List<Integer>> tokenPostings = new HashMap<>();

    public ClientResolver(Collection<ClientView> clients, Collection<InvoiceView> openInvoices) {
        for (ClientView c : clients) {
            for (String acc : c.bankAccounts()) {
                accountToClients.computeIfAbsent(acc, k -> new HashSet<>()).add(c.id());
            }
            List<String> all = new ArrayList<>(c.aliases());
            all.add(c.name());
            for (String n : all) {
                List<String> tokens = names.tokens(n);
                if (!tokens.isEmpty()) {
                    nameKeyToClients.computeIfAbsent(String.join(" ", tokens), k -> new HashSet<>()).add(c.id());
                    int entry = entryClient.size();
                    entryClient.add(c.id());
                    entryTokens.add(tokens);
                    for (String t : new HashSet<>(tokens)) {
                        tokenPostings.computeIfAbsent(t, k -> new ArrayList<>()).add(entry);
                    }
                }
            }
        }
        for (InvoiceView inv : openInvoices) {
            String core = refs.numericCore(inv.invoiceNo());
            if (core.length() >= ReferenceNormalizer.MIN_NUMERIC_CORE_LENGTH) {
                coreToInvoices.computeIfAbsent(core, k -> new ArrayList<>()).add(inv);
            }
        }
    }

    public Resolution resolve(PaymentView p) {
        Set<Long> byAccount = p.bankAccount() == null ? Set.of() : accountToClients.getOrDefault(p.bankAccount(), Set.of());
        Set<Long> byRef = clientsMentionedInReference(p.reference());

        Set<Long> strong = new HashSet<>(byAccount);
        strong.addAll(byRef);
        if (strong.size() > 1) {
            boolean accountAmbiguous = byAccount.size() > 1;
            return new Resolution(null, null, accountAmbiguous || byRef.size() > 1 ? AMBIGUOUS_CLIENT : CLIENT_CONFLICT);
        }
        if (strong.size() == 1) {
            long id = strong.iterator().next();
            return new Resolution(id, byAccount.contains(id) ? Method.ACCOUNT : Method.REFERENCE, null);
        }
        List<String> tokens = names.tokens(p.payerName());
        if (tokens.isEmpty()) {
            return new Resolution(null, null, CLIENT_UNRESOLVED);
        }
        Set<Long> exact = nameKeyToClients.getOrDefault(String.join(" ", tokens), Set.of());
        if (exact.size() == 1) {
            return new Resolution(exact.iterator().next(), Method.NAME_EXACT, null);
        }
        if (exact.size() > 1) {
            return new Resolution(null, null, AMBIGUOUS_CLIENT);
        }
        double best = 0, second = 0;
        Long bestId = null;
        Map<Long, Double> perClient = new HashMap<>();
        for (int entry : fuzzyCandidates(tokens)) {
            double s = TokenSetSimilarity.similarity(tokens, entryTokens.get(entry));
            perClient.merge(entryClient.get(entry), s, Math::max);
        }
        for (Map.Entry<Long, Double> e : perClient.entrySet()) {
            if (e.getValue() > best) {
                second = best;
                best = e.getValue();
                bestId = e.getKey();
            } else if (e.getValue() > second) {
                second = e.getValue();
            }
        }
        if (bestId != null && best >= FUZZY_MIN) {
            return best - second >= FUZZY_GAP
                    ? new Resolution(bestId, Method.NAME_FUZZY, null)
                    : new Resolution(null, null, AMBIGUOUS_CLIENT);
        }
        return new Resolution(null, null, CLIENT_UNRESOLVED);
    }

    /**
     * Blocking for the fuzzy name search: take the payer's rarest token that exists in the index (a misspelt token is simply
     * absent, so typos fall through to the next token) and compare only against names containing it. If that list is tiny,
     * the next rarest token is added as a second chance. Cost per payment: O(posting size) instead of O(clients).
     */
    private List<Integer> fuzzyCandidates(List<String> payerTokens) {
        List<List<Integer>> lists = new ArrayList<>();
        for (String t : new HashSet<>(payerTokens)) {
            List<Integer> posting = tokenPostings.get(t);
            if (posting != null) lists.add(posting);
        }
        lists.sort(Comparator.comparingInt(List::size));
        Set<Integer> out = new LinkedHashSet<>();
        for (int i = 0; i < lists.size() && i < 2; i++) {
            out.addAll(lists.get(i));
            if (out.size() >= 3) break;
        }
        return new ArrayList<>(out);
    }

    private Set<Long> clientsMentionedInReference(String reference) {
        Set<Long> out = new HashSet<>();
        Matcher m = DIGIT_RUN.matcher(refs.canonicalKey(reference));
        while (m.find()) {
            for (InvoiceView inv : coreToInvoices.getOrDefault(m.group(), List.of())) {
                if (refs.mentions(reference, inv.invoiceNo()) != ReferenceNormalizer.Mention.NONE) {
                    out.add(inv.clientId());
                }
            }
        }
        return out;
    }
}
