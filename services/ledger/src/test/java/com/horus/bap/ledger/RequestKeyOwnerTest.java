package com.horus.bap.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.ProblemException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/** A request key keeps its owner until the end: on PostgreSQL, with two connections and a claim taken over while the first call still runs. */
@Testcontainers
class RequestKeyOwnerTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    JdbcClient jdbc;
    IdempotentExecutor executor;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = JdbcClient.create(ds);
        jdbc.sql("""
                CREATE TABLE IF NOT EXISTS owner_idempotency (tenant_id text NOT NULL, operation text NOT NULL, idem_key text NOT NULL,
                    request_hash text NOT NULL, status text NOT NULL, response_status int, response_body text,
                    claimed_at timestamptz NOT NULL DEFAULT now(), PRIMARY KEY (tenant_id, operation, idem_key))""").update();
        jdbc.sql("CREATE TABLE IF NOT EXISTS owner_effect (id serial PRIMARY KEY, who text NOT NULL)").update();
        jdbc.sql("CREATE TABLE IF NOT EXISTS owner_deferred (v int, CONSTRAINT owner_deferred_u UNIQUE (v) DEFERRABLE INITIALLY DEFERRED)").update();
        jdbc.sql("TRUNCATE owner_idempotency, owner_effect, owner_deferred").update();
        executor = new IdempotentExecutor(new Idempotency(jdbc, "owner_idempotency"), new TransactionTemplate(new DataSourceTransactionManager(ds)),
                new ObjectMapper());
    }

    private String effect(String who) {
        jdbc.sql("INSERT INTO owner_effect (who) VALUES (?)").param(who).update();
        return who;
    }

    /**
     * A transfer of 25,000 cents is slow (more than 30 seconds). The client tries again with the same key, takes the claim over, and the
     * second call completes first. The first call must not add a second posting, and must answer like a request in progress.
     */
    @Test
    void aSlowFirstCallThatLostItsClaimDoesNotTakeEffectAndTheNewOwnerKeepsTheKey() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Object> first = CompletableFuture.supplyAsync(() -> {
            try {
                return executor.execute("bank-a", "post", "key-1", "transfer 25000", 201, String.class, () -> {
                    effect("first");
                    inside.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "first";
                });
            } catch (RuntimeException e) {
                return e;
            }
        });
        assertThat(inside.await(20, TimeUnit.SECONDS)).isTrue();
        // 31 seconds have passed for the first call.
        jdbc.sql("UPDATE owner_idempotency SET claimed_at = now() - interval '31 seconds'").update();

        var second = executor.execute("bank-a", "post", "key-1", "transfer 25000", 201, String.class, () -> effect("second"));
        assertThat(second.body()).isEqualTo("second");

        release.countDown();
        Object outcome = first.get(30, TimeUnit.SECONDS);
        assertThat(outcome).isInstanceOf(ProblemException.class);
        assertThat(((ProblemException) outcome).code()).isEqualTo("IDEMPOTENCY_IN_FLIGHT");
        assertThat(((ProblemException) outcome).status()).isEqualTo(409);

        assertThat(jdbc.sql("SELECT who FROM owner_effect ORDER BY id").query(String.class).list()).containsExactly("second");
        // The new owner's stored answer stays, and a retry replays it.
        var replay = executor.execute("bank-a", "post", "key-1", "transfer 25000", 201, String.class, () -> effect("third"));
        assertThat(replay.replay()).isTrue();
        assertThat(replay.body()).isEqualTo("second");
        assertThat(jdbc.sql("SELECT count(*) FROM owner_effect").query(Integer.class).single()).isEqualTo(1);
    }

    /** A call that fails after another request took the key over frees nothing: the new owner's claim stays. */
    @Test
    void aFailedCallDoesNotFreeTheClaimOfTheNewOwner() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Object> first = CompletableFuture.supplyAsync(() -> {
            try {
                return executor.execute("bank-a", "post", "key-2", "transfer 100", 201, String.class, () -> {
                    inside.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IllegalStateException("the core was down");
                });
            } catch (RuntimeException e) {
                return e;
            }
        });
        assertThat(inside.await(20, TimeUnit.SECONDS)).isTrue();
        jdbc.sql("UPDATE owner_idempotency SET claimed_at = now() - interval '31 seconds'").update();
        // The second call takes the claim over and is still running (its claim is held; it has not completed).
        var claims = new Idempotency(jdbc, "owner_idempotency");
        claims.claim("bank-a", "post", "key-2", Idempotency.hash("transfer 100"));

        release.countDown();
        assertThat(first.get(30, TimeUnit.SECONDS)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM owner_idempotency WHERE idem_key = 'key-2' AND status = 'IN_PROGRESS'")
                .query(Integer.class).single()).isEqualTo(1);
    }

    /** The commit fails after the answer was stored in the transaction: the owner mark is still there, so the key is freed at once and the retry runs. */
    @Test
    void aFailedCommitKeepsTheMarkSoTheOwnerFreesItsClaim() {
        assertThatThrownBy(() -> executor.execute("bank-a", "post", "key-3", "transfer 300", 201, String.class, () -> {
            jdbc.sql("INSERT INTO owner_deferred (v) VALUES (1), (1)").update(); // fails only when the transaction commits
            return "x";
        })).isInstanceOf(org.springframework.transaction.TransactionSystemException.class);
        assertThat(jdbc.sql("SELECT count(*) FROM owner_idempotency WHERE idem_key = 'key-3'").query(Integer.class).single()).isZero();
        var retry = executor.execute("bank-a", "post", "key-3", "transfer 300", 201, String.class, () -> effect("retry"));
        assertThat(retry.body()).isEqualTo("retry");
    }

    /** Another thread holds no mark: it cannot complete the claim and frees nothing; the owner still completes. */
    @Test
    void aThreadWithoutTheMarkCanNeitherCompleteNorFreeTheClaim() throws Exception {
        var claims = new Idempotency(jdbc, "owner_idempotency");
        claims.claim("bank-a", "post", "key-4", Idempotency.hash("transfer 400"));
        CompletableFuture<Void> other = CompletableFuture.runAsync(() -> {
            assertThatThrownBy(() -> claims.complete("bank-a", "post", "key-4", 201, "{}")).isInstanceOf(IllegalStateException.class);
            claims.abandon("bank-a", "post", "key-4");
        });
        other.get(10, TimeUnit.SECONDS);
        assertThat(jdbc.sql("SELECT status FROM owner_idempotency WHERE idem_key = 'key-4'").query(String.class).single()).isEqualTo("IN_PROGRESS");
        claims.complete("bank-a", "post", "key-4", 201, "{}");
        assertThat(jdbc.sql("SELECT status FROM owner_idempotency WHERE idem_key = 'key-4'").query(String.class).single()).isEqualTo("COMPLETED");
    }
}
