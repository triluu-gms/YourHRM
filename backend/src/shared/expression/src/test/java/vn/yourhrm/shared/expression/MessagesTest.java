package vn.yourhrm.shared.expression;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Every YFL code has a Vietnamese and an English text. */
class MessagesTest {

    @Test
    void bothLanguagesDefineTheSameCodes() {
        assertThat(Messages.codes(true)).isEqualTo(Messages.codes(false));
        assertThat(Messages.codes(false)).contains("YFL-SYN-004", "DIV_ZERO", "TYPE.DECIMAL");
    }

    @Test
    void argumentsAreRenderedPerLanguage() {
        Messages.Text t = Messages.text("YFL-TYP-005", YflType.DATE, YflType.TEXT);
        assertThat(t.vi()).isEqualTo("Công thức phải trả về ngày, nhưng đang trả về văn bản");
        assertThat(t.en()).isEqualTo("The formula must return a date, but it returns text");
        Messages.Text l = Messages.text("YFL-REF-002", new Messages.Localized("bảng tra cứu", "lookup table"), "X");
        assertThat(l.vi()).isEqualTo("Không tìm thấy bảng tra cứu \"X\"");
        assertThat(l.en()).isEqualTo("Unknown lookup table \"X\"");
    }

    @Test
    void vietnameseTextIsReadAsUtf8() {
        assertThat(Messages.text("DIV_ZERO").vi()).isEqualTo("Chia cho 0");
        assertThat(Messages.text("YFL-SYN-006").vi()).isEqualTo("Công thức đang trống");
    }
}
