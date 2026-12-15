package com.horus.bap.paymentsbff.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HeldWordingTest {

    @Test
    void theWordsGiveTheCancelTimeAndNeverAHintOfWhy() {
        assertThat(HeldWording.NOTICE).isEqualTo("If we cannot reach you by {holdExpiresAt}, we will cancel it");
        for (String words : new String[] {HeldWording.TITLE, HeldWording.NOTICE}) {
            assertThat(words.toLowerCase()).doesNotContain("scam", "fraud", "risk", "suspicious", "score", "signal");
        }
    }
}
