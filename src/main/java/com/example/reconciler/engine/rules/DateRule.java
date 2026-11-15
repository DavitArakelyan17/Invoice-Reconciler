package com.example.reconciler.engine.rules;

import static com.example.reconciler.engine.model.RuleCodes.*;

import com.example.reconciler.engine.model.InvoiceView;
import com.example.reconciler.engine.model.SignalGroup;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/** Payment timing: in window [issue, due + grace] scores; before issue date is suspicious (penalty); later than grace is a mild penalty. */
public final class DateRule implements Rule {
    @Override
    public List<RuleResult> evaluate(RuleContext c) {
        LocalDate v = c.payment().valueDate();
        InvoiceView inv = c.candidate().invoice();
        if (v == null) {
            return List.of();
        }
        long daysAfterDue = ChronoUnit.DAYS.between(inv.dueDate(), v);
        Map<String, String> d = Map.of("valueDate", v.toString(), "issueDate", inv.issueDate().toString(),
                "dueDate", inv.dueDate().toString(), "daysAfterDue", Long.toString(daysAfterDue));
        if (v.isBefore(inv.issueDate())) {
            return c.config().enabled(DATE_BEFORE_ISSUE)
                    ? List.of(new RuleResult(DATE_BEFORE_ISSUE, SignalGroup.DATE, c.config().weight(DATE_BEFORE_ISSUE), false, d))
                    : List.of();
        }
        if (daysAfterDue <= c.config().dueGraceDays()) {
            return c.config().enabled(DATE_IN_WINDOW)
                    ? List.of(new RuleResult(DATE_IN_WINDOW, SignalGroup.DATE, c.config().weight(DATE_IN_WINDOW), false, d))
                    : List.of();
        }
        return c.config().enabled(DATE_LATE)
                ? List.of(new RuleResult(DATE_LATE, SignalGroup.DATE, c.config().weight(DATE_LATE), false, d))
                : List.of();
    }
}
