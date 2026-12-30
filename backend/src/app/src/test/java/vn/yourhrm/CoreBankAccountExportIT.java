package vn.yourhrm;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.core.internal.infra.EnvelopeCipher;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TenantExportContributorContract;

/** CORE-P2C-15: the payer account numbers of the legal entities go to the tenant export in clear. */
class CoreBankAccountExportIT extends TenantExportContributorContract {

    @Autowired
    List<TenantExportContributor> contributors;

    @Autowired
    EnvelopeCipher cipher;

    @Override
    protected TenantExportContributor contributor() {
        return contributors.stream().filter(c -> c.table().equals("core.legal_entity_bank_account")).findFirst()
                .orElseThrow();
    }

    @Override
    protected Seeded seed(UUID tenant) {
        UUID le = ADMIN.queryForList("select id from core.legal_entity where tenant_id = ?", UUID.class, tenant)
                .stream().findFirst().orElseGet(() -> FIX.legalEntity(tenant, "LE1"));
        ADMIN.update("insert into core.bank (bank_code, short_name, name_vi) values ('VCBEXP', 'VCB', 'Vietcombank')"
                + " on conflict do nothing");
        UUID id = Ids.newId();
        String accountNo = "0071" + id.toString().replace("-", "").substring(20, 28).replaceAll("[a-f]", "9");
        byte[] enc;
        try {
            enc = asExport(tenant, () -> cipher.seal(tenant, "core.legal_entity_bank_account.account_no|" + id,
                    accountNo));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        ADMIN.update("""
                insert into core.legal_entity_bank_account (tenant_id, id, legal_entity_id, bank_code, account_no_enc,
                       account_no_last4, account_name, purpose)
                values (?, ?, ?, 'VCBEXP', ?, ?, 'CONG TY A',
                        'GENERAL')""", tenant, id, le, enc, accountNo.substring(accountNo.length() - 4));
        return new Seeded(id, Map.of("account_no_enc", accountNo));
    }
}
