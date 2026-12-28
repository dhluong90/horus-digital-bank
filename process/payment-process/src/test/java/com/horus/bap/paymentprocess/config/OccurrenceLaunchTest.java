package com.horus.bap.paymentprocess.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

/** A later payment of a plan reads the payee before its transaction opens, and only the start runs inside it (#744). */
class OccurrenceLaunchTest {

    @Test
    void thePayeeIsReadBeforeTheTransactionAndOnlyTheStartIsInside() {
        List<String> steps = new ArrayList<>();
        PaymentUseCase payments = mock(PaymentUseCase.class);
        PaymentUseCase.Prepared prepared = new PaymentUseCase.Prepared(null, "SGD", null, null);
        when(payments.prepare(any())).thenAnswer(i -> {
            steps.add("prepare");
            return prepared;
        });
        when(payments.start(prepared)).thenAnswer(i -> {
            steps.add("start");
            return null;
        });
        TransactionOperations tx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                steps.add("begin");
                T result = action.doInTransaction(null);
                steps.add("commit");
                return result;
            }
        };
        PaymentProcessConfig.occurrenceLaunch(payments, tx).start(null);
        assertThat(steps).containsExactly("prepare", "begin", "start", "commit");
    }
}
