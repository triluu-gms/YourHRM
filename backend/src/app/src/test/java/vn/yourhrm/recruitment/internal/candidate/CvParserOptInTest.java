package vn.yourhrm.recruitment.internal.candidate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.recruitment.internal.plan.PlanningCatalogues;

/** NFR-REC-006: a CV parser outside Vietnam runs only for a tenant that opted in to the cross-border transfer. */
class CvParserOptInTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 2, 1);

    private static CvParser parser(boolean crossBorder) {
        return new CvParser() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public boolean crossBorder() {
                return crossBorder;
            }

            @Override
            public ParsedCv parse(String fileName, String mediaType, byte[] content) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private static Settings optIn(Object value) {
        Settings s = mock(Settings.class);
        when(s.value(eq(PlanningCatalogues.SETTING_CV_PARSER_CROSS_BORDER), any(), any())).thenReturn(value);
        return s;
    }

    @Test
    void aParserInVietnamAlwaysRuns() {
        Settings s = mock(Settings.class);
        assertThat(CandidateFileService.parserAllowed(parser(false), s, TODAY)).isTrue();
        verifyNoInteractions(s);
        assertThat(new StubCvParser().crossBorder()).isFalse();
    }

    @Test
    void aCrossBorderParserNeedsTheTenantsOptIn() {
        assertThat(CandidateFileService.parserAllowed(parser(true), optIn(true), TODAY)).isTrue();
        assertThat(CandidateFileService.parserAllowed(parser(true), optIn("true"), TODAY)).isTrue();
        assertThat(CandidateFileService.parserAllowed(parser(true), optIn(false), TODAY)).isFalse();
        assertThat(CandidateFileService.parserAllowed(parser(true), optIn(null), TODAY)).isFalse();
        assertThat(CandidateFileService.parserAllowed(parser(true), null, TODAY)).isFalse();
        Settings broken = mock(Settings.class);
        when(broken.value(any(), any(), any())).thenThrow(new IllegalStateException("no tenant"));
        assertThat(CandidateFileService.parserAllowed(parser(true), broken, TODAY)).isFalse();
    }
}
