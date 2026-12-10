package vn.yourhrm.saas.internal.application.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.i18n.VietnameseText;

class PlaceholdersTest {

    @Test
    void placeholdersAndVietnameseFolding() {
        assertThat(TranslationBundleService.placeholders("Gói {{packVersion}} từ {date}")).containsExactly("date",
                "packVersion");
        assertThat(VietnameseText.fold("  Nguyễn Văn Đức ")).isEqualTo("nguyen van duc");
        assertThat(VietnameseText.matches("Trần Thị Ánh", "anh")).isTrue();
        assertThat(VietnameseText.collator().compare("an", "ăn")).isNegative();
    }
}
