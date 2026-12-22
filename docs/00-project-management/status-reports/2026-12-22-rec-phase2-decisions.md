# Recruitment Phase 2 (module 05): đề xuất quyết định PM/BA, trình PM/PO duyệt

Ngày: 2026-12-22. Người lập: Claude (thay PM/BA soạn đề xuất). Người duyệt: PM, PO; Architect, Security, BA, pháp chế duyệt các dòng được ghi tên.

Đầu vào:
- mục "Cần PM/BA chốt" trong báo cáo `2026-12-21-rec-p2-dev1..4.md` (59 điểm D-rec-dev);
- mục "Kết quả tích hợp" trong `2026-12-21-rec-phase2-plan.md` (7 điểm D-rec-int).

Nguồn đã đối chiếu:
- BRD `05-recruitment.md`: §10.2 câu hỏi mở Q-01..Q-08, P7..P11, R-01..R-13;
- `gap-analysis.md`: GAP-019, GAP-051, GAP-052 và danh mục sự kiện;
- BRD `01-core.md` (process type);
- quyết định R2-02 (chủ sở hữu dữ liệu; sự kiện không mang P2/P3);
- file quyết định SaaS Phase 2 (D-dev2-12 về retention).

## Cách đọc

Nguyên tắc: giữ phương án dev đang tạm làm nếu hợp lý; chỉ đề xuất đổi khi trái BRD, trái quyết định đã có, hoặc có rủi ro rõ ràng.

| Trạng thái | Ý nghĩa |
|---|---|
| **GIỮ** | Đề xuất giữ phương án dev đang tạm làm. Duyệt thì không phải làm gì thêm, hoặc chỉ việc nhỏ ghi ở cột "Việc dev". |
| **ĐỔI** | Đề xuất đổi. Duyệt thì dev làm theo cột "Việc dev" ở vòng sau. |
| **ĐÃ XỬ LÝ** | Đã giải quyết trong bước tích hợp ngày 2026-12-22. Chỉ cần ghi nhận. |
| **CHỜ <module>** | Phụ thuộc API hoặc sự kiện của module khác. Rec giữ phương án tạm; PM tạo story cho module đó (xem mục cuối). |
| `[PO-confirm]` | Quyết định thương mại hoặc phạm vi, thuộc thẩm quyền PO. Có khuyến nghị; dev làm theo "trong lúc chờ", không chặn tiến độ. |
| `[verify-legal]` | Cần pháp chế xác nhận con số hoặc định dạng. |

Cột **Duyệt** để người duyệt ghi: ✅ đồng ý / ✏️ sửa (ghi rõ) / ❌ không đồng ý.

## Tóm tắt

| Nhóm | Số điểm | GIỮ | ĐỔI | ĐÃ XỬ LÝ | CHỜ module khác | `[PO-confirm]` |
|---|---|---|---|---|---|---|
| Dev1: kế hoạch, yêu cầu tuyển dụng, tin tuyển dụng, trang tuyển dụng | 18 | 8 | 3 | 1 | 4 | 1 |
| Dev2: ứng viên, pipeline, thư | 9 | 6 | 0 | 1 | 2 | 0 |
| Dev3: phỏng vấn, đánh giá, offer | 18 | 10 | 4 | 2 | 1 | 1 |
| Dev4: pre-boarding, bàn giao, giới thiệu, quyền riêng tư | 14 | 4 | 3 | 2 | 5 | 0 |
| Tích hợp | 7 | 3 | 2 | 0 | 0 | 2 |
| **Cộng** | **66** | **31** | **12** | **6** | **12** | **4** |

Hai điểm có trạng thái kép:
- D-rec-dev1-15 không nằm trong các cột trên: phần CV đã xử lý, phần đồng ý chờ SaaS.
- D-rec-dev3-09 được đếm ở cột `[PO-confirm]`, đồng thời chờ Payroll.

Cần PO xem trước:
1. D-rec-int-06: R-06 "so với ngân sách" cần một ngân sách chi phí tuyển dụng mà model chưa có.
2. D-rec-dev3-09: có cho gửi offer NET khi Payroll chưa có API mô phỏng không.
3. D-rec-dev1-11: chọn job board nào để làm adapter.
4. D-rec-int-04: nội dung mẫu thư mặc định cho ứng viên.

## Dev1: kế hoạch nhân sự, yêu cầu tuyển dụng, tin tuyển dụng, trang tuyển dụng

| ID | BR | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-dev1-01 | P11 | Mã process type `rec.PLAN`, `rec.REQUISITION` (và `rec.OFFER`, D-rec-dev3-12). Tên `REC_PLAN`/`REC_REQUISITION` trong BRD chỉ là tên mô tả. | Code các module đã theo quy ước `module.CODE` (`att.OT_REQUEST`). Đổi một module riêng sẽ lệch designer workflow của Core. | Không. BA sửa câu chữ P11 trong BRD ở lần cập nhật kế tiếp. | Architect | GIỮ | |
| D-rec-dev1-02 | BR-REC-004 | Mặc định 1 bước duyệt theo vai trò `HR_ADMIN` phủ pháp nhân; tenant tự thêm bước Giám đốc/CEO trong designer. | Kế hoạch ở cấp pháp nhân, không có đơn vị để tìm line manager. Bước thêm tùy doanh nghiệp. | Không. | BA | GIỮ | |
| D-rec-dev1-03 | BR-REC-002/005 | Tạm đếm HC thực tế từ `EmployeeDirectory.snapshots`. Bổ sung: màn hình và API phải ghi rõ "số thực tế theo phạm vi quyền của bạn" khi người xem không có phạm vi toàn pháp nhân. | Số đang phụ thuộc phạm vi `hr.employee.view` của người xem, nên hai người có thể thấy hai con số khác nhau cho cùng một kế hoạch. | Thêm cờ `actualPartial` vào kết quả và nhãn trên UI. Khi People có C11 thì đổi nguồn. | BA; People BA | CHỜ People (C11) | |
| D-rec-dev1-04 | BR-REC-003 | Giữ setting `rec.plan_on_cost_rate` theo pháp nhân, không hard-code tỷ lệ luật định. Bổ sung: khi tỷ lệ = 0 thì màn hình kế hoạch cảnh báo "chưa cấu hình chi phí NSDLĐ". | Mặc định 0 làm ngân sách thấp hơn thực tế mà không ai nhận ra. | Thêm cảnh báo. Khi Payroll/LPS công bố tỷ lệ đóng tổng hợp phần NSDLĐ thì dùng làm mặc định. | BA; Payroll BA | ĐỔI (nhỏ) | |
| D-rec-dev1-05 | P7 | Giữ `core_sync_status = PENDING` và outbox `rec.StaffingPlanApproved`. Core tiêu thụ khi có API ghi position/FTE (C-25). | Theo R2-02 §5 #8: Core giữ ngân sách FTE và vị trí. | Không. | Architect; Core BA | CHỜ Core (C-25) | |
| D-rec-dev1-06 | BR-REC-005 | Tạm roll-up theo đơn vị và tổng kế hoạch; drill theo cây khi Core công bố API cây tổ chức. Không hiển thị chi phí lương thực tế. | Lương thực tế thuộc People/Payroll (R2-02). | Không. | BA; Core BA | CHỜ Core (API cây tổ chức) | |
| D-rec-dev1-07 | BR-REC-006 | Giữ cờ theo `core.OrgUnitChanged`; thêm cờ khi Core phát sự kiện vị trí ngừng dùng. | Chỉ đơn vị có sự kiện; vị trí chưa có. | Không. | Core BA | CHỜ Core (position retired) | |
| D-rec-dev1-08 | P8 | Một sự kiện `rec.RequisitionStatusChanged` với trường `change` (APPROVED / CANCELLED / FILLED / REOPENED...). | Danh mục sự kiện trong `gap-analysis.md` đã dùng đúng tên này. BRD P8 ghi ba tên cũ là chỗ chưa cập nhật. Khi tích hợp, FILLED đã được phát đúng (lỗi #4). | Không. BA sửa câu chữ P8. | Architect | GIỮ | |
| D-rec-dev1-09 | BR-REC-008 | Khi tính chỗ còn trống của dòng kế hoạch, tính cả requisition PENDING/RETURNED; DRAFT không tính. | Tránh hai requisition cùng được duyệt trên một dòng. DRAFT chưa phải cam kết. | Không. | BA | GIỮ | |
| D-rec-dev1-10 | BR-REC-009/010 | Mặc định 1 bước line manager; tenant thêm bước có điều kiện (`classification`, `outOfBand`, `salaryMax`...) trong designer. | Chuỗi duyệt theo chính sách từng doanh nghiệp; viết cứng trong code thì tenant không đổi được. | BA viết hướng dẫn cấu hình mẫu "Over plan → thêm C&B, Unplanned → thêm Giám đốc". | BA | GIỮ | |
| D-rec-dev1-11 | BR-REC-016, Q-03 | `[PO-confirm]`. Khuyến nghị Phase 2: đăng tay và import hồ sơ qua file. Làm adapter thật cho **một** board có API đối tác và đã ký hợp đồng (ưu tiên board khách hàng pilot dùng nhiều nhất). | Q-03 còn mở: chưa rõ board nào có API và điều kiện thương mại. Chọn board là quyết định hợp đồng. | Trong lúc chờ: giữ stub; kênh không có adapter trả FAILED kèm hướng dẫn đăng tay (đang làm). | PO; BA-REC | `[PO-confirm]` | |
| D-rec-dev1-12 | BR-REC-018 | Chỉ cảnh báo, không chặn; đăng tin phải bấm xác nhận và có ghi audit. Pháp chế duyệt danh sách từ khóa mặc định. | Từ khóa dễ báo nhầm, chặn cứng làm kẹt việc đăng tin. Xác nhận + audit đủ làm bằng chứng tuân thủ. | Không. | BA; pháp chế `[verify-legal]` | GIỮ | |
| D-rec-dev1-13 | BR-REC-019 | Requisition RESUMED/REOPENED không tự đăng lại tin; tin tuyển dụng về OPEN, recruiter đăng lại. | Tránh đăng lại tin đã hết hạn hoặc nội dung đã sửa mà không ai xem lại. | Không. | BA | GIỮ | |
| D-rec-dev1-14 | BR-REC-014, NFR-REC-002 | Giữ mô hình: app SSR trang tuyển dụng gọi `/career-site/**` bằng tài khoản dịch vụ theo tenant (`rec.career_site.serve`); ứng viên không đăng nhập. | Không mở endpoint ẩn danh trong chuỗi bảo mật chung. GAP-052 đã đưa việc host trang tuyển dụng vào backlog SaaS. | Không. Architect chốt cách host (subdomain nền tảng) cùng SaaS BA. | Architect; Security | GIỮ | |
| D-rec-dev1-15 | NFR-REC-003, BR-REC-059 | Phần CV: đã xử lý; CV từ trang tuyển dụng được lưu thành tài liệu ứng viên, có quét virus (D-rec-int-01). Phần đồng ý: giữ consent ref PENDING đến khi SaaS có API ghi `consent_record` cho module. | | Khi SaaS có API: ghi consent record và lưu `consent_record_id`. | SaaS BA | ĐÃ XỬ LÝ (CV); CHỜ SaaS (consent) | |
| D-rec-dev1-16 | BR-REC-015 | Giữ quyền `rec.internal_board.self` (scope SELF). Làm tiếp việc báo cho quản lý hiện tại khi nhân viên ứng tuyển nội bộ. BA chốt mặc định của setting `rec.internal_applicant_notify_manager` (đề xuất: bật). | Quy ước `.self` cho ESS. Báo quản lý là yêu cầu BR-REC-015 chưa làm. | Đăng ký mã sự kiện thông báo với Core notification; gửi khi setting bật. | BA | ĐỔI | |
| D-rec-dev1-17 | BR-REC-023 | Thay bằng D-rec-int-02: hồ sơ từ trang tuyển dụng đi qua `ApplicationIntake` của Dev2 và theo quy tắc trùng của Dev2. | | Không. | BA | ĐÃ XỬ LÝ | |
| D-rec-dev1-18 | R-01, R-02 | Thời gian duyệt tính từ lần trình cuối đến lúc duyệt. Đăng ký R-01/R-02 vào khung báo cáo SaaS (`ReportProvider`, export) ở vòng sau. | Lần trình lại sau RETURNED là chu kỳ duyệt mới; tính từ lần đầu sẽ cộng cả thời gian người lập sửa. Báo cáo phải xuất được như các module khác. | Cài `ReportProvider` cho R-01, R-02 (và các báo cáo rec khác cùng lúc). | BA; PM | ĐỔI (vòng sau) | |

## Dev2: ứng viên, hồ sơ ứng tuyển, pipeline, thư cho ứng viên

| ID | BR | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-dev2-01 | BR-REC-030 | Giữ port `CandidateMessageGateway`, thư ở trạng thái QUEUED (chưa gửi ra ngoài). Cần SaaS/Core bổ sung gửi email/SMS tới địa chỉ ngoài qua integration hub. Chọn nhà cung cấp SMS/Zalo OA là `[PO-confirm]` khi làm. | Core Notifications chỉ gửi cho user của tenant. Gửi ra ngoài cần NCC, cấu hình người gửi (SPF/DKIM) và log, nên thuộc hạ tầng chung. | Không. | Architect; SaaS BA | CHỜ SaaS/Core | |
| D-rec-dev2-02 | BR-REC-023/051 | Giữ `UnavailablePersonMatch` (UI ghi "chưa kiểm tra nhân viên"). Cùng phụ thuộc với D-rec-dev4-06. | People chưa công bố C14. | Không. | People BA | CHỜ People (C14) | |
| D-rec-dev2-03 | BR-REC-020 | Email hoặc số giấy tờ trùng thì coi là cùng một người (dùng lại hồ sơ); SĐT hoặc tên + ngày sinh trùng chỉ gợi ý để HR gộp. | SĐT đổi chủ và trùng tên là chuyện thường gặp; tự ghép sai làm lộ dữ liệu sang người khác. | Không. | BA | GIỮ | |
| D-rec-dev2-04 | BR-REC-029 | Tenant tự cấu hình danh mục lý do; khi chưa có dòng nào thì dùng danh sách mặc định trong code. | Tenant dùng được ngay mà không cần seed migration cho từng tenant. | Không. | BA | GIỮ | |
| D-rec-dev2-05 | BR-REC-027 | Mẫu pipeline bắt buộc có NEW, HIRED, REJECTED, WITHDRAWN; recruiter chỉ thêm vòng thường cho từng tin tuyển dụng. | Các vòng bắt buộc là điểm neo của offer, bàn giao và báo cáo phễu. | Không. | BA | GIỮ | |
| D-rec-dev2-06 | BR-REC-032 | Giữ endpoint `/assigned/...` với `rec.application.view_assigned`; `rec.compensation.view` dùng chung cho cả module. Khi tích hợp đã sửa lỗi `hiring_team` lưu sai tên trường (lỗi #9), nên người trong đội tuyển dụng nay thấy đúng hồ sơ. | | Không. | BA; Security | GIỮ | |
| D-rec-dev2-07 | BR-REC-025 | Chưa index full-text nội dung CV. Khi làm (BR-REC-025 mức S), chỉ index phần kinh nghiệm/kỹ năng đã tách, không index phần liên hệ. | Nội dung CV là P3; index nguyên văn sẽ tạo bản sao dữ liệu nhạy cảm không mã hóa. | Không ở vòng này. | BA; Security | GIỮ | |
| D-rec-dev2-08 | — | File test dùng chung `TestReleaseJob`: đã gộp thành một bản khi merge. | | Không. | — | ĐÃ XỬ LÝ | |
| D-rec-dev2-09 | BR-REC-021 | Tài liệu ứng viên gắn ở cấp tenant (ứng viên không thuộc pháp nhân). HR chỉ có phạm vi một pháp nhân sẽ không tải CV lên được; xem lại nếu khách hàng nhiều pháp nhân gặp vướng. | Ứng viên dùng chung cho mọi pháp nhân của tenant (talent pool). Gắn theo pháp nhân của tin tuyển dụng thì một CV sẽ có nhiều chủ sở hữu. | Không. | BA | GIỮ | |

## Dev3: phỏng vấn, phiếu đánh giá, bài đánh giá, offer

| ID | BR | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-dev3-01 | BR-REC-033/034 | Giữ `CalendarConnector` stub (link họp giả, không đọc lịch bận ngoài hệ thống). PO chọn Google hay M365 làm trước khi SaaS làm connector (GAP-052). | Connector lịch thuộc integration hub của SaaS. | Không. | SaaS BA; PO | CHỜ SaaS (GAP-052) | |
| D-rec-dev3-02 | BR-REC-034/045/046 | **Đổi:** dùng luôn cổng ứng viên magic link của Dev4 (D-rec-dev4-02) cho việc ứng viên tự chọn giờ phỏng vấn và chấp nhận/từ chối offer, thay vì để recruiter ghi nhận thay. Khi SaaS có C25 thì thay một chỗ duy nhất (`PortalTokens`). | Module đã có một cổng ứng viên tạm. Để recruiter ghi thay làm mất bằng chứng chính ứng viên đã chấp nhận offer. | Thêm hai thao tác vào cổng: chọn khung giờ, trả lời offer (kèm ghi nhận IP/thời điểm). Giữ `rec.offer.respond` cho trường hợp ứng viên trả lời qua điện thoại. | Architect; Security; BA | ĐỔI | |
| D-rec-dev3-03 | BR-REC-035/045 | Thư cho ứng viên nay đi qua dịch vụ thư của Dev2 (`sendAutomatic`). Nội dung mẫu xem D-rec-int-04. | | Không. | — | ĐÃ XỬ LÝ | |
| D-rec-dev3-04 | P13, Q-08 | Giữ thông báo in-app/email của Core và màn "Phỏng vấn của tôi". Q-08 (lịch ESS có hiện phỏng vấn không) để BA-People/UX chốt. | Core chưa có task chung ngoài workflow. | Không. | BA-People; UX | GIỮ | |
| D-rec-dev3-05 | BR-REC-039 | Kiểm tra thành viên hội đồng là nhân viên đang làm việc bằng `TenantUserDirectory` (user ACTIVE có employment). | Không phụ thuộc quyền xem nhân viên của recruiter. | Không. | Architect | GIỮ | |
| D-rec-dev3-06 | BR-REC-033 | Ngày làm việc Thứ 2–6, trừ ngày lễ của T&A. **Đổi nhỏ:** giờ làm việc mặc định 08:00–17:30 đưa thành setting của tenant. | Giờ hành chính khác nhau giữa các doanh nghiệp. | Thêm setting `rec.interview_working_hours`. | BA | ĐỔI (nhỏ) | |
| D-rec-dev3-07 | BR-REC-033 | Xếp lịch thủ công vào ngày lễ: cho phép, kèm cảnh báo. | Có trường hợp phỏng vấn ngày lễ theo thỏa thuận. | Không. | BA | GIỮ | |
| D-rec-dev3-08 | BR-REC-038 | **Đổi:** dịch vụ thư đã nối xong, nên thêm nhắc ứng viên trước hạn làm bài, dùng mẫu `ASSESSMENT_REMINDER`. | Lý do chưa làm (không có kênh thư) đã hết. | Thêm vào job lựa chọn ứng viên: nhắc trước hạn N giờ (setting). | BA | ĐỔI | |
| D-rec-dev3-09 | BR-REC-042 | `[PO-confirm]`. Khuyến nghị: cho phép lập và gửi offer GROSS. Offer NET chỉ gửi được khi người duyệt đã xác nhận cảnh báo "ước tính chưa tính thuế/bảo hiểm", cho đến khi Payroll có API mô phỏng không gắn employment. | Stub hiện coi gross = net thỏa thuận, nên ứng viên có thể nhận con số sai. Offer là cam kết với ứng viên. | Trong lúc chờ: giữ stub và cảnh báo `simulation-unavailable`; thêm bước xác nhận cảnh báo cho offer NET. Payroll BA tạo story C17 / IF-PAY-P-15. | PO; Payroll BA | `[PO-confirm]`; CHỜ Payroll | |
| D-rec-dev3-10 | BR-REC-043, C-07 | Đồng ý thêm khóa LPS `labour.min_working_age_years` (SaaS LPS thêm khóa, pháp chế xác nhận giá trị). Trong lúc chưa có khóa: chỉ cảnh báo, không chặn. | Tuổi lao động tối thiểu là tham số pháp lý, không hard-code. | Không (đọc khóa khi có). | SaaS BA; pháp chế `[verify-legal]` | GIỮ | |
| D-rec-dev3-11 | BR-REC-041 | Compa-ratio = lương cơ bản / ((min+max)/2) khi band không có midpoint; khi API band trả midpoint thì dùng midpoint. | Cách tính phổ biến khi không có midpoint. | Không. | Payroll BA | GIỮ | |
| D-rec-dev3-12 | BR-REC-044 | Process type `rec.OFFER`, mặc định 2 bước (quản lý đơn vị → HR_ADMIN); tenant thêm bước C&B cho offer ngoài band. | Cùng quy ước với D-rec-dev1-01. | Không. | BA; Architect | GIỮ | |
| D-rec-dev3-13 | BR-REC-046 | Hạn trả lời offer chốt lúc trình duyệt; nếu đã quá hạn khi gửi thì phải tạo phiên bản mới. | Trigger DDL khóa hạn sau DRAFT. Gửi offer đã quá hạn là sai với ứng viên. | Không. | BA | GIỮ | |
| D-rec-dev3-14 | BR-REC-040 | Offer ngoài band phải có lý do ngay cả khi là bản nháp (ràng buộc DDL). UI hiển thị ô lý do ngay khi số tiền vượt band. | Nới ràng buộc DDL cần migration mà không đem lại lợi ích rõ. | Kiểm tra UI hiện ô lý do kịp thời. | BA | GIỮ | |
| D-rec-dev3-15 | BR-REC-032 | Lập/sửa/gửi offer cần cả `rec.offer.manage` và `rec.offer_compensation.view`; chỉ có quyền xem thì số tiền bị ẩn. | Người không được xem lương thì không thể lập offer có lương. | Không. | BA; Security | GIỮ | |
| D-rec-dev3-16 | BR-REC-047 | Đã xử lý: offer đổi trạng thái hồ sơ và giữ chỗ trống qua API của Dev2/Dev1. | | Không. | — | ĐÃ XỬ LÝ | |
| D-rec-dev3-17 | R-07 | **Đổi định nghĩa:** tỷ lệ nhận offer tính theo **hồ sơ ứng tuyển** (phiên bản offer cuối cùng của mỗi hồ sơ đã có kết quả trong kỳ) = (ACCEPTED + RENEGED) / (ACCEPTED + RENEGED + DECLINED + EXPIRED). Không đếm các phiên bản SUPERSEDED và CHANGE_REQUESTED. | Công thức hiện tại đếm từng phiên bản, nên một ứng viên thương lượng ba lần bị tính ba lần ở mẫu số và tỷ lệ bị kéo xuống. RENEGED (đã nhận rồi bội ước) vẫn tính là đã nhận offer; tỷ lệ bội ước báo riêng. | Sửa truy vấn R-07, thêm chỉ số "tỷ lệ bội ước", cập nhật test. | BA | ĐỔI | |
| D-rec-dev3-18 | P13 | Mục "Phỏng vấn của tôi" đặt ở workspace `me`, quyền `rec.scorecard.submit`. | Người phỏng vấn là nhân viên bình thường, không vào phân hệ tuyển dụng. | Không. | UX | GIỮ | |

## Dev4: pre-boarding, bàn giao sang People, giới thiệu ứng viên, chi phí, quyền riêng tư

| ID | BR | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-dev4-01 | BR-REC-050, D7 | `rec.CandidateHired` v1 không mang lương và P3; People kéo gói dữ liệu theo `hire_id` qua `HireHandoffs.pull`. | Sự kiện đi qua outbox và có thể được log hoặc phát lại; dữ liệu P2/P3 không được nằm trong payload (D7, R2-02). | Không. People BA đưa việc gọi `pull` vào story tiêu thụ `rec.CandidateHired`. | Architect; People BA | GIỮ | |
| D-rec-dev4-02 | BR-REC-048, C25 | Chấp nhận cổng magic link tạm của Recruitment, với điều kiện: (1) khóa ký lấy từ kho bí mật/keyring, không để trong file cấu hình, và có quy trình xoay khóa; (2) mỗi lần truy cập ghi audit; (3) thu hồi link khi ẩn danh hóa hoặc khi hồ sơ đóng (đang làm). Dùng chung cho D-rec-dev3-02. Thay bằng C25 khi SaaS có. | GAP-052 chưa có lịch. Không có cổng thì pre-boarding không chạy được. | Làm (1) và (2); thêm test thu hồi khi hồ sơ đóng. | Security; Architect | ĐỔI | |
| D-rec-dev4-03 | BR-REC-048 | **Đổi:** Core đã có `Documents.trustedUpload` (D-rec-int-01), nên cổng nhận scan giấy tờ trực tiếp từ ứng viên (loại `REC_CANDIDATE_SENSITIVE`, có quét virus), không cần HR đính kèm thay. | Lý do chưa làm (không có cách upload khi không có user) đã hết. | Thêm upload vào cổng; giới hạn dung lượng, định dạng và số file theo mục checklist. | Security; BA | ĐỔI | |
| D-rec-dev4-04 | BR-REC-048 | Giữ danh mục checklist mặc định 10 mục, tenant sửa được. Pháp chế xác nhận định dạng MST (10 số, 10-3 số, 12 số CCCD). | | Không. | BA; pháp chế `[verify-legal]` | GIỮ | |
| D-rec-dev4-05 | BR-REC-052, GAP-019 | Giữ hợp đồng sự kiện do phía rec định nghĩa (`people.HireHandoffProcessed`, `people.StartDateChanged`); People BA đưa đúng các trường này vào People §7.2 (GAP-019). | GAP-019 đã đề xuất đúng hai sự kiện này. | Không. | People BA | CHỜ People (GAP-019) | |
| D-rec-dev4-06 | BR-REC-051 | Giữ: chỉ chặn được khi recruiter có quyền xem nhân viên; People vẫn chặn khi xử lý bàn giao. Cùng phụ thuộc C14 với D-rec-dev2-02. | | Không. | People BA | CHỜ People (C14) | |
| D-rec-dev4-07 | BR-REC-050 | Đã xử lý: một cách mã hóa duy nhất cho cả module (lỗi #1–#3). | | Không. | — | ĐÃ XỬ LÝ | |
| D-rec-dev4-08 | BR-REC-055/059 | Giữ: Recruitment tạo consent ref PENDING; việc gửi yêu cầu và ghi nhận đồng ý thuộc SaaS (API ghi consent cho module và cổng ứng viên C25). | Registry đồng ý thuộc SaaS (R2-02 §5 #27). | Không. | SaaS BA | CHỜ SaaS | |
| D-rec-dev4-09 | BR-REC-057, GAP-051 | **Cần Architect chọn một trong hai:** (a) giữ sự kiện `rec.ReferralBonusInstructed` và Payroll tiêu thụ; hoặc (b) theo GAP-051, Rec gọi API đầu vào biến đổi của Payroll (BR-PAY-029). Khuyến nghị **(b)**. Job "đủ điều kiện nhận thưởng" đăng ký vào scheduler SaaS thay cho endpoint gọi tay. | GAP-051 đã đề xuất (b). Gọi API có kết quả đồng bộ (Payroll từ chối được ngay khi kỳ lương đã khóa), sự kiện thì không. | Nếu (b): đổi `ReferralBonusInstructed` thành lời gọi API qua port, giữ trạng thái `pay.ReferralBonusPaid`. Đăng ký job SaaS. | Architect; Payroll BA | ĐỔI (chờ chọn a/b) | |
| D-rec-dev4-10 | BR-REC-058, R-06, R-13, P10 | Phần R-06/R-13 chuyển sang D-rec-int-06/07. P10 (chi phí thực tế cho Payroll/kế toán): không làm sự kiện; số liệu nằm trong báo cáo R-06 và export. | GAP-051 ghi "chi phí thực tế vẫn nằm trong báo cáo của Rec". | Không. | BA | GIỮ | |
| D-rec-dev4-11 | BR-REC-059 | Mã mục đích đồng ý `rec.application_processing`, `rec.talent_pool`, `rec.group_sharing`, `rec.referral_contact`. | Cùng quy ước "mã bắt đầu bằng tên module" của registry SaaS. | Không. | SaaS BA | GIỮ | |
| D-rec-dev4-12 | BR-REC-061, NFR-REC-009, Q-06 | Giữ bộ chạy retention cục bộ ở chế độ **chỉ chạy thử** (dry-run), cùng nguyên tắc SaaS D-dev2-12. Khi nhánh SaaS có `RetentionHandler` được merge: cài handler (category CANDIDATE) và chạy hằng ngày. Thời hạn 12/24 tháng chờ pháp chế (Q-06). | Ẩn danh hóa không hoàn tác được, và thời hạn chưa được xác nhận. | Bảo đảm job tự động không ghi khi chưa bật cờ áp dụng. | Pháp chế `[verify-legal]`; DPO | CHỜ SaaS (SPI) + pháp chế | |
| D-rec-dev4-13 | BR-REC-061/063 | Cần Core thêm API xóa/hủy tài liệu cho module sở hữu. Trong lúc chờ, ẩn danh hóa liệt kê các file còn lại để DPO xử lý tay. | Không xóa được CV và scan thì ẩn danh hóa chưa trọn vẹn. | Không. | Core BA; DPO | CHỜ Core | |
| D-rec-dev4-14 | BR-REC-055/058 | Đã xử lý: form giới thiệu và form chi phí có ô chọn tin tuyển dụng. | | Không. | — | ĐÃ XỬ LÝ | |

## Phát sinh khi tích hợp

| ID | Nội dung | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-int-01 | API mới của Core `Documents.trustedUpload` | Chấp nhận, với điều kiện chỉ dùng cho loại tài liệu module tự sở hữu (giống `trustedLink`, `storeProduced`), và Core review. | Cần cho CV từ trang tuyển dụng và scan từ cổng ứng viên. Vẫn quét virus như upload thường. | Core thêm test cho `trustedUpload`. | Chủ module Core; Architect | GIỮ | |
| D-rec-int-02 | Kiểm tra trùng ứng viên từ trang tuyển dụng | Theo D-rec-dev2-03: chỉ tự ghép khi trùng email; trùng SĐT thì vào danh sách "có thể trùng". | Một quy tắc cho mọi kênh nộp hồ sơ. | Không. | BA | GIỮ | |
| D-rec-int-03 | Rút hồ sơ sau khi HIRED (People hủy tuyển / không đến nhận việc) | Cho phép; lý do có sẵn `NO_SHOW` "Không đến nhận việc". Vị trí trống được mở lại. | Khớp luồng HireCancelled của People. | Không. | BA | GIỮ | |
| D-rec-int-04 | Mẫu thư tự động cho ứng viên | `[PO-confirm]` về giọng văn và thương hiệu. BA soạn nội dung mặc định cho 7 mã: `INTERVIEW_SCHEDULED`, `INTERVIEW_RESCHEDULED`, `INTERVIEW_CANCELLED`, `INTERVIEW_REMINDER`, `ASSESSMENT_ASSIGNED`, `ASSESSMENT_REMINDER`, `OFFER_SENT`; dev đưa vào danh sách mẫu có sẵn, tenant sửa được. | Hiện chưa có mẫu thì không gửi gì, nên tenant mới không có thư nào cho ứng viên. | Thêm mẫu có sẵn sau khi BA gửi nội dung. | BA; PO | `[PO-confirm]` | |
| D-rec-int-05 | Phạm vi ẩn danh hóa | **Đổi:** ngoài nhận xét phiếu đánh giá, xóa thêm ghi chú phỏng vấn và các trường văn bản tự do của offer; giữ điểm số và số tiền offer (đã tách khỏi danh tính) cho thống kê. DPO xác nhận. | Văn bản tự do thường chứa thông tin cá nhân. Số liệu đã tách khỏi người thì không còn là dữ liệu cá nhân. | Bổ sung các cột vào `CandidatePrivacyService.anonymise` kèm test. | DPO; BA | ĐỔI | |
| D-rec-int-06 | R-06 "so với ngân sách": model chưa có ngân sách chi phí tuyển dụng | `[PO-confirm]` phạm vi. Khuyến nghị: Phase 2 thêm ngân sách tuyển dụng theo pháp nhân × năm × hạng mục chi phí (một bảng mới, nhập tay). Nếu PO thấy chưa cần thì bỏ phần "so với ngân sách" khỏi R-06 ở Phase 2. | Ngân sách trong kế hoạch nhân sự là chi phí lương, không dùng để so với chi phí tuyển dụng (quảng cáo, headhunter...). | Nếu làm: migration bảng ngân sách, màn nhập, cột so sánh trong R-06. | PO; BA | `[PO-confirm]` | |
| D-rec-int-07 | R-13 theo recruiter: chưa có danh mục vai trò trong đội tuyển dụng | Chốt danh mục cố định `HIRING_MANAGER`, `RECRUITER`, `INTERVIEWER`, `COORDINATOR`; R-13 nhóm theo người có vai trò `RECRUITER` của tin tuyển dụng. | `hiring_team.role` đang là chuỗi tự do nên không nhóm được. | Kiểm tra mã vai trò khi lưu; dropdown trên UI; thêm chiều "recruiter" cho R-13. | BA | ĐỔI | |

## Việc cần module khác (PM tạo story)

| Module | Việc | Liên quan |
|---|---|---|
| People | API HC thực tế tổng hợp theo đơn vị × vị trí, không phụ thuộc phạm vi quyền người gọi (C11) | D-rec-dev1-03 |
| People | API so khớp người/nhân viên (C14) | D-rec-dev2-02, D-rec-dev4-06 |
| People | Phát `people.HireHandoffProcessed`, `people.StartDateChanged`; tiêu thụ `rec.CandidateHired` và gọi `HireHandoffs.pull` | D-rec-dev4-01, D-rec-dev4-05 (GAP-019) |
| Core | API ghi position/FTE từ kế hoạch nhân sự (C-25) | D-rec-dev1-05 |
| Core | API cây tổ chức cho module khác; sự kiện vị trí ngừng dùng | D-rec-dev1-06, D-rec-dev1-07 |
| Core | API xóa/hủy tài liệu cho module sở hữu; review `trustedUpload` | D-rec-dev4-13, D-rec-int-01 |
| Core | Mã sự kiện thông báo "nhân viên ứng tuyển nội bộ" | D-rec-dev1-16 |
| SaaS | Gửi email/SMS/Zalo tới địa chỉ ngoài qua integration hub | D-rec-dev2-01 |
| SaaS | Định danh ứng viên C25, host trang tuyển dụng, connector lịch (GAP-052) | D-rec-dev1-14, D-rec-dev3-01, D-rec-dev4-02 |
| SaaS | API ghi `consent_record` cho module; merge SPI `RetentionHandler`; khóa LPS `labour.min_working_age_years` | D-rec-dev1-15, D-rec-dev4-08, D-rec-dev4-12, D-rec-dev3-10 |
| Payroll | API mô phỏng gross↔net không gắn employment (C17 / IF-PAY-P-15) | D-rec-dev3-09 |
| Payroll | Đầu vào thưởng giới thiệu (theo lựa chọn ở D-rec-dev4-09) | D-rec-dev4-09 (GAP-051) |

## Việc dev vòng sau nếu các dòng ĐỔI được duyệt

1. D-rec-dev3-02 + D-rec-dev4-02 + D-rec-dev4-03: hoàn thiện cổng ứng viên (khóa ký từ kho bí mật, audit, chọn giờ phỏng vấn, trả lời offer, upload scan).
2. D-rec-dev3-17, D-rec-int-07, D-rec-dev1-18: sửa R-07; thêm chiều recruiter cho R-13; đăng ký các báo cáo rec vào `ReportProvider`.
3. D-rec-int-05: mở rộng phạm vi ẩn danh hóa.
4. D-rec-dev3-08, D-rec-int-04: nhắc làm bài đánh giá; nạp mẫu thư có sẵn (sau khi BA gửi nội dung).
5. Việc nhỏ: D-rec-dev1-04 (cảnh báo on-cost = 0), D-rec-dev1-16 (báo quản lý khi nhân viên ứng tuyển nội bộ), D-rec-dev3-06 (setting giờ làm việc).
6. D-rec-dev4-09: sau khi Architect chọn (a) hoặc (b).

## Ký duyệt

| Vai trò | Người | Ngày | Ghi chú |
|---|---|---|---|
| PM | | | |
| PO | | | Các dòng `[PO-confirm]`: dev1-11, dev3-09, int-04, int-06 |
| Architect | | | |
| Security | | | |
| BA-REC | | | |
