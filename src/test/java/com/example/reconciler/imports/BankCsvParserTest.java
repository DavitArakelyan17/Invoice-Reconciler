package com.example.reconciler.imports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class BankCsvParserTest {

    private final BankCsvParser parser = new BankCsvParser();
    private static final String H = BankCsvParser.HEADER + "\n";

    @Test
    void parsesValidRowIncludingQuotedFields() {
        var rows = parser.parse(H + "ACC1,T1,2026-02-01,2026-02-02,1250.50,EUR,DE001,\"ACME, Ltd.\",\"Payment \"\"INV-1\"\"\"\n");
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).valid());
        assertEquals("ACME, Ltd.", rows.get(0).row().payerName());
        assertEquals("Payment \"INV-1\"", rows.get(0).row().reference());
        assertEquals(125050L, rows.get(0).row().amount().minorUnits());
    }

    @Test
    void rejectsBadRowsWithReasonAndKeepsGoodOnes() {
        var rows = parser.parse(H
                + "ACC1,T1,2026-02-01,2026-02-02,10.001,EUR,,X,ref\n"      // too many decimals
                + "ACC1,T2,2026-02-01,2026-02-02,10.00,XYZ,,X,ref\n"       // unknown currency
                + "ACC1,T3,2026-13-01,2026-02-02,10.00,EUR,,X,ref\n"       // bad date
                + "ACC1,T4,2026-02-01,2026-02-02,1e3,EUR,,X,ref\n"         // exponent notation
                + "ACC1,T5,2026-02-01,2026-02-02,0.00,EUR,,X,ref\n"        // zero
                + "ACC1,T6,2026-02-01,2026-02-02,10,EUR,,X\n"              // wrong column count
                + "ACC1,T7,2026-02-01,2026-02-02,10,JPY,,X,ok\n"           // valid JPY
                + "ACC1,T8,2026-02-01,2026-02-02,-5.00,EUR,,X,refund\n");  // negative is accepted (engine routes it to review)
        assertEquals(8, rows.size());
        for (int i = 0; i < 6; i++) assertFalse(rows.get(i).valid(), "line " + i);
        assertTrue(rows.get(6).valid());
        assertTrue(rows.get(7).valid());
        assertNotNull(rows.get(0).rejectReason());
    }

    @Test
    void headerIsEnforced() {
        assertThrows(IllegalArgumentException.class, () -> parser.parse("a,b,c\n1,2,3\n"));
    }

    @Test
    void sameEconomicContentWithDifferentTxnIdHasSameHash() {
        var a = parser.parse(H + "ACC1,T1,2026-02-01,2026-02-02,10.00,EUR,DE1,X,INV-1\n").get(0).row();
        var b = parser.parse(H + "ACC1,T2,2026-02-01,2026-02-02,10.00,EUR,DE1,X,inv 1\n").get(0).row();
        var c = parser.parse(H + "ACC1,T3,2026-02-01,2026-02-02,10.01,EUR,DE1,X,INV-1\n").get(0).row();
        assertEquals(a.contentHash(), b.contentHash());
        assertFalse(a.contentHash().equals(c.contentHash()));
    }

    @Test
    void blankLinesAreIgnored() {
        List<BankCsvParser.Parsed> rows = parser.parse(H + "\n\nACC1,T1,2026-02-01,2026-02-02,10.00,EUR,,X,ref\n\n");
        assertEquals(1, rows.size());
    }
}
