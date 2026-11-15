package com.example.reconciler.imports;

import static com.example.reconciler.JobTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.reconciler.AbstractPostgresIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class BankImportIT extends AbstractPostgresIT {

    @Autowired JdbcTemplate jdbc;
    @Autowired BankImportService imports;

    private static String row(String id, String amount, String ccy, String ref) {
        return "IMP1," + id + ",2026-10-20,2026-10-20," + amount + "," + ccy + ",DE0011,Some Payer GmbH," + ref + "\n";
    }

    @Test
    void validRowsAreStoredAndBadRowsAreRejectedWithReasons() {
        String csv = BANK_HEADER + "\n"
                + row("a1", "10.00", "EUR", "ref one")
                + row("a2", "10.005", "EUR", "too many decimals")
                + row("a3", "10.00", "XXZ", "bad currency")
                + row("a4", "abc", "EUR", "bad amount");
        BankImportService.Summary s = importCsv(imports, csv, "mixed.csv");
        assertThat(s.accepted()).isEqualTo(1);
        assertThat(s.rejected()).isEqualTo(3);
        assertThat(count(jdbc, "SELECT count(*) FROM bank_transaction WHERE statement_account = 'IMP1' AND bank_txn_id = 'a1'")).isEqualTo(1);
        assertThat(count(jdbc, "SELECT count(*) FROM bank_transaction_staging WHERE batch_id = ? AND parse_status = 'REJECTED' AND reject_reason IS NOT NULL", s.batchId())).isEqualTo(3);
    }

    @Test
    void sameBankTxnIdInADifferentFileIsADuplicateNotANewPayment() {
        importCsv(imports, BANK_HEADER + "\n" + row("d1", "20.00", "EUR", "first"), "d-one.csv");
        BankImportService.Summary s = importCsv(imports, BANK_HEADER + "\n" + row("d1", "20.00", "EUR", "first") + row("d2", "21.00", "EUR", "second"), "d-two.csv");
        assertThat(s.accepted()).isEqualTo(1);
        assertThat(s.duplicates()).isEqualTo(1);
        assertThat(count(jdbc, "SELECT count(*) FROM bank_transaction WHERE statement_account = 'IMP1' AND bank_txn_id IN ('d1','d2')")).isEqualTo(2);
    }

    @Test
    void unknownHeaderIsRefusedAsAWhole() {
        assertThatThrownBy(() -> importCsv(imports, "foo,bar\n1,2\n", "bad-header.csv")).isInstanceOf(IllegalArgumentException.class);
    }
}
