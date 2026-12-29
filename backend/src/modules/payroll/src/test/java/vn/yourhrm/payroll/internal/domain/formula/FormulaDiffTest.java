package vn.yourhrm.payroll.internal.domain.formula;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.formula.FormulaDiff.Line;
import vn.yourhrm.payroll.internal.domain.formula.FormulaDiff.Op;

/** BR-PAY-006: the line diff of two formula versions. */
class FormulaDiffTest {

    @Test
    void changedLineIsRemovedThenAdded() {
        FormulaDiff.Result r = FormulaDiff.diff("a\nb\nc", "a\nB\nc\nd");
        assertThat(r.lines()).containsExactly(new Line(Op.EQUAL, 1, 1, "a"), new Line(Op.REMOVED, 2, null, "b"),
                new Line(Op.ADDED, null, 2, "B"), new Line(Op.EQUAL, 3, 3, "c"), new Line(Op.ADDED, null, 4, "d"));
        assertThat(r.added()).isEqualTo(2);
        assertThat(r.removed()).isEqualTo(1);
        assertThat(r.identical()).isFalse();
    }

    @Test
    void lineEndingsAndATrailingNewlineDoNotCount() {
        assertThat(FormulaDiff.diff("x\r\ny\n", "x\ny").identical()).isTrue();
        assertThat(FormulaDiff.diff(null, "").lines()).isEmpty();
        assertThat(FormulaDiff.diff("", "z").lines()).isEqualTo(List.of(new Line(Op.ADDED, null, 1, "z")));
    }
}
