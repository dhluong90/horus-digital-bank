package com.horus.bap.ledger.application.service;

public class UnmappedPostingScheme extends RuntimeException {
    public UnmappedPostingScheme(String scheme, String tenantId) {
        super("Posting scheme '" + scheme + "' is not mapped for tenant " + tenantId);
    }
}
