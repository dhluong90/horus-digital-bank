package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.AccountBalancesUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.domain.model.AccountBalance;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reads each named account from the core in the caller's tenant and keeps those the customer owns. Nothing is stored and no
 * transaction is open while the core is called.
 *
 * <p>The reads run on a bounded pool shared by all queries, so one replica never has more core reads in flight than the pool
 * allows, and the whole query has one deadline. When the deadline passes, the reads still running are cancelled and the query
 * fails as {@link CoreUnavailable} with no balance at all: a partial list would show the customer fewer accounts than they
 * have, and the failure does not say which ids were slow.
 */
public class AccountBalancesService implements AccountBalancesUseCase {

    private final CoreAccounts core;
    private final ExecutorService reads;
    private final Duration deadline;

    /**
     * @param core     the core reads
     * @param reads    the bounded pool the per-id reads run on; its size caps the core reads in flight on this replica
     * @param deadline the longest one query may take before it fails as {@link CoreUnavailable}
     */
    public AccountBalancesService(CoreAccounts core, ExecutorService reads, Duration deadline) {
        this.core = Objects.requireNonNull(core, "core");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.deadline = Objects.requireNonNull(deadline, "deadline");
        if (deadline.isNegative() || deadline.isZero()) {
            throw new IllegalArgumentException("deadline must be positive");
        }
    }

    @Override
    public List<AccountBalance> balances(String tenantId, String customerId, List<String> accountIds) {
        if (accountIds.size() > MAX_ACCOUNTS) {
            throw new IllegalArgumentException("at most " + MAX_ACCOUNTS + " account ids");
        }
        long due = System.nanoTime() + deadline.toNanos();
        List<Future<Optional<AccountBalance>>> pending = new ArrayList<>();
        try {
            for (String id : new LinkedHashSet<>(accountIds)) {
                pending.add(reads.submit(() -> core.balance(tenantId, id)));
            }
            List<AccountBalance> owned = new ArrayList<>();
            for (Future<Optional<AccountBalance>> read : pending) {
                read.get(Math.max(0, due - System.nanoTime()), TimeUnit.NANOSECONDS)
                        .filter(b -> b.ownedBy(customerId))
                        .ifPresent(owned::add);
            }
            return List.copyOf(owned);
        } catch (TimeoutException | RejectedExecutionException e) {
            throw new CoreUnavailable("the core reads did not finish within the query deadline", null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CoreUnavailable("interrupted while reading the core", null);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException r) {
                throw r;
            }
            throw new CoreUnavailable("a core read failed", e.getCause());
        } finally {
            pending.forEach(read -> read.cancel(true));
        }
    }
}
