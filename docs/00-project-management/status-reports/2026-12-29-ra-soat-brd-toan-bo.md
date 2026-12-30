# Rà soát BRD toàn bộ 6 module (2026-12-29)

Đã rà xong 6 module, mỗi module đối chiếu với nhánh tích hợp mới nhất của nó. Không chạy test; trạng thái dựa trên việc tìm và đọc code, có đối chiếu với các báo cáo tích hợp.

**Kết luận chính:** chỉ còn 3 BR P2 chưa bắt đầu là BR-SAAS-076/077/078 (app mobile native), cộng 3 NFR của SaaS. Các BR P1/P2 còn lại đều đã có code, nhưng nhiều BR mới làm một phần. Phần dở tập trung ở bốn chỗ: code chưa được gộp giữa các nhánh, màn hình frontend còn thiếu, kết nối với bên ngoài mới là bản giả, và dữ liệu hay mẫu pháp lý chưa được ký.

## 1. Tổng quan

| Module (nhánh) | P1: xong / dở / chưa xác minh | P2: xong / dở / chưa làm | P3 |
|---|---|---|---|
| Core (`core/p2-r4`) | 47 / 8 / 3 | 16 / 10 / 0 (1 chưa xác minh) | 5 chưa làm (ngoài phạm vi) |
| People (`ppl/p2`) | 52 / 5 / 0 (BR + NFR) | 21 / 24 / 0 | 5 hoãn |
| T&A (`ta/p2`) | 54 / 1 / 0 | 16 / 9 / 0 | – |
| Payroll (`pay/p2`) | 71 / 9 / 2 | 16 / 3 / 0 | 2 chưa làm, 1 dở |
| Recruitment (`rec/p2`, toàn bộ là P2) | – | 36 / 26 / 0 | 1 hoãn (BR-REC-012) |
| SaaS (`saas/p2-integration`) | 37 / 3 / 2 | 21 / 18 / **3** (076–078, mobile) | 2 bản giả, 2 chưa làm |

NFR riêng: SaaS có 3 NFR chưa làm là backup/DR (006), quét bảo mật trong CI (009) và mobile (022). Recruitment có 7 NFR làm một phần, T&A 3, Core 3 chưa xác minh do chưa có test hiệu năng.

## 2. Vấn đề lớn nhất: code chưa được gộp
- `main` vẫn dừng ở 2026-12-07. Cả 6 nhánh tích hợp đều chưa merge vào `main`, và PR #13 của Core vẫn chưa merge.
- **SaaS P2 (71 commit) chỉ nằm trên `saas/p2-integration`**, chưa có ở nhánh module nào.
- `pay/p2` và `ta/p2` chưa có code Core P2. `ppl/p2` cũng chưa được merge vào `pay/p2`, nên listener `SecondmentChanged` của Payroll chưa nối được.
- Core vòng 4 (`dev1/core-p2-r4`) chưa được tích hợp. Phần People của vòng 4 (CORE-P2-38..42) **chưa có nhánh nào làm**.

## 3. Phần còn dở theo module

**Core**
- Chưa có đơn vị tổ chức cấp tập đoàn (BR-CORE-011) và phạm vi dữ liệu theo quy tắc tùy chỉnh (BR-CORE-032). Bản rà soát 12-07 đề xuất chuyển hai BR này sang P2 (Q9), nhưng decision-log chưa có quyết định, kế hoạch P2 cũng không đưa vào, nên **hiện không ai nhận**.
- Master data mới là bản nháp, thiếu phường/xã và chi nhánh ngân hàng (080–082).
- Chưa có bộ quét mã độc cho tệp (NFR-010) và chưa có giới hạn tần suất truy cập chung (NFR-014).
- Trường tùy chỉnh chưa có màn hình nhập giá trị (086). Lịch SLA chưa lấy từ T&A (057). Sự kiện tái cơ cấu hồi tố chưa có module nào nhận (015).

**People**
- Phần lớn backend P2 đã có nhưng **thiếu frontend**:
  - kiêm nhiệm, biệt phái (033/034);
  - các bước xử lý kỷ luật (080–083);
  - KPI và đánh giá (091/092);
  - danh mục khóa học (100/102);
  - cấu hình chi phí (110/111);
  - bàn giao khi nghỉ việc (062/076);
  - mẫu checklist (060).
- Báo cáo Dev3 ghi 080/081 "xong FE", nhưng thực tế chưa có các màn hình đó.
- P1 còn dở 3 điểm: `OrgStructureLookup` vẫn là bản giả (031), sổ quản lý lao động chưa có PDF cả sổ (140), chưa có script che dữ liệu cho môi trường non-prod (NFR-005).

**T&A**
- Dữ liệu ngày lễ 2026–2030 vẫn là bản nháp (BR-ATT-002, thuộc MVP).
- Connector máy chấm công mới có ZKTeco và chưa thử máy thật; chưa có agent cài tại chỗ, chưa có ánh xạ cột do tenant tự định nghĩa (021).
- Legal pack còn thiếu các khóa tham số cho 018 và 064.
- **Vai trò ESS và LINE_MANAGER chưa được cấp các quyền P2**, nên tính năng đã có nhưng người dùng chưa dùng được nếu tenant không tự gán quyền.

**Payroll**
- Các mẫu XSD 05/KK, 05/QTT, chứng từ TNCN và mẫu VSS đang là bản tự dựng.
- Chưa có mẫu file chi lương cho ngân hàng nào (110).
- Ký số và gửi chứng từ TNCN mới là adapter giả (059).
- Mới đo hiệu năng với 500 nhân viên. Ngoại suy lên 10.000 thì mất khoảng 36 phút, so với yêu cầu ≤ 15 phút (NFR-001).
- 221 kịch bản golden test chưa được chuyên gia ký duyệt.
- BR-PAY-103 (P3) chưa làm; các chỗ trong code gắn mã BR này thực ra là chức năng in phiếu lương.

**Recruitment**
- **Chưa có trang tuyển dụng và cổng ứng viên trên frontend**, mới có API.
- **People chưa nhận `rec.CandidateHired`**, nên luồng bàn giao ứng viên trúng tuyển sang People chưa chạy từ đầu đến cuối (050–053).
- Job board, đọc CV, lịch, CAPTCHA, mô phỏng NET→GROSS và gửi thư ra ngoài đều mới là bản giả.
- Đồng ý (consent) đang ở trạng thái chờ, nên talent pool bị chặn.
- Quyết định r6-dev1-03 (thêm câu hỏi sàng lọc vào màn "Thêm hồ sơ") đã chốt đổi nhưng chưa làm.

**SaaS**
- Chưa có module nào cài `TenantExportContributor`, nên bản xuất dữ liệu tenant chưa đầy đủ (018).
- Payroll chưa có handler DSR (081). Kiểm thử cách ly tenant chưa phủ các schema `att`, `rec`, `saas` (023).
- Hóa đơn điện tử, cổng thanh toán, SMS/ZNS/push, iVAN và VNeID đều mới là bản giả.
- Thư mục `infra/` còn trống, nên các NFR về hạ tầng chưa xác minh được.

## 4. Chặn go-live dùng chung cho nhiều module
1. **Hạ tầng production chưa có:** object storage (có object lock), KMS / `DataKeys`, quét virus, Gotenberg, cấu hình Keycloak production, CI/infra.
2. **Chờ pháp chế / DPO ký:** dữ liệu ngày lễ, master data, XSD thuế, mẫu VSS, golden test, các giá trị `[verify-legal]`, DPIA cho chấm công mobile.
3. **Chờ chọn nhà cung cấp:** ký điện tử, hóa đơn điện tử, cổng thanh toán, job board, mẫu file ngân hàng (Q15).
4. **Còn nhiều câu hỏi PM/PO chưa chốt.** Riêng People có khoảng 60 câu chưa vào decision-log. Recruitment và SaaS có bảng ký duyệt còn trống. File `01-core.md` chưa được cập nhật theo các quyết định CORE-P2.

## 5. Đề xuất thứ tự xử lý
1. Gộp code: SaaS P2 vào các nhánh module, Core P2 vào `ta/p2` và `pay/p2`, `ppl/p2` vào `pay/p2`, tích hợp Core vòng 4, rồi merge tất cả vào `main` và chạy toàn bộ test.
2. Làm phần People còn thiếu: frontend P2, nhận `CandidateHired`, chuyển sang `checkAssignment` / `OrgStructureLookup` của Core.
3. Cấp quyền P2 vào vai trò hệ thống, và chốt người phụ trách BR-CORE-011/032.

> Cập nhật 2026-12-29: mục 2 (gộp code) đã xong — toàn bộ nhánh tích hợp đã merge vào `main` (PR #14), full suite backend + vitest đạt.
