package com.horus.bap.payments.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.payments.domain.model.HolderNameMask;
import org.junit.jupiter.api.Test;

class HolderNameMaskInitialsTest {

    @Test
    void everyWordKeepsOneLetterAndTheOrdersOwnMaskGivesTheSameResultAsTheNameItself() {
        assertThat(HolderNameMask.maskInitials("Lim Mei Ling")).isEqualTo("L*** M*** L***");
        assertThat(HolderNameMask.maskInitials("Lim M*** L***")).isEqualTo("L*** M*** L***");
        assertThat(HolderNameMask.maskInitials(HolderNameMask.mask("Tan Wei Ming"))).isEqualTo("T*** W*** M***");
    }

    @Test
    void maskingTwiceChangesNothingAndANullOrBlankNameStaysEmpty() {
        assertThat(HolderNameMask.maskInitials("L*** M*** L***")).isEqualTo("L*** M*** L***");
        assertThat(HolderNameMask.maskInitials(null)).isNull();
        assertThat(HolderNameMask.maskInitials("   ")).isEmpty();
    }

    @Test
    void aLetterOutsideTheBasicPlaneIsNotSplit() {
        assertThat(HolderNameMask.maskInitials("𝐀bc Def")).isEqualTo("𝐀*** D***");
    }
}
