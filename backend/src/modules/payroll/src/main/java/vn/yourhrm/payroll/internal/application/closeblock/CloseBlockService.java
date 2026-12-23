package vn.yourhrm.payroll.internal.application.closeblock;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Outcome;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Rule;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.closeblock.CloseBlockStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Configuration of the close blockers (BR-PAY-080) and the preview of a run's close: the rule catalogue with the
 * suggested levels, the tenant's rules (tenant-wide needs the permission tenant-wide, a legal entity's row the
 * permission on that legal entity), the check of a run before closing it and the log of its close attempts.
 */
@Service
public class CloseBlockService {

    /** A catalogue entry: the rule and the level suggested when it is turned on. */
    public record CatalogueEntry(String code, String suggestedLevel) {
    }

    public record RuleRequest(UUID legalEntityId, String ruleCode, String level, Integer maxCount, String note,
            Integer version) {
    }

    public record CheckView(UUID id, UUID runId, String outcome, List<Map<String, Object>> findings,
            Instant checkedAt, UUID checkedBy) {
    }

    private final CloseBlockStore store;
    private final CloseBlockPolicy policy;
    private final RunAccess access;
    private final AuthorizationService authz;
    private final JsonMapper json;

    CloseBlockService(CloseBlockStore store, CloseBlockPolicy policy, RunAccess access, AuthorizationService authz,
            JsonMapper json) {
        this.store = store;
        this.policy = policy;
        this.access = access;
        this.authz = authz;
        this.json = json;
    }

    public List<CatalogueEntry> catalogue() {
        return CloseBlocks.CODES.stream().map(c -> new CatalogueEntry(c, CloseBlocks.SUGGESTED.get(c))).toList();
    }

    @PayTransactional(readOnly = true)
    public List<Rule> rules() {
        return store.rules().stream().filter(r -> allowed(PayrollPermissions.CLOSE_RULE_VIEW, r.legalEntityId()))
                .toList();
    }

    /** Creates or replaces the rule of a legal entity (or the tenant) and code. */
    @PayTransactional
    public Rule save(RuleRequest req) {
        if (req == null || req.ruleCode() == null || req.level() == null) {
            throw ApiException.unprocessable("close-rule-fields-required", "The rule code and level are required");
        }
        String code = req.ruleCode().strip().toUpperCase(Locale.ROOT);
        String level = req.level().strip().toUpperCase(Locale.ROOT);
        if (!CloseBlocks.CODES.contains(code)) {
            throw ApiException.unprocessable("invalid-close-rule", "The rule is one of " + CloseBlocks.CODES);
        }
        if (!CloseBlocks.LEVELS.contains(level)) {
            throw ApiException.unprocessable("invalid-close-level", "The level is OFF, WARN or BLOCK");
        }
        int max = req.maxCount() == null ? 0 : req.maxCount();
        if (max < 0) {
            throw ApiException.unprocessable("invalid-max-count", "The tolerance is 0 or more");
        }
        require(req.legalEntityId());
        String note = req.note() == null || req.note().isBlank() ? null : req.note().strip();
        Rule current = store.rule(req.legalEntityId(), code).orElse(null);
        if (current == null) {
            try {
                return store.rule(store.insert(req.legalEntityId(), code, level, max, note)).orElseThrow();
            } catch (DuplicateKeyException e) {
                throw ApiException.conflict("close-rule-exists", "The rule was just created by someone else; reload");
            }
        }
        int version = req.version() == null ? current.version() : req.version();
        if (store.update(current.id(), level, max, note, version) != 1) {
            throw ApiException.conflict("stale-version", "The rule was changed; reload it");
        }
        return store.rule(current.id()).orElseThrow();
    }

    @PayTransactional
    public void delete(UUID id) {
        Rule r = store.rule(id).orElseThrow(() -> ApiException.notFound("close rule", id));
        require(r.legalEntityId());
        store.delete(id);
    }

    /** What closing the run would find now (nothing is logged). */
    @PayTransactional(readOnly = true)
    public Outcome preview(UUID runId) {
        RunRow run = access.visible(runId, PayrollPermissions.RUN_VIEW, false);
        return policy.evaluate(run);
    }

    @PayTransactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public List<CheckView> checks(UUID runId) {
        access.visible(runId, PayrollPermissions.RUN_VIEW, false);
        return store.checks(runId).stream().map(c -> new CheckView(c.id(), c.runId(), c.outcome(),
                (List<Map<String, Object>>) json.readValue(c.findingsJson(), List.class), c.checkedAt(),
                c.checkedBy())).toList();
    }

    private void require(UUID legalEntityId) {
        if (!allowed(PayrollPermissions.CLOSE_RULE_UPDATE, legalEntityId)) {
            throw ApiException.notFound("legal entity", legalEntityId == null ? "tenant" : legalEntityId);
        }
    }

    private boolean allowed(String permission, UUID legalEntityId) {
        return authz.can(permission, legalEntityId == null ? new AuthorizationTarget.Tenant()
                : new AuthorizationTarget.LegalEntity(legalEntityId));
    }
}
