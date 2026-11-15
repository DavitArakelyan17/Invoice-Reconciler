package com.example.reconciler.engine.rules;

import static com.example.reconciler.engine.model.RuleCodes.CLIENT_ACCOUNT_KNOWN;

import com.example.reconciler.engine.model.SignalGroup;
import java.util.List;
import java.util.Map;

/** The payer's bank account is registered for this client. Identifies the client, not the invoice, hence never "strong". */
public final class AccountRule implements Rule {
    @Override
    public List<RuleResult> evaluate(RuleContext c) {
        String acc = c.payment().bankAccount();
        if (acc != null && c.client().bankAccounts().contains(acc) && c.config().enabled(CLIENT_ACCOUNT_KNOWN)) {
            return List.of(new RuleResult(CLIENT_ACCOUNT_KNOWN, SignalGroup.ACCOUNT,
                    c.config().weight(CLIENT_ACCOUNT_KNOWN), false, Map.of("account", acc)));
        }
        return List.of();
    }
}
