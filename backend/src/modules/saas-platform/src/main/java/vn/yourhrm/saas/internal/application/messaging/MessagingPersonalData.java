package vn.yourhrm.saas.internal.application.messaging;

import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue;

/**
 * The personal data of the messaging channels in the platform data map (BR-SAAS-066 with BR-SAAS-079; D-dev4-09:
 * device tokens are personal data). Retention categories are not classified yet (shown as gaps until the retention
 * register names them).
 */
@Component
class MessagingPersonalData implements PersonalDataCatalogue {

    @Override
    public String module() {
        return "saas";
    }

    @Override
    public List<Category> categories() {
        return List.of(
                new Category("PUSH_DEVICE_TOKEN", "saas", "Mã thiết bị nhận thông báo đẩy", "Push device token",
                        BASIC, "P2", LEGITIMATE_INTEREST,
                        "Gửi thông báo đẩy (chỉ câu chung và đường dẫn) tới thiết bị người dùng đã đăng ký",
                        "Send push notifications (generic text and deep link only) to the user's registered devices",
                        List.of("saas.push_device.token_enc", "saas.push_device.token_hash",
                                "saas.push_device.user_account_id"),
                        null, null),
                new Category("MESSAGE_RECIPIENT", "saas", "Người nhận SMS / Zalo", "SMS / Zalo recipient", BASIC,
                        "P2", LEGITIMATE_INTEREST,
                        "Gửi tin giao dịch HR qua SMS brandname / Zalo ZNS; số điện thoại lấy lúc gửi, nội dung xóa khi"
                                + " tin kết thúc",
                        "Send transactional HR messages by SMS brandname / Zalo ZNS; the number is looked up at send"
                                + " time and the content erased when the message is final",
                        List.of("saas.message.content_enc", "saas.message.recipient_masked",
                                "saas.message.recipient_user_id", "saas.message.employment_id"),
                        null, null),
                new Category("MESSAGE_OPT_OUT", "saas", "Lựa chọn từ chối nhận tin", "Messaging opt-outs", BASIC,
                        "P1", LEGITIMATE_INTEREST, "Tôn trọng lựa chọn không nhận tin theo kênh và loại thông báo",
                        "Honour the user's choice not to receive messages per channel and category",
                        List.of("saas.message_opt_out.user_account_id"), null, null));
    }
}
