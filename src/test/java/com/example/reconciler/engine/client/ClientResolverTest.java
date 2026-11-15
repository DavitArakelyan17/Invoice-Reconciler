package com.example.reconciler.engine.client;

import static org.junit.jupiter.api.Assertions.*;

import com.example.reconciler.common.Money;
import com.example.reconciler.engine.model.ClientView;
import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.PaymentView;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ClientResolverTest {

    private static final ClientView ACME = new ClientView(1, "Acme Limited", List.of(), Set.of("DE001"));
    private static final ClientView GLOBEX = new ClientView(2, "Globex Corporation", List.of("Globex Corp"), Set.of("FR002"));
    private static final ClientView NORTH1 = new ClientView(3, "Northwind Traders", List.of(), Set.of());
    private static final ClientView NORTH2 = new ClientView(4, "Northwind Trading", List.of(), Set.of());

    private static InvoiceView inv(long id, long client, String no) {
        Money m = Money.of("100.00", "EUR");
        return new InvoiceView(id, client, no, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), m, m);
    }

    private static PaymentView pay(String account, String payer, String ref) {
        Money m = Money.of("100.00", "EUR");
        return new PaymentView(1, null, account, payer, ref, LocalDate.of(2026, 1, 20), m, m);
    }

    private final ClientResolver resolver = new ClientResolver(List.of(ACME, GLOBEX, NORTH1, NORTH2),
            List.of(inv(10, 1, "INV-2026-0001"), inv(20, 2, "INV-2026-0002")));

    @Test
    void byAccount() {
        var r = resolver.resolve(pay("DE001", "whoever", ""));
        assertEquals(1L, r.clientId());
        assertEquals(ClientResolver.Method.ACCOUNT, r.method());
    }

    @Test
    void byInvoiceNumberInReference() {
        var r = resolver.resolve(pay(null, "Some Parent Company", "pay inv 2026 0002 please"));
        assertEquals(2L, r.clientId());
        assertEquals(ClientResolver.Method.REFERENCE, r.method());
    }

    @Test
    void byExactNormalisedName() {
        assertEquals(2L, resolver.resolve(pay(null, "GLOBEX CORP.", "")).clientId());
    }

    @Test
    void conflictingStrongSignalsAreNotGuessed() {
        var r = resolver.resolve(pay("DE001", "Acme", "INV-2026-0002"));
        assertNull(r.clientId());
        assertEquals("CLIENT_CONFLICT", r.reasonCode());
    }

    @Test
    void nearIdenticalClientNamesAreAmbiguousNotGuessed() {
        var r = resolver.resolve(pay(null, "Northwind Trad", "")); // exactly as close to both names
        assertNull(r.clientId());
        assertEquals("AMBIGUOUS_CLIENT", r.reasonCode());
    }

    @Test
    void clearlyCloserNameStillResolves() {
        assertEquals(3L, resolver.resolve(pay(null, "Northwind Trader", "")).clientId());
    }

    @Test
    void unknownPayerIsUnresolved() {
        var r = resolver.resolve(pay(null, "Totally Unknown GmbH", "hello"));
        assertNull(r.clientId());
        assertEquals("CLIENT_UNRESOLVED", r.reasonCode());
    }
}
