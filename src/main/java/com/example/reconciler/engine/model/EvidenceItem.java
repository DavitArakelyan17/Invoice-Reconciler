package com.example.reconciler.engine.model;

import java.util.Map;

/** One fired rule for one candidate invoice, with the concrete inputs (similarity values, differences...). */
public record EvidenceItem(long invoiceId, String ruleCode, int points, Map<String, String> detail) {}
