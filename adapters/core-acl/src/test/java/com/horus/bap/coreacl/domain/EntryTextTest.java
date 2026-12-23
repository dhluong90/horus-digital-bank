package com.horus.bap.coreacl.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.coreacl.domain.model.EntryText;
import org.junit.jupiter.api.Test;

class EntryTextTest {

    @Test
    void aNameIsMaskedToTheFirstLetterOfEachWordAndAFixedSuffix() {
        assertThat(EntryText.mask("Tan Wei Ming")).isEqualTo("T*** W*** M***");
        assertThat(EntryText.mask("  Mei   Lin ")).isEqualTo("M*** L***");
    }

    @Test
    void aNameThatCannotBeMaskedIsOmittedNotPassedThrough() {
        assertThat(EntryText.mask("   ")).isNull();
        assertThat(EntryText.mask(null)).isNull();
        assertThat(EntryText.mask("‮​")).isNull();
    }

    @Test
    void textLosesMarkupBidiOverridesAndZeroWidthCharacters() {
        assertThat(EntryText.clean("<script>alert('x')</script>", 35)).isEqualTo("scriptalert(x)/script");
        assertThat(EntryText.clean("a‮b⁦c​d\u0007e", 35)).isEqualTo("abcde");
        assertThat(EntryText.clean("Fullwidth ＡＢＣ", 35)).isEqualTo("Fullwidth ABC");
    }

    @Test
    void textIsCutAtCodePointsNotUtf16Units() {
        String emoji = "😀".repeat(40);
        assertThat(EntryText.clean(emoji, 35).codePointCount(0, EntryText.clean(emoji, 35).length())).isEqualTo(35);
    }

    @Test
    void whiteSpaceIsCollapsedAndTrimmed() {
        assertThat(EntryText.clean("  a \t\n b   c ", 35)).isEqualTo("a b c");
    }
}
