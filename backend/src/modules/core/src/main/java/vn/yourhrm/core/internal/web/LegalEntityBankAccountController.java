package vn.yourhrm.core.internal.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.LegalEntityBankAccountService;
import vn.yourhrm.core.internal.application.LegalEntityBankAccountService.AccountView;
import vn.yourhrm.core.internal.application.LegalEntityBankAccountService.Input;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Payer bank accounts of a legal entity (BR-CORE-002, US-CORE-005). The account number is write-only: responses carry
 * its last four digits.
 */
@RestController
@RequestMapping("/api/v1/core/legal-entities/{legalEntityId}/bank-accounts")
class LegalEntityBankAccountController {

    private final LegalEntityBankAccountService accounts;

    LegalEntityBankAccountController(LegalEntityBankAccountService accounts) {
        this.accounts = accounts;
    }

    /** {@code version} is used on update only (the version as read). */
    record AccountRequest(String bankCode, String branchCode, String accountNo, String accountName,
            String currencyCode, String purpose, Boolean isDefault, String status, Integer version) {

        Input toInput() {
            return new Input(bankCode, branchCode, accountNo, accountName, currencyCode, purpose, isDefault, status);
        }
    }

    @GetMapping
    @RequiresPermission(CorePermissions.LEGAL_ENTITY_VIEW)
    public List<AccountView> list(@PathVariable UUID legalEntityId) {
        return accounts.list(legalEntityId);
    }

    @PostMapping
    @RequiresPermission(CorePermissions.LEGAL_ENTITY_UPDATE)
    public ResponseEntity<AccountView> create(@PathVariable UUID legalEntityId, @RequestBody AccountRequest req) {
        AccountView v = accounts.create(legalEntityId, req.toInput());
        return ResponseEntity.created(URI.create("/api/v1/core/legal-entities/" + legalEntityId + "/bank-accounts/"
                + v.id())).body(v);
    }

    @PutMapping("/{accountId}")
    @RequiresPermission(CorePermissions.LEGAL_ENTITY_UPDATE)
    public AccountView update(@PathVariable UUID legalEntityId, @PathVariable UUID accountId,
            @RequestBody AccountRequest req) {
        return accounts.update(legalEntityId, accountId, req.toInput(), req.version());
    }
}
