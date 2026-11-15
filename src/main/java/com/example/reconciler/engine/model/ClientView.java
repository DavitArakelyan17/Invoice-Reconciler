package com.example.reconciler.engine.model;

import java.util.List;
import java.util.Set;

/** Client master data relevant to matching: names the client is known by and its registered bank accounts. */
public record ClientView(long id, String name, List<String> aliases, Set<String> bankAccounts) {}
