package com.horus.bap.payments.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ProblemException;
import org.junit.jupiter.api.Test;

/** The customer's recall evidence is cleaned on the way in (#319, An L1). */
class EvidenceTextTest {

    @Test
    void lineBreaksAndTabsBecomeOneSpaceAndTheEdgesAreTrimmed() {
        assertThat(EvidenceText.clean("  I typed 0123456789\r\n\tinstead of 0123456780 ", 105)).isEqualTo("I typed 0123456789 instead of 0123456780");
    }

    @Test
    void controlCharactersBecomeASpace() {
        assertThat(EvidenceText.clean("wrong\u0007account", 105)).isEqualTo("wrong account");
    }

    @Test
    void blankIsNoEvidenceAndVietnameseAccentsSurvive() {
        assertThat(EvidenceText.clean("   \n ", 105)).isNull();
        assertThat(EvidenceText.clean(null, 105)).isNull();
        assertThat(EvidenceText.clean("Tôi chuyển nhầm cho Nguyễn Văn A (số tài khoản sai)", 105)).isEqualTo("Tôi chuyển nhầm cho Nguyễn Văn A (số tài khoản sai)");
    }

    @Test
    void markupControlCharactersAndEmojiAreRefused() {
        for (String bad : new String[] {"<b>hi</b>", "back\\slash", "tick`s", "oops 😀", "zero​width", "{\"a\":1}"}) {
            assertThatThrownBy(() -> EvidenceText.clean(bad, 105)).as(bad).isInstanceOf(ProblemException.class);
        }
    }

    @Test
    void lengthIsCountedInCharactersNotUtf16Units() {
        assertThat(EvidenceText.clean("a".repeat(105), 105)).hasSize(105);
        assertThatThrownBy(() -> EvidenceText.clean("a".repeat(106), 105)).isInstanceOf(ProblemException.class);
    }

    @Test
    void cutNeverSplitsACharacter() {
        String text = "ab𝔸cd"; // the third character is one code point of two UTF-16 units
        assertThat(EvidenceText.cut(text, 3)).isEqualTo("ab𝔸");
        assertThat(EvidenceText.cut("short", 105)).isEqualTo("short");
        assertThat(EvidenceText.cut(null, 5)).isNull();
    }
}
