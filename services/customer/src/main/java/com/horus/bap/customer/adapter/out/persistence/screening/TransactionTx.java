package com.horus.bap.customer.adapter.out.persistence.screening;

import com.horus.bap.customer.application.port.out.screening.Tx;
import java.util.function.Supplier;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public class TransactionTx implements Tx {

    private final TransactionTemplate template;
    private final TransactionTemplate separate;

    public TransactionTx(TransactionTemplate template) {
        this.template = template;
        this.separate = new TransactionTemplate(template.getTransactionManager());
        this.separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public <T> T run(Supplier<T> work) {
        return template.execute(status -> work.get());
    }

    @Override
    public <T> T runSeparate(Supplier<T> work) {
        return separate.execute(status -> work.get());
    }
}
