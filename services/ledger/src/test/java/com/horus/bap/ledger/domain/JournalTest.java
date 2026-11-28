package com.horus.bap.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.domain.model.Direction;
import com.horus.bap.ledger.domain.model.Hold;
import com.horus.bap.ledger.domain.model.HoldState;
import com.horus.bap.ledger.domain.model.Journal;
import com.horus.bap.ledger.domain.model.JournalLine;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class JournalTest {

    private static final Money TWO_HUNDRED = Money.of("SGD", "200.00");

    @Test
    void transferBuildsOneDebitAndOneCreditOfTheSameAmount() {
        Journal j = Journal.transfer("bank-a", "jnl_1", "pmt_1", "hld_1", "acc_satish", "acc_rohan", TWO_HUNDRED);
        assertThat(j.lines()).extracting(JournalLine::direction).containsExactly(Direction.DEBIT, Direction.CREDIT);
        assertThat(j.amount()).isEqualTo(TWO_HUNDRED);
        assertThat(j.isPosted()).isFalse();
    }

    @Test
    void unbalancedJournalIsRefused() {
        assertThatThrownBy(() -> new Journal("bank-a", "jnl_1", "pmt_1", null, Journal.Status.PENDING, null, List.of(
                new JournalLine("a", Direction.DEBIT, TWO_HUNDRED),
                new JournalLine("b", Direction.CREDIT, Money.of("SGD", "199.99"))), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not balanced");
    }

    @Test
    void transferBetweenTheSameAccountIsRefused() {
        assertThatThrownBy(() -> Journal.transfer("bank-a", "jnl_1", "pmt_1", "hld_1", "a", "a", TWO_HUNDRED))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void holdMovesOnceFromPlacedToCapturedOrReleased() {
        Hold hold = new Hold("bank-a", "hld_1", "pmt_1", "acc_satish", TWO_HUNDRED, HoldState.PLACED, "HLD-000001", Instant.EPOCH);
        assertThat(hold.captured().status()).isEqualTo(HoldState.CAPTURED);
        assertThatThrownBy(() -> hold.captured().released()).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> hold.released().captured()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void holdNeedsAPositiveAmount() {
        assertThatThrownBy(() -> new Hold("bank-a", "h", "p", "a", Money.zero("SGD"), HoldState.PLACED, "c", Instant.EPOCH))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void schemeTransferPreservesPostingSchemeAndGlCodesAcrossPostedTransition() {
        Journal pending = Journal.transfer("bank-a", "jnl_2", "pmt_2", null, "FAST_OUT",
                "acc_satish", "L-2020", "GL-L-2320", "L-2320", TWO_HUNDRED);
        assertThat(pending.postingScheme()).isEqualTo("FAST_OUT");
        assertThat(pending.lines()).extracting(JournalLine::glCode).containsExactly("L-2020", "L-2320");
        Journal posted = pending.posted("PST-1", Instant.EPOCH);
        assertThat(posted.postingScheme()).isEqualTo("FAST_OUT");
        assertThat(posted.lines()).extracting(JournalLine::glCode).containsExactly("L-2020", "L-2320");
    }
}
