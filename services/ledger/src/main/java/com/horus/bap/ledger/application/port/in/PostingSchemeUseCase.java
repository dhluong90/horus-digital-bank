package com.horus.bap.ledger.application.port.in;

import com.horus.bap.ledger.domain.model.PostingScheme;
import java.util.List;

/** Per-tenant posting scheme configuration and lookup (W45). */
public interface PostingSchemeUseCase {

    record ConfigurePostingScheme(String tenantId, String scheme, String debitGlCode, String creditGlCode,
                                  String debitCoreAccountId, String creditCoreAccountId) {
    }

    List<PostingScheme> schemesOf(String tenantId);

    PostingScheme configure(ConfigurePostingScheme command);
}
