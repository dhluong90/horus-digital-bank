package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.OverseasCreditors;
import com.horus.bap.paymentprocess.domain.model.OverseasCreditor;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import java.util.Map;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Keeps the overseas creditor of a case as JSON in the case's sealed attribute. */
public class JsonOverseasCreditors implements OverseasCreditors {

    private static final TypeReference<Map<String, Object>> TYPE = new TypeReference<>() {};

    private final CaseStore cases;
    private final ObjectMapper json;

    public JsonOverseasCreditors(CaseStore cases, ObjectMapper json) {
        this.cases = cases;
        this.json = json;
    }

    @Override
    public String write(OverseasCreditor creditor) {
        try {
            return json.writeValueAsString(creditor.toMap());
        } catch (JacksonException e) {
            throw new IllegalStateException("the overseas creditor could not be written", e);
        }
    }

    @Override
    public Optional<OverseasCreditor> find(String tenantId, String paymentId) {
        return cases.find(tenantId, paymentId).map(PaymentCase::overseasPayload).map(text -> {
            try {
                return OverseasCreditor.fromMap(json.readValue(text, TYPE));
            } catch (JacksonException e) {
                throw new IllegalStateException("the overseas creditor of the case could not be read", e);
            }
        });
    }
}
