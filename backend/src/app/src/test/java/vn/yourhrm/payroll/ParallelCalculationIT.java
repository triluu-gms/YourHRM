package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import vn.yourhrm.payroll.internal.application.run.RunCalculator;
import vn.yourhrm.payroll.internal.domain.run.RunChunks;

/**
 * NFR-PAY-001 (P2C Dev4): chunks calculated in parallel ({@code yhrm.payroll.calc.parallelism}) give exactly the
 * results of the calculation one chunk after the other: same population, same chunk count, same result hash per
 * employment.
 */
class ParallelCalculationIT extends RunWorldSupport {

    @Autowired
    RunCalculator calculator;

    Map<String, String> hashes(UUID run) {
        Map<String, String> out = new TreeMap<>();
        ADMIN.queryForList("select employment_id::text e, result_sha256 h from pay.run_employee where run_id = ?", run)
                .forEach(r -> out.put((String) r.get("e"), (String) r.get("h")));
        return out;
    }

    @Test
    void parallelChunksGiveTheSameResultsAsSequentialOnes() throws Exception {
        World w = world("pay-parallel", "10000000", "12000000", "15000000", "18000000", "20000000", "25000000",
                "30000000");
        closeAttendance(w, JAN1, 26, null);
        UUID run = run(w, JAN1, "REGULAR");
        try {
            ReflectionTestUtils.invokeMethod(calculator, "chunkSize", 2);
            ReflectionTestUtils.setField(calculator, "parallelism", 3);
            calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"))
                    .andExpect(jsonPath("$.totals.headcount").value(7)).andExpect(jsonPath("$.chunkCount").value(4));
            Map<String, String> parallel = hashes(run);
            assertThat(parallel).hasSize(7).doesNotContainValue(null);

            ReflectionTestUtils.setField(calculator, "parallelism", 1);
            calculate(w, run).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"))
                    .andExpect(jsonPath("$.chunkCount").value(4));
            assertThat(hashes(run)).isEqualTo(parallel);
        } finally {
            ReflectionTestUtils.invokeMethod(calculator, "chunkSize", RunChunks.DEFAULT_SIZE);
            ReflectionTestUtils.setField(calculator, "parallelism", 1);
        }
    }
}
