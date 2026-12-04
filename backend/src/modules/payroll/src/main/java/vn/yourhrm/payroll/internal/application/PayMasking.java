package vn.yourhrm.payroll.internal.application;

import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.auth.api.MaskLevel;
import vn.yourhrm.shared.auth.api.SensitiveDataAccess;

/**
 * Field masking and the sensitive-read audit of payroll data (US-PAY-110, NFR-PAY-004; decision P16-04). Amounts are
 * P2 plaintext in the database (X-01): screens show them only when the caller's mask level for the permission allows
 * pay ({@code field_mask_level} NONE or PII of the role grant; no grant fails closed), and every read of employee pay
 * data is recorded as {@code READ_SENSITIVE} in Core's audit. P3 values (bank account, tax code, SI number) are
 * encrypted columns and leave the server only masked ({@code ****1234}) or inside a generated file.
 */
@Component
public class PayMasking {

    private final ObjectProvider<SensitiveDataAccess> sensitive;

    PayMasking(ObjectProvider<SensitiveDataAccess> sensitive) {
        this.sensitive = sensitive;
    }

    /** Whether the caller may see amounts under {@code permission}; fails closed without the masking service. */
    public boolean amountsVisible(String permission) {
        SensitiveDataAccess s = sensitive.getIfAvailable();
        return s != null && s.maskLevelFor(permission) != MaskLevel.PII_AND_PAY;
    }

    /** Records a read of employee pay data (object, legal entity) in Core's audit. */
    public void recordRead(String permission, String objectType, UUID objectId, UUID legalEntityId) {
        SensitiveDataAccess s = sensitive.getIfAvailable();
        if (s != null) {
            s.recordSensitiveRead(permission, objectType, objectId, legalEntityId);
        }
    }

    /** {@code value} when amounts are visible, else null. */
    public static <T> T amount(boolean visible, T value) {
        return visible ? value : null;
    }
}
