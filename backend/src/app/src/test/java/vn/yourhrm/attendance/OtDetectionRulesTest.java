package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.domain.overtime.OtDetectionRules;
import vn.yourhrm.attendance.internal.domain.overtime.OtDetectionRules.Piece;
import vn.yourhrm.attendance.internal.domain.overtime.OtDetectionRules.Span;

/** Pure rules of overtime detection (BR-ATT-043). */
class OtDetectionRulesTest {

    private static final Instant T0 = Instant.parse("2027-01-04T10:00:00Z");

    private static Span span(int fromMin, int toMin) {
        return new Span(T0.plusSeconds(fromMin * 60L), T0.plusSeconds(toMin * 60L));
    }

    @Test
    void uncoveredRemovesRequestedTime() {
        List<Span> u = OtDetectionRules.uncovered(List.of(span(0, 180)), List.of(span(30, 60), span(100, 120)));
        assertThat(u).containsExactly(span(0, 30), span(60, 100), span(120, 180));
        assertThat(OtDetectionRules.total(u)).isEqualTo(130);
    }

    @Test
    void overlappingActualSpansAreMerged() {
        assertThat(OtDetectionRules.uncovered(List.of(span(0, 50), span(40, 90)), List.of()))
                .containsExactly(span(0, 90));
    }

    @Test
    void minimumBlockAndRoundingDown() {
        List<Piece> p = OtDetectionRules.pieces(List.of(span(0, 20), span(60, 131)), 30, 15, null);
        assertThat(p).extracting(Piece::minutes).containsExactly(60);
        assertThat(p.getFirst().start()).isEqualTo(T0.plusSeconds(3600));
        assertThat(p.getFirst().auto()).isFalse();
    }

    @Test
    void autoLimitSplitsAPiece() {
        List<Piece> p = OtDetectionRules.pieces(List.of(span(0, 120), span(200, 260)), 30, 15, 90);
        assertThat(p).extracting(Piece::minutes).containsExactly(90, 30, 60);
        assertThat(p).extracting(Piece::auto).containsExactly(true, false, false);
        assertThat(p.get(1).start()).isEqualTo(T0.plusSeconds(90 * 60));
    }
}
