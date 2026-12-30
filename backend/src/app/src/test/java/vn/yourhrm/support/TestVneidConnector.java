package vn.yourhrm.support;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import vn.yourhrm.people.internal.application.profile.VneidConnector;

/**
 * Fake VNeID connector (Dev2 ppl-p2, BR-PPL-012): reads the text of the chip-based CCCD QR code
 * ({@code <12-digit id>|<old id>|<full name>|<ddMMyyyy birth>|<Nam/Nữ>|<address>|<ddMMyyyy issue>}) and vouches for it;
 * the text {@code FAIL} simulates a rejection by the national system. Level 2 for NFC, 1 for QR.
 */
public class TestVneidConnector implements VneidConnector {

    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("ddMMyyyy");

    @Override
    public String code() {
        return "FAKE_VNEID";
    }

    @Override
    public Result verify(VerifyRequest request) {
        String data = request.capturedData();
        if ("FAIL".equals(data)) {
            return new Result(false, null, 0, null, "identity-not-confirmed");
        }
        String[] f = data.split("\\|", -1);
        if (f.length < 5) {
            return new Result(false, null, 0, null, "unreadable-data");
        }
        String gender = f[4].trim().equalsIgnoreCase("Nam") ? "M" : "F";
        return new Result(true, new Identity(f[0].trim(), f[2].trim(), LocalDate.parse(f[3].trim(), DMY), gender),
                "VNEID_NFC".equals(request.method()) ? 2 : 1, "FAKE-" + request.verificationId(), null);
    }
}
