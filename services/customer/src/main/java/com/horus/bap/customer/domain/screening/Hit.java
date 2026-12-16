package com.horus.bap.customer.domain.screening;

import java.util.Map;

/** One match the screening ACL reported for a party, with the run and list versions that found it. */
public record Hit(String partyId, String listId, String entryId, String entryVersion, int score, HitClass hitClass, String runId,
                  Map<String, String> listVersions) {

    public Hit {
        listVersions = Map.copyOf(listVersions);
    }
}
