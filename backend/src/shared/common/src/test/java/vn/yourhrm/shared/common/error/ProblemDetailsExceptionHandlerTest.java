package vn.yourhrm.shared.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * The 413 {@code upload-too-large} problem (D-rec-r3-dev4-01) reports the limit that was exceeded, also when Spring's
 * servlet multipart resolver only says "unknown" (-1) and the limit is in the container's exception further down.
 * The end-to-end case through a real Tomcat is {@code UploadLimitIT} in the app module.
 */
class ProblemDetailsExceptionHandlerTest {

    static final long MB = 1024 * 1024;

    /** Same shape as Tomcat's {@code SizeException} (FileSizeLimitExceeded / SizeLimitExceeded). */
    public static class ContainerSizeException extends Exception {
        private final long permitted;

        public ContainerSizeException(long permitted) {
            super("the request was rejected because its size exceeds the configured maximum (" + permitted + ")");
            this.permitted = permitted;
        }

        public long getPermittedSize() {
            return permitted;
        }
    }

    final ProblemDetailsExceptionHandler handler = new ProblemDetailsExceptionHandler();

    ProblemDetail handle(MaxUploadSizeExceededException ex) {
        ResponseEntity<Object> r = handler.handleMaxUploadSizeExceededException(ex, new HttpHeaders(),
                HttpStatus.CONTENT_TOO_LARGE, null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        return (ProblemDetail) r.getBody();
    }

    @Test
    void theLimitComesFromTheContainerExceptionWhenSpringDoesNotKnowIt() {
        // what StandardMultipartHttpServletRequest throws: -1, Tomcat's exception wrapped in an IllegalStateException
        ProblemDetail pd = handle(new MaxUploadSizeExceededException(-1,
                new IllegalStateException(new ContainerSizeException(40 * MB))));
        assertThat(pd.getProperties()).containsEntry("code", "upload-too-large")
                .containsEntry("maxUploadBytes", 40 * MB);
        assertThat(pd.getStatus()).isEqualTo(413);
    }

    @Test
    void aKnownLimitIsReportedAsIsAndAnUnknownOneIsLeftOut() {
        assertThat(handle(new MaxUploadSizeExceededException(20 * MB)).getProperties())
                .containsEntry("maxUploadBytes", 20 * MB);
        assertThat(handle(new MaxUploadSizeExceededException(-1, new IllegalStateException("size exceeded")))
                .getProperties()).containsEntry("code", "upload-too-large").doesNotContainKey("maxUploadBytes");
    }
}
