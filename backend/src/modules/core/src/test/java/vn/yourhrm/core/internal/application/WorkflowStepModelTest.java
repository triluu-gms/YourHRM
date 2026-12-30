package vn.yourhrm.core.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.internal.application.WorkflowDefinitionService.Conditions;
import vn.yourhrm.core.internal.application.WorkflowDefinitionService.ProcessTypeInfo;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ApproverResolver.Type;
import vn.yourhrm.shared.workflow.api.StepCondition;
import vn.yourhrm.shared.workflow.api.StepCondition.Op;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.StepTemplate.BreachAction;
import vn.yourhrm.shared.workflow.api.StepTemplate.Branch;
import vn.yourhrm.shared.workflow.api.StepTemplate.StepType;

/** The Phase-2 step model (BR-CORE-051/053/057): JSON of P1 and P2 steps, conditions, definition validation. */
class WorkflowStepModelTest {

    private final CoreJson json = new CoreJson(JsonMapper.builder().build());
    private static final ProcessTypeInfo PT = new ProcessTypeInfo("att.TEST_LEAVE", List.of("leaveType", "days"),
            false);

    private static StepTemplate step(String key, StepType type) {
        return new StepTemplate(key, key, key, ApproverResolver.of(Type.LINE_MANAGER), true, type, null, null, null,
                null, null, null);
    }

    @Test
    void phaseOneStepsStillReadAndDefaultToSingle() {
        List<StepTemplate> steps = json.steps("""
                [{"stepKey":"manager","nameVi":"QL","nameEn":"Manager","resolver":{"type":"LINE_MANAGER","params":{}},
                  "allowReturn":true}]""");
        assertThat(steps).singleElement().satisfies(s -> {
            assertThat(s.stepType()).isEqualTo(StepType.SINGLE);
            assertThat(s.onBreach()).isEqualTo(BreachAction.NONE);
            assertThat(s.branches()).isEmpty();
        });
    }

    @Test
    void parallelStepsRoundTrip() {
        StepTemplate parallel = new StepTemplate("p", "Song song", "Parallel", null, false, StepType.PARALLEL, null,
                List.of(new StepCondition("days", Op.LT, List.of("2"))),
                List.of(new Branch("hr", "HR", "HR", List.of(step("hr1", StepType.ALL_OF))),
                        new Branch("fin", "TC", "Finance", List.of(step("fin1", StepType.ANY_OF)))),
                null, null, null);
        String written = json.write(List.of(parallel));
        assertThat(written).doesNotContain("allResolvers");
        assertThat(json.steps(written).getFirst()).isEqualTo(parallel);
    }

    @Test
    void conditionsCompareNumbersAndText() {
        Map<String, Object> req = Map.of("days", 3, "leaveType", "ANNUAL");
        assertThat(new StepCondition("days", Op.GT, List.of("2")).test(req)).isTrue();
        assertThat(new StepCondition("days", Op.LTE, List.of("2.5")).test(req)).isFalse();
        assertThat(new StepCondition("days", Op.EQ, List.of("3.0")).test(req)).isTrue();
        assertThat(new StepCondition("leaveType", Op.IN, List.of("SICK", "ANNUAL")).test(req)).isTrue();
        assertThat(new StepCondition("leaveType", Op.NOT_IN, List.of("ANNUAL")).test(req)).isFalse();
        assertThat(new StepCondition("missing", Op.EMPTY, List.of()).test(req)).isTrue();
        assertThat(new StepCondition("missing", Op.GT, List.of("1")).test(req)).isFalse();
        assertThat(StepCondition.all(List.of(), req)).isTrue();
    }

    @Test
    void validationRejectsBrokenDefinitions() {
        assertThatThrownBy(() -> validate(List.of(new StepTemplate("p", "P", "P", null, false, StepType.PARALLEL,
                null, null, List.of(new Branch("a", "A", "A", List.of(step("a1", StepType.SINGLE)))), null, null,
                null))))
                .isInstanceOf(ApiException.class).hasMessageContaining("at least two branches");
        assertThatThrownBy(() -> validate(List.of(step("x", StepType.SINGLE), step("x", StepType.ALL_OF))))
                .hasMessageContaining("Duplicate step key");
        assertThatThrownBy(() -> validate(List.of(new StepTemplate("s", "S", "S",
                ApproverResolver.of(Type.LINE_MANAGER), false, StepType.SINGLE, null, null, null, 8, List.of(9),
                null))))
                .hasMessageContaining("reminders must be ascending");
        assertThatThrownBy(() -> validate(List.of(new StepTemplate("s", "S", "S",
                ApproverResolver.of(Type.LINE_MANAGER), false, StepType.SINGLE, null, null, null, 8, null,
                BreachAction.AUTO_APPROVE))))
                .hasMessageContaining("does not allow automatic approval");
        assertThatThrownBy(() -> validate(List.of(new StepTemplate("s", "S", "S",
                ApproverResolver.of(Type.LINE_MANAGER), false, StepType.SINGLE, null,
                List.of(new StepCondition("salary", Op.GT, List.of("1"))), null, null, null, null))))
                .hasMessageContaining("not a condition field");
        assertThatThrownBy(() -> validate(List.of(new StepTemplate("s", "S", "S",
                ApproverResolver.of(Type.LINE_MANAGER), false, StepType.SINGLE, null, null, null, null, List.of(2),
                null))))
                .hasMessageContaining("need an SLA");
    }

    @Test
    void validationAcceptsAFullDefinition() {
        validate(List.of(
                new StepTemplate("m", "QL", "Manager", ApproverResolver.of(Type.LINE_MANAGER), true, StepType.SINGLE,
                        null, List.of(new StepCondition("days", Op.LT, List.of("1"))), null, 16, List.of(8, 12),
                        BreachAction.ESCALATE),
                new StepTemplate("p", "P", "P", null, false, StepType.PARALLEL, null, null,
                        List.of(new Branch("hr", "HR", "HR", List.of(step("hr1", StepType.ALL_OF))),
                                new Branch("fin", "TC", "Fin", List.of(step("fin1", StepType.SINGLE),
                                        step("fin2", StepType.FYI)))),
                        null, null, null)));
    }

    private static void validate(List<StepTemplate> steps) {
        WorkflowDefinitionService.validate(Conditions.none(), steps, "ESCALATE_UP", PT);
    }
}
