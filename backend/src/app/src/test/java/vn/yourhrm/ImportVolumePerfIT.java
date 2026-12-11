package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Volume test of the import engine (BR-CORE-111 "≥ 50,000 rows per file", NFR-CORE-009 "50,000 rows validated in ≤ 5
 * minutes", US-CORE-118): an XLSX of {@code -Dperf.importRows} (default 50,000) cost centres is uploaded, parsed by
 * SAX, validated (dry-run), then committed in one transaction through the real handler. Tag {@code perf}: excluded
 * from {@code test}; run with {@code ./gradlew :app:perfTest --tests vn.yourhrm.ImportVolumePerfIT}. With
 * {@code -Dperf.enforce=false} the timings are only reported. The used heap is sampled during each step and reported
 * (garbage included, so it is an upper bound); to prove the engine streams, run it with a small heap, e.g.
 * {@code -Dperf.heap=768m} (the heap of the normal test JVM).
 */
@Tag("perf")
class ImportVolumePerfIT extends IntegrationTest {

    private static final Duration VALIDATE_BUDGET = Duration.ofMinutes(5);   // NFR-CORE-009
    private static final Duration COMMIT_BUDGET = Duration.ofMinutes(10);    // no NFR: reported, sanity bound only

    @Autowired
    DocumentScanResults scans;

    @Test
    void fiftyThousandRowsAreValidatedAndCommittedInOneJob() throws Exception {
        int rows = Integer.getInteger("perf.importRows", 50_000);
        boolean enforce = !"false".equalsIgnoreCase(System.getProperty("perf.enforce", "true"));
        UUID tenant = FIX.tenant("imp-vol");
        TestUser owner = FIX.owner(tenant);
        FIX.legalEntity(tenant, "LE1");
        byte[] file = workbook(rows);
        System.out.printf("[perf] import file: %d rows, %d KB%n", rows, file.length / 1024);

        // dry-run: upload, scan, SAX parse into encrypted staging, generic + handler checks
        HeapSampler heap = HeapSampler.start();
        long t0 = System.nanoTime();
        String body = mvc.perform(multipart("/api/v1/core/imports/jobs")
                        .file(new MockMultipartFile("file", "cc.xlsx", "application/octet-stream", file))
                        .param("importType", "CORE_COST_CENTRE").with(as(owner)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        UUID job = UUID.fromString(JsonPath.read(body, "$.id"));
        DocumentIT.scanned(scans, tenant, UUID.fromString(JsonPath.read(body, "$.fileDocumentId")), 1, "CLEAN");
        String validated = await(owner, job, "VALIDATED", VALIDATE_BUDGET.multipliedBy(2));
        Duration validate = Duration.ofNanos(System.nanoTime() - t0);
        long validateHeap = heap.stop();
        report("validate", rows, validate, VALIDATE_BUDGET, validateHeap);
        assertThat(JsonPath.<Integer>read(validated, "$.rowCount")).isEqualTo(rows);
        assertThat(JsonPath.<Integer>read(validated, "$.errorCount")).isZero();

        // commit: every row in one transaction through CostCentreService
        heap = HeapSampler.start();
        long t1 = System.nanoTime();
        mvc.perform(post("/api/v1/core/imports/jobs/" + job + "/commit").with(as(owner))).andExpect(status().isAccepted());
        String committed = await(owner, job, "COMMITTED", COMMIT_BUDGET.multipliedBy(2));
        Duration commit = Duration.ofNanos(System.nanoTime() - t1);
        long commitHeap = heap.stop();
        report("commit", rows, commit, COMMIT_BUDGET, commitHeap);
        assertThat(JsonPath.<Integer>read(committed, "$.processedCount")).isEqualTo(rows);
        assertThat(ADMIN.queryForObject("select count(*) from core.cost_centre where tenant_id = ?", Integer.class,
                tenant)).isEqualTo(rows);

        if (enforce) {
            assertThat(validate).as("NFR-CORE-009: validate %d rows", rows)
                    .isLessThanOrEqualTo(VALIDATE_BUDGET.multipliedBy(Math.max(1, rows / 50_000)));
            assertThat(commit).as("commit %d rows", rows).isLessThanOrEqualTo(COMMIT_BUDGET);
        }
    }

    /** A plain XLSX (no template stamp) with the Vietnamese headers, written in streaming mode. */
    private static byte[] workbook(int rows) throws Exception {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(500); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("DATA");
            Row h = s.createRow(0);
            String[] headers = {"Pháp nhân", "Mã", "Tên", "Phân đoạn tài khoản", "Hiệu lực từ", "Mã tham chiếu ngoài"};
            for (int c = 0; c < headers.length; c++) {
                h.createCell(c).setCellValue(headers[c]);
            }
            for (int r = 1; r <= rows; r++) {
                Row row = s.createRow(r);
                row.createCell(0).setCellValue("LE1");
                row.createCell(1).setCellValue("CC" + r);
                row.createCell(2).setCellValue("Trung tâm chi phí số " + r);
                row.createCell(3).setCellValue(String.valueOf(6400 + r % 100));
                row.createCell(4).setCellValue("01/01/2026");
                row.createCell(5).setCellValue("LEGACY-" + r);
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private String await(TestUser user, UUID job, String expected, Duration max) throws Exception {
        long deadline = System.nanoTime() + max.toNanos();
        String last = null;
        while (System.nanoTime() < deadline) {
            String body = mvc.perform(get("/api/v1/core/imports/jobs/" + job).with(as(user)))
                    .andReturn().getResponse().getContentAsString();
            last = JsonPath.read(body, "$.status");
            if (expected.equals(last)) {
                return body;
            }
            if ("FAILED".equals(last)) {
                throw new AssertionError("Job failed: " + JsonPath.read(body, "$.failureReason"));
            }
            Thread.sleep(500);
        }
        throw new AssertionError("Job " + job + " stayed " + last + " after " + max + ", expected " + expected);
    }

    private static void report(String step, int rows, Duration measured, Duration budget, long heapMb) {
        System.out.printf("[perf] NFR-CORE-009 import %-9s %7d rows %8d ms (budget %d ms), peak heap %d MB, %.0f rows/s%n",
                step, rows, measured.toMillis(), budget.toMillis(), heapMb, rows * 1000.0 / Math.max(1, measured.toMillis()));
    }

    /** Samples the used heap every 100 ms on a daemon thread; {@link #stop} returns the peak in MB. */
    private static final class HeapSampler {

        private final AtomicBoolean running = new AtomicBoolean(true);
        private final AtomicLong peak = new AtomicLong();

        static HeapSampler start() {
            System.gc();
            HeapSampler s = new HeapSampler();
            Thread t = new Thread(() -> {
                Runtime rt = Runtime.getRuntime();
                while (s.running.get()) {
                    s.peak.accumulateAndGet(rt.totalMemory() - rt.freeMemory(), Math::max);
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
            t.setDaemon(true);
            t.start();
            return s;
        }

        long stop() {
            running.set(false);
            return peak.get() / (1024 * 1024);
        }
    }
}
