package com.horus.bap.payments;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.payments.adapter.out.persistence.JdbcControlStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcHeldPaymentStore;
import com.horus.bap.payments.adapter.out.persistence.JdbcOrderV2Store;
import com.horus.bap.payments.adapter.out.persistence.JdbcRepairStore;
import com.horus.bap.payments.domain.model.BlockNames;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * V54 to V56 (#666, #674, #676) on a database in use at V53: the demo seed, a block on every customer from before block names, a block on
 * one customer, a payment held for a check from before stored hold times, and a repair that waits for a checker. No row that was there
 * changes, and the new version reads each of them.
 *
 * <p>{@code -Dupgrade.seed-before=filesystem:<directory>} starts from the seed of another release instead of the present one.
 */
class OperationsDataUpgradeTest {

    private static final String SEED = "classpath:db/seed";
    private static final String CASE = "rpr_01JD0000000000000000SEED01";
    /** Every table the three migrations or the new code touch, with its key. */
    private static final Map<String, String> TABLES = Map.of(
            "pay_order", "payment_id", "pay_payment_block", "block_id", "pay_repair_case", "case_id", "pay_repair_audit", "audit_id",
            "pay_match_item", "item_id");

    private static void migrate(DriverManagerDataSource db, String target, String seed) {
        Flyway.configure().dataSource(db).schemas("payments").locations("classpath:db/migration", seed).target(target).load().migrate();
    }

    /** The rows as they are stored; the columns V56 adds are left out, and checked by themselves. */
    private static Map<String, List<String>> rows(JdbcClient jdbc) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        TABLES.forEach((table, key) -> out.put(table, jdbc.sql("SELECT (to_jsonb(t) - 'party_name_masked' - 'created_by_name' - 'approved_by_name' "
                + "- 'lifted_by_name')::text FROM " + table + " t ORDER BY tenant_id, " + key).query(String.class).list()));
        return out;
    }

    @Test
    void theDataOfTheReleaseBeforeStaysAsItWasAndIsRead() {
        try (PostgreSQLContainer pg = new PostgreSQLContainer("postgres:17-alpine")) {
            pg.start();
            String url = pg.getJdbcUrl() + (pg.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=payments";
            DriverManagerDataSource db = new DriverManagerDataSource(url, pg.getUsername(), pg.getPassword());
            JdbcClient jdbc = JdbcClient.create(db);
            migrate(db, "53", System.getProperty("upgrade.seed-before", SEED));
            jdbc.sql("""
                    INSERT INTO pay_payment_block (tenant_id, block_id, party_id, payment_type, status, reason, created_by, created_at, expires_at,
                        approved_by, approved_at, version) VALUES
                      ('bank-a', 'blk_all', NULL, NULL, 'APPROVED', 'Fraud ring at one merchant', 'usr_maker', now() - interval '3 hours',
                       now() + interval '21 hours', 'usr_checker', now() - interval '2 hours', 2),
                      ('bank-a', 'blk_one', 'C-1001', 'SG_FAST_ACCOUNT', 'PENDING_APPROVAL', 'Customer reports a lost phone', 'usr_maker',
                       now() - interval '1 hour', now() + interval '23 hours', NULL, NULL, 1)""").update();
            jdbc.sql("""
                    INSERT INTO pay_order (tenant_id, payment_id, payment_type, party_id, debtor_account_id, creditor_account_id, amount_minor,
                        currency, end_to_end_id, uetr, status, business_date, created_at, api_version, debtor_name, creditor_display_name,
                        service_level, status_at, updated_at, hub_pending)
                    VALUES ('bank-a', 'pmt_held', 'SG_FAST_ACCOUNT', 'C-1001', '100-200001-1', '0123456789', 90000, 'SGD', 'E2EHELD',
                        '7c9e6679-7425-40de-944b-e07fc1f90aff', 'PENDING_REVIEW', current_date, now() - interval '70 minutes', 2, 'Tan Wei Ming',
                        'Goh Kai', 'INSTANT', now() - interval '1 hour', now() - interval '1 hour', false)""").update();
            assertThat(jdbc.sql("""
                    UPDATE pay_repair_case SET status = 'AWAITING_APPROVAL', prepared_action = 'RELEASE', prepared_by = 'usr_maker',
                        prepared_by_name = 'Aisha Tan', prepared_at = now(), version = 3 WHERE tenant_id = 'bank-a' AND case_id = ?""")
                    .param(CASE).update()).as("the seed's repair case").isEqualTo(1);
            Map<String, List<String>> before = rows(jdbc);
            assertThat(before).allSatisfy((table, rows) -> assertThat(rows).as(table).isNotEmpty());
            Instant heldSince = jdbc.sql("SELECT updated_at FROM pay_order WHERE payment_id = 'pmt_held'")
                    .query((rs, n) -> rs.getTimestamp(1).toInstant()).single();

            migrate(db, "latest", SEED);

            assertThat(jdbc.sql("SELECT version FROM flyway_schema_history WHERE success AND version IN ('54', '55', '56') ORDER BY 1")
                    .query(String.class).list()).containsExactly("54", "55", "56");
            assertThat(rows(jdbc)).isEqualTo(before);

            JsonMapper json = JsonMapper.builder().build();
            JdbcControlStore controls = new JdbcControlStore(jdbc, json);
            PaymentBlock everyone = controls.findBlock("bank-a", "blk_all").orElseThrow();
            assertThat(everyone.partyId()).isNull();
            assertThat(everyone.names()).isEqualTo(BlockNames.NONE);
            assertThat(controls.findBlock("bank-a", "blk_one").orElseThrow().names()).isEqualTo(BlockNames.NONE);
            assertThat(controls.findEffectiveCandidateBlocks("bank-a", "C-9999")).as("still stops a customer it does not name")
                    .extracting(PaymentBlock::blockId).containsExactly("blk_all");
            assertThat(everyone.isEffectiveAt(Instant.now())).isTrue();
            assertThat(controls.findEffectiveCandidateBlocks("bank-a", "C-1001")).extracting(PaymentBlock::blockId).containsExactly("blk_one", "blk_all");

            var held = new JdbcOrderV2Store(jdbc, json).find("bank-a", "pmt_held").orElseThrow();
            assertThat(held.status()).isEqualTo(OrderStateV2.PENDING_REVIEW);
            assertThat(held.updatedAt()).as("the end of a hold without a stored time counts from here").isEqualTo(heldSince);
            JdbcHeldPaymentStore holds = new JdbcHeldPaymentStore(jdbc);
            assertThat(holds.findHold("bank-a", "pmt_held")).as("no invented hold time").isEmpty();
            assertThat(holds.waitsForDecision("bank-a", "pmt_held")).as("nobody waits, so it can only be refused").isFalse();

            RepairCase repair = new JdbcRepairStore(jdbc).find("bank-a", CASE).orElseThrow();
            assertThat(repair.status()).isEqualTo(RepairCase.Status.AWAITING_APPROVAL);
            assertThat(repair.preparedBy()).isEqualTo("usr_maker");
            assertThat(repair.version()).as("the version a checker names").isEqualTo(3);
        }
    }
}
