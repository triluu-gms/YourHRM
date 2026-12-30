package vn.yourhrm.support;

import vn.yourhrm.people.internal.application.documents.NationalContractRegistry;

/** Fake national e-labour-contract platform (Dev2 ppl-p2, BR-PPL-058): reference {@code VN-ELC-<contract no>}. */
public class TestNationalContractRegistry implements NationalContractRegistry {

    @Override
    public String register(Registration r) {
        if (r.signedPdf() == null || r.signedPdf().length == 0) {
            throw new IllegalStateException("empty file");
        }
        return "VN-ELC-" + r.contractNo();
    }
}
