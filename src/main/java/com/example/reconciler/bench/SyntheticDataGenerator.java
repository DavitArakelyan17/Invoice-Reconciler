package com.example.reconciler.bench;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.model.ClientView;
import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.PaymentView;
import java.time.LocalDate;
import java.util.*;

/**
 * Seeded generator of realistic B2B data with controlled match types and deliberately hard cases (sequential invoice numbers,
 * near-identical client names, identical twin invoices, loosely formatted references, wrong currencies, refunds).
 * Same seed + size = byte-identical dataset, which makes evaluation and benchmarks repeatable.
 */
public final class SyntheticDataGenerator {

    private static final String[] ADJ = {"Crimson", "Silver", "Northern", "Rapid", "Blue", "Golden", "Iron", "Solar", "Lunar", "Nordic",
            "Pacific", "Atlantic", "Alpine", "Urban", "Prime", "Vertex", "Zenith", "Apex", "Nova", "Delta", "Omega", "Sigma", "Titan",
            "Falcon", "Eagle", "Cedar", "Maple", "Harbor", "Summit", "Meridian", "Pioneer", "Granite", "Coastal", "Emerald", "Amber",
            "Scarlet", "Cobalt", "Ivory", "Onyx", "Quantum", "Fusion", "Vector", "Orbit", "Helix", "Bright", "Swift", "Noble", "Royal",
            "Grand", "Central", "Eastern", "Western", "Southern", "Global", "United", "Allied", "Premier", "Elite", "Civic", "Rural"};
    private static final String[] NOUN = {"Falcon", "River", "Stone", "Forge", "Bridge", "Field", "Gate", "Peak", "Wave", "Star", "Tree",
            "Hill", "Lake", "Port", "Mill", "Works", "Craft", "Line", "Point", "Park", "Wood", "Brook", "Cliff", "Dale", "Ford", "Glen",
            "Haven", "Isle", "Knoll", "Moor", "Reach", "Shore", "Vale", "Ward", "Yard", "Crest", "Fields", "Gardens", "Hollow", "Ridge"};
    private static final String[] SECTOR = {"Logistics", "Systems", "Foods", "Energy", "Software", "Consulting", "Textiles", "Metals",
            "Pharma", "Media", "Marine", "Aviation", "Builders", "Chemicals", "Analytics", "Robotics", "Trading", "Holdings",
            "Packaging", "Furniture", "Optics", "Motors", "Telecom", "Security", "Agri", "Paper", "Plastics", "Tools", "Labs", "Design"};
    private static final String[] SUFFIX = {"Ltd", "Limited", "GmbH", "Inc", "LLC", "SA", "BV"};
    private static final String[] CURRENCIES = {"EUR", "EUR", "EUR", "USD", "GBP", "EUR", "USD", "GBP", "JPY", "EUR"};

    /** Category weights in percent (sum 100). FX settlement is only generated when includeFx is set. */
    private static final Map<Category, Integer> WEIGHTS = new LinkedHashMap<>();
    static {
        WEIGHTS.put(Category.EXACT_REF, 29);
        WEIGHTS.put(Category.NAME_VARIANT, 12);
        WEIGHTS.put(Category.REF_FORMAT, 10);
        WEIGHTS.put(Category.REF_TYPO, 5);
        WEIGHTS.put(Category.NO_REF_EXACT_AMOUNT, 9);
        WEIGHTS.put(Category.PARTIAL, 5);
        WEIGHTS.put(Category.OVERPAY, 3);
        WEIGHTS.put(Category.MULTI_INVOICE, 5);
        WEIGHTS.put(Category.AMBIGUOUS_TWIN, 4);
        WEIGHTS.put(Category.SIMILAR_CLIENT, 3);
        WEIGHTS.put(Category.THIRD_PARTY, 3);
        WEIGHTS.put(Category.LATE_PAYMENT, 5);
        WEIGHTS.put(Category.WRONG_CURRENCY, 2);
        WEIGHTS.put(Category.NO_MATCH, 4);
        WEIGHTS.put(Category.NEGATIVE, 1);
    }

    /** Fixed demo rates (units of EUR per 1 unit of currency) used by the FX scenario and its provider. */
    public static final Map<String, String> EUR_PER_UNIT = Map.of("USD", "0.92", "GBP", "1.17");

    private final Random rnd;
    private final long seed;
    private final boolean includeFx;
    private long nextInvoiceSeq = 1;
    private long nextPaymentId = 1;
    private long nextInvoiceId = 1;

    public SyntheticDataGenerator(long seed, boolean includeFx) {
        this.seed = seed;
        this.rnd = new Random(seed);
        this.includeFx = includeFx;
    }

    // ------------------------------------------------------------------ generation

    private static final class ClientState {
        ClientView view;
        String currency;
        String account; // may be null: not registered
        List<InvoiceView> invoices = new ArrayList<>();
        Set<Long> used = new HashSet<>();
        String twinOf; // not used for logic, documentation only
    }

    public Dataset generate(int clientCount) {
        List<ClientState> clients = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();
        for (int i = 0; i < clientCount; i++) {
            clients.add(newClient(i + 1, usedNames, null));
        }
        // 3% of clients get a near-identical "twin" (one extra letter in the sector word) as a deliberate name trap
        List<ClientState> twins = new ArrayList<>();
        int twinCount = Math.max(1, clientCount * 3 / 100);
        for (int i = 0; i < twinCount && i < clients.size(); i++) {
            ClientState orig = clients.get(rnd.nextInt(clients.size()));
            String[] t = orig.view.name().split(" ");
            if (t.length < 4) continue;
            String twinName = t[0] + " " + t[1] + " " + t[2] + "s " + t[3];
            if (usedNames.add(twinName.toUpperCase(Locale.ROOT))) {
                ClientState twin = newClientNamed(clients.size() + twins.size() + 1, twinName, orig.currency);
                twins.add(twin);
            }
        }
        List<ClientState> all = new ArrayList<>(clients);
        all.addAll(twins);
        List<InvoiceView> invoices = new ArrayList<>();
        for (ClientState c : all) {
            int n = 1 + rnd.nextInt(5);
            for (int k = 0; k < n; k++) {
                InvoiceView inv = newInvoice(c);
                c.invoices.add(inv);
                invoices.add(inv);
            }
        }
        List<PaymentView> payments = new ArrayList<>();
        Map<Long, Label> labels = new HashMap<>();
        int target = clientCount * 2;
        Map<Category, Integer> weights = new LinkedHashMap<>(WEIGHTS);
        if (includeFx) {
            weights.put(Category.FX_SETTLEMENT, 6);
            weights.put(Category.EXACT_REF, 25);
            weights.remove(Category.WRONG_CURRENCY); // with FX enabled a foreign-currency payment is legitimate, so the label would be undefined
        }
        List<Category> bag = new ArrayList<>();
        weights.forEach((cat, w) -> { for (int i = 0; i < w; i++) bag.add(cat); });
        int guard = 0;
        while (payments.size() < target && guard++ < target * 20) {
            Category cat = bag.get(rnd.nextInt(bag.size()));
            ClientState c = clients.get(rnd.nextInt(clients.size()));
            makePayments(cat, c, twins, payments, labels, invoices);
        }
        return new Dataset(seed, all.stream().map(c -> c.view).toList(), invoices, payments, labels);
    }

    private ClientState newClient(long id, Set<String> usedNames, ClientState unused) {
        String name;
        do {
            name = ADJ[rnd.nextInt(ADJ.length)] + " " + NOUN[rnd.nextInt(NOUN.length)] + " " + SECTOR[rnd.nextInt(SECTOR.length)]
                    + " " + SUFFIX[rnd.nextInt(SUFFIX.length)];
        } while (!usedNames.add(name.toUpperCase(Locale.ROOT)));
        return newClientNamed(id, name, CURRENCIES[rnd.nextInt(CURRENCIES.length)]);
    }

    private ClientState newClientNamed(long id, String name, String currency) {
        ClientState c = new ClientState();
        c.currency = currency;
        c.account = rnd.nextInt(100) < 85 ? "DE" + String.format("%020d", id * 7919L + rnd.nextInt(1000)) : null;
        String[] t = name.split(" ");
        List<String> aliases = new ArrayList<>();
        if (t.length >= 4 && rnd.nextBoolean()) {
            aliases.add(t[0] + " " + t[1]); // short trading name
        }
        c.view = new ClientView(id, name, aliases, c.account == null ? Set.of() : Set.of(c.account));
        return c;
    }

    private InvoiceView newInvoice(ClientState c) {
        long minor = c.currency.equals("JPY") ? 10_000L + rnd.nextInt(5_000_000) : 5_000L + rnd.nextInt(5_000_000);
        if (!c.currency.equals("JPY")) minor = minor / 10 * 10 + rnd.nextInt(10); // keep cents varied
        Money m = Money.ofMinor(minor, Currency.getInstance(c.currency));
        LocalDate issue = LocalDate.of(2026, 1, 1).plusDays(rnd.nextInt(150));
        String no = String.format("INV-2026-%06d", nextInvoiceSeq++);
        return new InvoiceView(nextInvoiceId++, c.view.id(), no, issue, issue.plusDays(30), m, m);
    }

    private Optional<InvoiceView> unusedInvoice(ClientState c) {
        List<InvoiceView> free = c.invoices.stream().filter(i -> !c.used.contains(i.id())).toList();
        return free.isEmpty() ? Optional.empty() : Optional.of(free.get(rnd.nextInt(free.size())));
    }

    // ------------------------------------------------------------------ one category

    private void makePayments(Category cat, ClientState c, List<ClientState> twins, List<PaymentView> out,
                              Map<Long, Label> labels, List<InvoiceView> allInvoices) {
        Optional<InvoiceView> pick = unusedInvoice(c);
        if (pick.isEmpty() && cat != Category.NO_MATCH) {
            return;
        }
        switch (cat) {
            case EXACT_REF -> {
                InvoiceView inv = take(c, pick);
                add(out, labels, cat, inv, c, c.view.name(), exactRef(inv), inv.outstanding(), dueOffset(inv, -8, 8), acc(c, 95));
            }
            case NAME_VARIANT -> {
                InvoiceView inv = take(c, pick);
                add(out, labels, cat, inv, c, nameVariant(c), exactRef(inv), inv.outstanding(), dueOffset(inv, -8, 8), acc(c, 40));
            }
            case REF_FORMAT -> {
                InvoiceView inv = take(c, pick);
                add(out, labels, cat, inv, c, nameVariant(c), looseRef(inv), inv.outstanding(), dueOffset(inv, -8, 8), acc(c, 70));
            }
            case REF_TYPO -> {
                InvoiceView inv = take(c, pick);
                add(out, labels, cat, inv, c, c.view.name(), typoRef(inv), inv.outstanding(), dueOffset(inv, -8, 8), acc(c, 90));
            }
            case NO_REF_EXACT_AMOUNT -> {
                InvoiceView inv = take(c, pick);
                add(out, labels, cat, inv, c, c.view.name(), rnd.nextBoolean() ? "" : "Payment", inv.outstanding(), dueOffset(inv, -8, 8), acc(c, 100));
            }
            case PARTIAL -> {
                InvoiceView inv = take(c, pick);
                long total = inv.outstanding().minorUnits();
                if (total < 1000) return;
                long first = Math.max(1, total * (30 + rnd.nextInt(40)) / 100);
                Currency cur = inv.outstanding().currency();
                add(out, labels, cat, inv, c, c.view.name(), exactRef(inv), Money.ofMinor(first, cur), dueOffset(inv, -8, 8), acc(c, 95));
                add(out, labels, cat, inv, c, c.view.name(), exactRef(inv), Money.ofMinor(total - first, cur), dueOffset(inv, 3, 20), acc(c, 95));
            }
            case OVERPAY -> {
                InvoiceView inv = take(c, pick);
                long total = inv.outstanding().minorUnits();
                Money paid = Money.ofMinor(total + Math.max(1, total / 10), inv.outstanding().currency());
                add(out, labels, cat, inv, c, c.view.name(), exactRef(inv), paid, dueOffset(inv, -8, 8), acc(c, 95));
            }
            case MULTI_INVOICE -> {
                List<InvoiceView> free = c.invoices.stream().filter(i -> !c.used.contains(i.id())).toList();
                if (free.size() < 2) return;
                InvoiceView a = free.get(0), b = free.get(1);
                c.used.add(a.id());
                c.used.add(b.id());
                Money sum = a.outstanding().plus(b.outstanding());
                long id = nextPaymentId++;
                LocalDate d = a.dueDate().plusDays(rnd.nextInt(10));
                out.add(new PaymentView(id, null, acc(c, 95), c.view.name(), a.invoiceNo() + " + " + b.invoiceNo(), d, sum, sum));
                labels.put(id, new Label(cat, Set.of(a.id(), b.id())));
            }
            case AMBIGUOUS_TWIN -> {
                InvoiceView inv = take(c, pick);
                // create an identical twin invoice for the same client (same amount, same dates) so amount+date cannot decide
                InvoiceView twin = new InvoiceView(nextInvoiceId++, c.view.id(), String.format("INV-2026-%06d", nextInvoiceSeq++),
                        inv.issueDate(), inv.dueDate(), inv.original(), inv.original());
                c.invoices.add(twin);
                allInvoices.add(twin);
                c.used.add(twin.id()); // the payer paid only the first one; the twin stays open
                add(out, labels, cat, inv, c, c.view.name(), "", inv.outstanding(), dueOffset(inv, -8, 8), acc(c, 100));
            }
            case SIMILAR_CLIENT -> {
                InvoiceView inv = take(c, pick);
                String name = typo(c.view.name());
                add(out, labels, cat, inv, c, name, "", inv.outstanding(), dueOffset(inv, -8, 8), null);
            }
            case THIRD_PARTY -> {
                InvoiceView inv = take(c, pick);
                String payer = ADJ[rnd.nextInt(ADJ.length)] + " Treasury Services " + SUFFIX[rnd.nextInt(SUFFIX.length)];
                add(out, labels, cat, inv, c, payer, exactRef(inv), inv.outstanding(), dueOffset(inv, -8, 8), "XX" + (100000 + rnd.nextInt(899999)));
            }
            case LATE_PAYMENT -> {
                InvoiceView inv = take(c, pick);
                add(out, labels, cat, inv, c, c.view.name(), exactRef(inv), inv.outstanding(), dueOffset(inv, 45, 90), acc(c, 95));
            }
            case WRONG_CURRENCY -> {
                InvoiceView inv = take(c, pick);
                String other = inv.outstanding().currency().getCurrencyCode().equals("USD") ? "GBP" : "USD";
                Money m = Money.ofMinor(inv.outstanding().minorUnits(), Currency.getInstance(other));
                if (!c.currency.equals("JPY") && other.equals("JPY")) return;
                long id = nextPaymentId++;
                out.add(new PaymentView(id, null, acc(c, 95), c.view.name(), exactRef(inv), dueOffset(inv, -5, 5), m, m));
                labels.put(id, new Label(cat, Set.of())); // must never be posted: no FX policy in this scenario
                c.used.remove(inv.id());
            }
            case NO_MATCH -> {
                long id = nextPaymentId++;
                Money m = Money.ofMinor(5_000L + rnd.nextInt(2_000_000), Currency.getInstance("EUR"));
                String payer = "Zeta " + NOUN[rnd.nextInt(NOUN.length)] + " Unknown " + SUFFIX[rnd.nextInt(SUFFIX.length)];
                out.add(new PaymentView(id, null, "XX" + (100000 + rnd.nextInt(899999)), payer, rnd.nextBoolean() ? "SALARY OCT" : "ORDER " + (1000 + rnd.nextInt(8999)),
                        LocalDate.of(2026, 1, 1).plusDays(rnd.nextInt(200)), m, m));
                labels.put(id, new Label(cat, Set.of()));
            }
            case NEGATIVE -> {
                long id = nextPaymentId++;
                Money m = Money.ofMinor(-(5_000L + rnd.nextInt(100_000)), Currency.getInstance(c.currency));
                out.add(new PaymentView(id, null, acc(c, 100), c.view.name(), "REFUND", LocalDate.of(2026, 3, 1).plusDays(rnd.nextInt(100)), m, m));
                labels.put(id, new Label(cat, Set.of()));
            }
            case FX_SETTLEMENT -> {
                InvoiceView inv = take(c, pick);
                if (!inv.outstanding().currency().getCurrencyCode().equals("EUR")) { c.used.remove(inv.id()); return; }
                String foreign = rnd.nextBoolean() ? "USD" : "GBP";
                java.math.BigDecimal rate = new java.math.BigDecimal(EUR_PER_UNIT.get(foreign));
                java.math.BigDecimal base = inv.outstanding().amount().divide(rate, 2, java.math.RoundingMode.HALF_EVEN);
                java.math.BigDecimal noise = java.math.BigDecimal.valueOf(1000 + rnd.nextInt(30) - 15, 3); // +-1.5% bank spread
                Money m = Money.ofRounded(base.multiply(noise), Currency.getInstance(foreign));
                long id = nextPaymentId++;
                out.add(new PaymentView(id, null, acc(c, 95), c.view.name(), exactRef(inv), dueOffset(inv, -5, 5), m, m));
                labels.put(id, new Label(cat, Set.of(inv.id())));
            }
            default -> throw new IllegalStateException();
        }
    }

    private InvoiceView take(ClientState c, Optional<InvoiceView> pick) {
        InvoiceView inv = pick.orElseThrow();
        c.used.add(inv.id());
        return inv;
    }

    private void add(List<PaymentView> out, Map<Long, Label> labels, Category cat, InvoiceView inv, ClientState c, String payer,
                     String ref, Money amount, LocalDate date, String account) {
        long id = nextPaymentId++;
        out.add(new PaymentView(id, null, account, payer, ref, date, amount, amount));
        labels.put(id, new Label(cat, Set.of(inv.id())));
    }

    private String acc(ClientState c, int pctWhenRegistered) {
        return c.account != null && rnd.nextInt(100) < pctWhenRegistered ? c.account : null;
    }

    private LocalDate dueOffset(InvoiceView inv, int from, int to) {
        return inv.dueDate().plusDays(from + rnd.nextInt(to - from + 1));
    }

    // ------------------------------------------------------------------ text variation

    private String exactRef(InvoiceView inv) {
        return switch (rnd.nextInt(4)) {
            case 0 -> inv.invoiceNo();
            case 1 -> "Payment for " + inv.invoiceNo();
            case 2 -> "Invoice " + inv.invoiceNo() + " thank you";
            default -> inv.invoiceNo().toLowerCase(Locale.ROOT) + " ref";
        };
    }

    private String looseRef(InvoiceView inv) {
        String digits = inv.invoiceNo().replace("INV-", "").replace("-", "");
        return switch (rnd.nextInt(4)) {
            case 0 -> "inv " + digits.substring(0, 4) + " " + digits.substring(4);
            case 1 -> "Rechnung " + digits;
            case 2 -> "RE " + digits.substring(0, 4) + "/" + digits.substring(4);
            default -> "invoice no. " + digits;
        };
    }

    private String typoRef(InvoiceView inv) {
        char[] ch = inv.invoiceNo().toCharArray();
        int pos = ch.length - 1 - rnd.nextInt(4);
        ch[pos] = (char) ('0' + (ch[pos] - '0' + 1 + rnd.nextInt(8)) % 10);
        return new String(ch);
    }

    private String nameVariant(ClientState c) {
        String name = c.view.name();
        String[] t = name.split(" ");
        return switch (rnd.nextInt(5)) {
            case 0 -> name.toUpperCase(Locale.ROOT) + ".";
            case 1 -> t.length >= 4 ? t[0] + " " + t[1] + " " + t[2] : name;
            case 2 -> t.length >= 4 ? t[1] + " " + t[0] + " " + t[2] + " " + t[3] : name;
            case 3 -> typo(name);
            default -> c.view.aliases().isEmpty() ? name.toLowerCase(Locale.ROOT) : c.view.aliases().get(0);
        };
    }

    private String typo(String s) {
        String[] t = s.split(" ");
        for (int tries = 0; tries < 6; tries++) {
            int i = rnd.nextInt(t.length);
            if (t[i].length() >= 6) {
                char[] ch = t[i].toCharArray();
                int p = 1 + rnd.nextInt(ch.length - 3);
                char tmp = ch[p]; ch[p] = ch[p + 1]; ch[p + 1] = tmp;
                t[i] = new String(ch);
                break;
            }
        }
        return String.join(" ", t);
    }
}
