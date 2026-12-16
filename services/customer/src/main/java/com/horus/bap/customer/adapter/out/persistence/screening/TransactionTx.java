package com.horus.bap.customer.adapter.out.persistence.screening;

import com.horus.bap.customer.application.port.out.screening.Tx;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;

public class TransactionTx implements Tx {

    private final TransactionTemplate template;

    public TransactionTx(TransactionTemplate template) {
        this.template = template;
    }

    @Override
    public <T> T run(Supplier<T> work) {
        return template.execute(status -> work.get());
    }
}
