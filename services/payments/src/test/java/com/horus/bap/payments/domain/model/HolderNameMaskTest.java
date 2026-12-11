package com.horus.bap.payments.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The masked holder name of the own-bank name check (#420, PO decision 12 Dec 2026). */
class HolderNameMaskTest {

    @Test
    void firstWordStaysAndLaterWordsKeepTheirFirstLetter() {
        assertThat(HolderNameMask.mask("Tan Wei Ming")).isEqualTo("Tan W*** M***");
        assertThat(HolderNameMask.mask("Nur Aisyah Binte Ahmad")).isEqualTo("Nur A*** B*** A***");
        assertThat(HolderNameMask.mask("Rohan Nair")).isEqualTo("Rohan N***");
    }

    @Test
    void aSingleWordIsUnchanged() {
        assertThat(HolderNameMask.mask("Lim")).isEqualTo("Lim");
    }

    @Test
    void extraSpacesAreCollapsedAndTrimmed() {
        assertThat(HolderNameMask.mask("  Tan   Wei \t Ming  ")).isEqualTo("Tan W*** M***");
    }

    @Test
    void aHyphenatedWordCountsAsOneWord() {
        assertThat(HolderNameMask.mask("Mary-Jane Al-Rashid")).isEqualTo("Mary-Jane A***");
        assertThat(HolderNameMask.mask("Siti Nur-Aini")).isEqualTo("Siti N***");
    }

    @Test
    void nonLatinLettersFollowTheSameRule() {
        assertThat(HolderNameMask.mask("陈 伟明")).isEqualTo("陈 伟***");
        assertThat(HolderNameMask.mask("Åsa Ödman")).isEqualTo("Åsa Ö***");
        assertThat(HolderNameMask.mask("Nguyễn Văn An")).isEqualTo("Nguyễn V*** A***");
        // a supplementary-plane letter is one code point, not a split surrogate pair
        assertThat(HolderNameMask.mask("Kim 𝐀bc")).isEqualTo("Kim 𝐀***");
    }

    @Test
    void blankAndNullStayBlankAndNull() {
        assertThat(HolderNameMask.mask("   ")).isEmpty();
        assertThat(HolderNameMask.mask(null)).isNull();
    }

    @Test
    void ideographicSpaceSeparatesWords() {
        assertThat(HolderNameMask.mask("陈\u3000伟明")).isEqualTo("陈 伟***");
    }

    @Test
    void noBreakSpaceSeparatesWords() {
        assertThat(HolderNameMask.mask("Tan\u00A0Wei\u00A0Ming")).isEqualTo("Tan W*** M***");
    }

    @Test
    void mixedSpacesAreCollapsedAndTrimmed() {
        assertThat(HolderNameMask.mask("\u00A0 Tan \u3000 Wei\u00A0\u3000Ming \u3000")).isEqualTo("Tan W*** M***");
    }
}
