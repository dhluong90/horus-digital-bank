package com.horus.bap.iam.adapter.out.persistence;

import com.horus.bap.iam.application.port.out.Transactions;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;

public class JdbcTransactions implements Transactions {

    private final TransactionTemplate tx;

    public JdbcTransactions(TransactionTemplate tx) {
        this.tx = tx;
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        return tx.execute(status -> work.get());
    }
}
