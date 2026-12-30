# Recruitment Phase 2 (module 05): đề xuất quyết định PM/BA, trình PM/PO duyệt

Ngày: 2026-12-22. Người lập: Claude (thay PM/BA soạn đề xuất). Người duyệt: PM, PO; Architect, Security, BA, pháp chế duyệt các dòng được ghi tên.

Cập nhật 2026-12-23: thêm mục "Vòng 2: kết quả và điểm mở mới" (24 điểm D-rec-r2), cập nhật "Việc cần module khác", "Việc dev vòng sau" và "Ký duyệt".
Cập nhật 2026-12-24: thêm mục "Vòng 3: kết quả và điểm mở mới" (13 điểm D-rec-r3).
Cập nhật 2026-12-24 (vòng 4): thêm mục "Vòng 4: kết quả và điểm mở mới" (15 điểm D-rec-r4).
Cập nhật 2026-12-24 (vòng 5): thêm mục "Vòng 5: kết quả và điểm mở mới" (10 điểm D-rec-r5).
Cập nhật 2026-12-24 (vòng 6): thêm mục "Vòng 6: kết quả và điểm mở mới" (8 điểm D-rec-r6).

Đầu vào:
- mục "Cần PM/BA chốt" trong báo cáo `2026-12-21-rec-p2-dev1..4.md` (59 điểm D-rec-dev);
- mục "Kết quả tích hợp" trong `2026-12-21-rec-phase2-plan.md` (7 điểm D-rec-int);
- vòng 2: mục "Cần PM/BA chốt" trong báo cáo `2026-12-23-rec-p2-r2-dev1..4.md` (21 điểm) và bước tích hợp vòng 2 (3 điểm).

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

## Vòng 2: kết quả và điểm mở mới

Vòng 2 (2026-12-23) làm các dòng ĐỔI theo kế hoạch `2026-12-23-rec-p2-round2-plan.md`, trước khi file này được ký. Nếu người duyệt sửa hoặc không đồng ý một dòng ĐỔI thì dev điều chỉnh lại ở vòng sau.

### Các dòng ĐỔI đã làm

Đã merge vào `rec/p2` theo thứ tự Dev4 → Dev3 → Dev1 → Dev2, cộng commit tích hợp 89e161d.

| ID | Kết quả | Commit |
|---|---|---|
| D-rec-dev1-04 | Kế hoạch nhân sự cảnh báo `on-cost-rate-zero` khi tỷ lệ chi phí NSDLĐ của pháp nhân hoặc của dòng kế hoạch bằng 0 (chi tiết, danh sách kế hoạch, danh sách phiên bản). | 8b1fcc8 |
| D-rec-dev1-16 | Setting `rec.internal_applicant_notify_manager` mặc định bật. Mã thông báo `rec.InternalApplicationSubmitted` (in-app + email, vi/en, chỉ mã nhân viên và chức danh). Chống gửi lặp 24 giờ. Hạn chế: xem D-rec-r2-dev1-01. | c384907 |
| D-rec-dev1-18 | `RecruitmentReportProvider` đăng ký 13 báo cáo rec vào catalogue SaaS. R-01, R-02 có cột riêng; R-03..R-13 dạng dọc (D-rec-r2-dev1-04). | 00a5e6b |
| D-rec-int-07 | Danh mục vai trò cố định (`HIRING_MANAGER`, `RECRUITER`, `INTERVIEWER`, `COORDINATOR`); mã khác trả 422 `invalid-team-role`; dropdown trên form. R-13 có chiều recruiter (Dev2). | 891c4b7 + nhánh Dev2 |
| D-rec-int-05 | Ẩn danh hóa xóa thêm: ghi chú trong phiếu đánh giá, địa điểm/link phỏng vấn, link và mã bài đánh giá, nhận xét trả lời offer, giải trình ngoài khung của offer (thay bằng dấu `ANONYMISED`), IP trả lời offer (thêm khi tích hợp). Điểm số và số tiền offer giữ lại. | nhánh Dev2 + 89e161d |
| D-rec-dev3-02 | Ứng viên chọn giờ phỏng vấn và trả lời offer qua cổng (link mục đích `INTERVIEW`, `OFFER`). Offer lưu kênh trả lời, IP, link đã dùng; audit `OFFER_RESPONSE`. | f391967 |
| D-rec-dev3-06 | Setting `rec.interview_working_hours` theo tenant/pháp nhân, mặc định 08:00–17:30. | 4bb39d5 |
| D-rec-dev3-08 | Nhắc làm bài đánh giá trước hạn (setting `rec.assessment_reminder_hours`, mặc định 24, 0 = tắt), mỗi bài nhắc một lần. Sửa kèm lỗi: thư tự động gửi từ job không có người dùng bị lỗi "No user account bound". | 808cb8d |
| D-rec-dev3-17 | R-07 tính tỷ lệ nhận offer theo hồ sơ (phiên bản offer cuối có kết quả trong kỳ); thêm tỷ lệ bội ước. | 1863463 |
| D-rec-dev4-02 | Khóa ký link cổng theo tenant, lấy từ `DataKeys`, có phiên bản, thời gian ân hạn 7 ngày khi xoay, xoay tay hoặc tự động khi khóa quá 90 ngày; audit `PORTAL_ACCESS`; trigger thu hồi link khi hồ sơ bị loại/rút/đóng. Quyền mới `rec.portal_key.manage`. | 5c05f25 |
| D-rec-dev4-03 | Ứng viên upload scan cho từng mục pre-boarding qua cổng (giới hạn số file, dung lượng, định dạng theo loại mục), lưu bằng `trustedUpload`, có quét virus; HR chỉ xác nhận được khi mọi scan đã sạch. | baf9eb8 |

Chưa làm: D-rec-dev4-09 (chờ Architect chọn a/b), D-rec-int-04 (chờ nội dung mẫu thư từ BA/PO).

Kết quả test sau tích hợp: backend toàn bộ 1572 test, 0 lỗi, 4 bỏ qua; frontend `tsc` và eslint sạch, vitest 84 file / 620 test đạt.

### Tóm tắt điểm mở mới

| Nhóm | Số điểm | GIỮ | ĐỔI | ĐÃ XỬ LÝ | CHỜ module khác | `[PO-confirm]` |
|---|---|---|---|---|---|---|
| Dev1 | 4 | 1 | 1 | 0 | 2 | 0 |
| Dev2 | 5 | 4 | 0 | 0 | 1 | 0 |
| Dev3 | 6 | 1 | 2 | 2 | 0 | 1 |
| Dev4 | 6 | 2 | 2 | 0 | 1 | 1 |
| Tích hợp vòng 2 | 3 | 1 | 1 | 1 | 0 | 0 |
| **Cộng** | **24** | **9** | **6** | **3** | **4** | **2** |

D-rec-r2-dev3-05 và D-rec-r2-dev4-05 cùng hỏi về trang cổng ứng viên; đề xuất duyệt chung một lần.

Cần xem trước khi đưa cổng ứng viên lên môi trường thật:
1. D-rec-r2-dev4-01: chưa có `DataKeys` thật, nên cổng ứng viên đóng trên môi trường thật.
2. D-rec-r2-dev4-04: giới hạn upload 1 MB mặc định của Spring chặn mọi upload lớn hơn, ở mọi module.
3. D-rec-r2-dev3-05 / D-rec-r2-dev4-05: chưa có trang cổng ứng viên.

### Dev1 (vòng 2)

| ID | Liên quan | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r2-dev1-01 | D-rec-dev1-16 | People thêm API không lọc theo phạm vi quyền người gọi, trả quản lý trực tiếp hiện tại của một employment (giống `approvalSubject`); hoặc Core thêm kiểu người nhận "quản lý trực tiếp của employment". Trong lúc chờ: chỉ gửi khi tenant cấp `hr.employee.view` phạm vi SELF cho nhân viên, nếu không thì bỏ qua. | Vai trò ESS mặc định không có `hr.employee.view`, nên với cấu hình mặc định không ai nhận được thông báo. Không nên mở rộng quyền xem hồ sơ chỉ để gửi thông báo. | Khi có API: thay adapter `PeopleInternalApplicantManager`. | People BA; Architect | CHỜ People | |
| D-rec-r2-dev1-02 | D-rec-int-02, D-rec-dev2-03 | **Đổi:** hồ sơ nội bộ dò trùng theo nhân viên (`internal_employment_id`) × tin tuyển dụng. Nộp lại cùng tin thì trả 409 như trùng email; nộp tin khác thì dùng lại hồ sơ ứng viên của nhân viên đó. | Hồ sơ nội bộ không có email nên hiện mỗi lần nộp tạo thêm một ứng viên và một hồ sơ ứng tuyển, làm sai pipeline và báo cáo. | Dò trùng theo employment trước khi gọi intake; test cho nộp lại cùng tin và tin khác. | BA | ĐỔI | |
| D-rec-r2-dev1-03 | D-rec-int-07 | Giữ ô nhập mã tài khoản cho thành viên đội tuyển dụng (như panel phỏng vấn). Khi Core xuất `UserPicker` dùng chung cho module khác thì thay cho cả hai chỗ. Không cần migration vai trò cũ vì module chưa chạy thật. | Rec không được import thẳng từ `modules/core` của frontend (quy tắc boundaries). | Thay khi có picker dùng chung. | Core BA; Architect | CHỜ Core | |
| D-rec-r2-dev1-04 | D-rec-dev1-18 | Giữ R-03..R-13 dạng dọc (mỗi dòng một chỉ tiêu) ở Phase 2. Cột riêng chỉ làm khi BA có mẫu báo cáo cụ thể. | Xuất Excel rồi pivot được. Sau tích hợp, lời gọi tới service của Dev2/Dev3 đã biên dịch và test đạt. | Không. | BA | GIỮ | |

### Dev2 (vòng 2)

| ID | Liên quan | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r2-dev2-01 | D-rec-int-05 | Giữ `rec.offer.benefits` và `bonus_terms` khi ẩn danh hóa. | Đây là điều khoản của gói đãi ngộ, giống số tiền offer; không mô tả người ứng viên. | Không. | DPO | GIỮ | |
| D-rec-r2-dev2-02 | D-rec-int-05 | Giải trình ngoài khung của offer được thay bằng dấu `ANONYMISED` thay vì để trống. | Ràng buộc `offer_oob_ck` bắt buộc offer ngoài khung có giải trình; cùng cách với `candidate.full_name`. | Không. | DPO | GIỮ | |
| D-rec-r2-dev2-03 | D-rec-int-07, R-13 | Một hire có hai recruiter thì tính cho cả hai; báo cáo ghi chú rằng tổng các dòng có thể lớn hơn số hire. | Đơn giản, minh bạch. Chia tỷ lệ cần quy tắc mà BRD không có. | Không. | BA | GIỮ | |
| D-rec-r2-dev2-04 | D-rec-int-07, R-13 | "Tin không có đội" nghĩa là tin không có ai vai trò `RECRUITER`; khi đó lấy recruiter của yêu cầu tuyển dụng. | Tin chỉ có quản lý tuyển dụng vẫn cần quy về một recruiter để R-13 không bỏ sót. | Không. | BA | GIỮ | |
| D-rec-r2-dev2-05 | D-rec-int-05, GAP-052 | Sự kiện lịch đã tạo ở Google/M365 (có tên ứng viên) được xóa khi có connector lịch. Trong lúc chờ, ẩn danh hóa liệt kê các sự kiện này cho DPO xử lý tay, giống cách làm với file ở D-rec-dev4-13. | Dữ liệu nằm ngoài hệ thống; chưa có API để xóa. | Thêm `calendar_event_refs` vào danh sách "còn lại" của kết quả ẩn danh hóa; sau đó gọi connector khi có. | DPO; SaaS BA | CHỜ SaaS | |

### Dev3 (vòng 2)

| ID | Liên quan | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r2-dev3-01 | D-rec-dev3-17, R-07 | ACCEPTED/DECLINED tính theo ngày trả lời; EXPIRED theo ngày sau hạn trả lời. **Đổi** với RENEGED: thêm cột `reneged_at`, ghi khi chuyển sang RENEGED, R-07 tính theo ngày đó; dữ liệu không có cột thì dùng ngày trả lời. | Bội ước thường xảy ra vài tuần sau khi nhận; tính theo ngày nhận làm tỷ lệ bội ước rơi sai kỳ. | Migration thêm cột; ghi khi chuyển trạng thái; sửa truy vấn R-07 và test. | BA | ĐỔI | |
| D-rec-r2-dev3-02 | D-rec-dev3-08 | Giữ: bài giao khi còn dưới N giờ tới hạn thì được nhắc ở lần chạy job kế tiếp. | Ứng viên vẫn cần được nhắc hạn gấp; thư giao bài và thư nhắc có nội dung khác nhau. | Không. | BA | GIỮ | |
| D-rec-r2-dev3-03 | D-rec-int-05 | Đã xử lý khi tích hợp: ẩn danh hóa xóa `rec.offer.response_client_ip` (`response_comment` Dev2 đã xóa). | | Không. | — | ĐÃ XỬ LÝ | |
| D-rec-r2-dev3-04 | Merge Dev3/Dev4 | Đã kiểm tra khi tích hợp: Dev4 không đổi ràng buộc mục đích link cổng, nên danh sách của Dev3 (`PREBOARDING`, `PRIVACY`, `INTERVIEW`, `OFFER`) là bản cuối. | | Không. | — | ĐÃ XỬ LÝ | |
| D-rec-r2-dev3-05 | D-rec-dev3-02, D-rec-dev4-02/03, ADR-0013 | `[PO-confirm]` có làm trang cổng ứng viên ở Phase 2 không. Khuyến nghị: làm một trang cổng tối giản (route công khai, đọc token từ phần `#` của link) cho 4 việc: chọn giờ phỏng vấn, trả lời offer, checklist pre-boarding, upload scan. Architect chọn đặt trong SPA hiện tại hay cùng trang tuyển dụng SSR theo ADR-0013, và chốt `yhrm.recruitment.portal.base-url`. | API cổng đã đủ nhưng ứng viên chưa có giao diện để dùng; không có trang thì các tính năng vòng 2 chưa dùng được với ứng viên thật. | Nếu duyệt: trang cổng 4 màn hình, i18n vi/en, test. | PO; Architect | `[PO-confirm]` | |
| D-rec-r2-dev3-06 | D-rec-int-04 | **Đổi:** tách mã mẫu thư mời chọn giờ `INTERVIEW_SLOTS_PROPOSED` (có `{{portalLink}}`) khỏi `INTERVIEW_SCHEDULED` (xác nhận lịch). Danh sách mẫu mặc định ở D-rec-int-04 thành 8 mã. | Hai thư có nội dung và lời kêu gọi khác nhau; một mẫu cho hai mục đích dễ gửi sai nội dung. | Thêm mã, đổi chỗ gửi khi đề xuất giờ, test. | BA | ĐỔI | |

### Dev4 (vòng 2)

| ID | Liên quan | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r2-dev4-01 | D-rec-dev4-02 | SaaS cung cấp bản cài đặt `DataKeys` cho môi trường thật (OpenBao transit) trước khi bật cổng ứng viên. Trong lúc chờ, cổng trả 503 `keyring-unavailable`, không quay về khóa trong cấu hình. | Quay về khóa cấu hình sẽ mất hết lợi ích của D-rec-dev4-02. | Không (phía Rec). | Security; SaaS BA | CHỜ SaaS | |
| D-rec-r2-dev4-02 | D-rec-dev4-02 | Chấp nhận link phát trước thay đổi này hết hiệu lực; HR phát lại nếu cần. | Module chưa chạy thật. | Không. | BA | GIỮ | |
| D-rec-r2-dev4-03 | D-rec-dev4-02 | Giữ: quản trị tenant xoay khóa (quyền `rec.portal_key.manage`, đánh dấu privileged); tự xoay khi phát link mà khóa quá 90 ngày. Không cần job xoay định kỳ cho mọi tenant. | Khóa thuộc dữ liệu của tenant; xoay "lười" đủ bảo đảm tuổi khóa mà không thêm job. | Không. | Security | GIỮ | |
| D-rec-r2-dev4-04 | D-rec-dev4-03 | **Đổi (cấu hình chung):** đặt `spring.servlet.multipart.max-file-size=10MB` (bằng giới hạn loại tài liệu của Core) và `max-request-size=20MB` trong cấu hình chung của ứng dụng. | Hiện giới hạn mặc định 1 MB của Spring chặn mọi upload lớn hơn ở mọi module, kể cả scan 5 MB của cổng; test không phát hiện vì chạy qua MockMvc. | Sửa `application.yml` (chủ cấu hình chung làm hoặc duyệt); thêm một test có giới hạn thật. | Architect | ĐỔI | |
| D-rec-r2-dev4-05 | D-rec-dev4-03 | Duyệt chung với D-rec-r2-dev3-05. | | | PO; Architect | `[PO-confirm]` | |
| D-rec-r2-dev4-06 | D-rec-dev2 (file ứng viên) | **Đổi (sửa lỗi):** danh sách file ứng viên dùng phiên bản mới nhất khi tài liệu chưa quét xong (`current_version_no = 0`) và hiện trạng thái "đang quét". | Hiện file đang quét hiện tên và định dạng trống. | Sửa `CandidateFileService.list`, test. | — | ĐỔI | |

### Phát sinh khi tích hợp vòng 2

| ID | Nội dung | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r2-int-01 | Trigger khóa offer `rec.tg_offer_guard` bị định nghĩa lại ở 2 nhánh (Dev2 `V202612241100`, Dev3 `V202612241210`); bản chạy sau làm mất ngoại lệ ẩn danh hóa của Dev2. | Đã xử lý: migration `V202612241400` gộp cả hai; test ẩn danh hóa kiểm tra thêm IP trả lời offer. Quy tắc cho vòng sau: hàm/trigger dùng chung phải ghi trong kế hoạch vòng, chỉ một dev sửa. | Hai nhánh không xung đột file nên git và test từng nhánh không phát hiện. | Không. | Architect | ĐÃ XỬ LÝ | |
| D-rec-r2-int-02 | Thông báo `plan.prefilled` không hiện số vì dùng `{{…}}` trong khi i18n frontend dùng `{…}` (lỗi có từ vòng 1). | **Đổi (sửa lỗi):** sửa khóa vi/en; rà các khóa `{{` khác của recruitment. | Người dùng không biết bao nhiêu dòng đã được tạo/cập nhật. | Sửa i18n, kiểm tra bằng test. | — | ĐỔI | |
| D-rec-r2-int-03 | `prettier --check` báo lệch định dạng ở nhiều file planning, kể cả file không sửa ở vòng 2. | Giữ, không dọn trong vòng này. Dọn bằng một commit định dạng riêng khi không có nhánh rec song song. | Dọn định dạng giữa lúc nhiều nhánh đang mở sẽ gây xung đột merge. | Một commit `prettier --write` riêng. | — | GIỮ | |

## Vòng 3: kết quả và điểm mở mới

Vòng 3 (2026-12-24) làm 6 dòng ĐỔI của vòng 2 theo kế hoạch `2026-12-24-rec-p2-round3-plan.md`, trước khi các dòng đó được ký. Đã merge vào `rec/p2` theo thứ tự Dev4 → Dev2 → Dev1 → Dev3.

### Các dòng ĐỔI vòng 2 đã làm

| ID | Kết quả | Commit |
|---|---|---|
| D-rec-r2-dev4-04 | Giới hạn upload chung 10 MB/file, 20 MB/request; vượt thì 413 `upload-too-large` (problem JSON), không còn 500. Thêm `server.tomcat.max-swallow-size: 30MB` để trình duyệt nhận được 413 thay vì bị ngắt kết nối (xem D-rec-r3-dev4-02). Test qua Tomcat thật `UploadLimitIT`. | e878c3c8 |
| D-rec-r2-dev4-06 | Danh sách file ứng viên hiện tên, định dạng, dung lượng và trạng thái quét virus của file đang quét; nút tải khóa cho tới khi file sạch; danh sách tự tải lại khi còn file đang quét. | 19e10cf3 |
| D-rec-r2-dev1-02 | Hồ sơ nội bộ dò trùng theo nhân viên × tin tuyển dụng: nộp lại cùng tin trả 409 `already-applied`; tin khác dùng lại hồ sơ ứng viên của nhân viên. Index `application_internal_employment_uq` (unique nếu dữ liệu chưa có bản trùng). | 4724cba5 |
| D-rec-r2-int-02 | Sửa cú pháp biến dịch ở `plan.prefilled` và `opening.imported`; thêm test chặn `{{` trong file dịch recruitment. | 97bd72d7 |
| D-rec-r2-dev3-01 | Cột `rec.offer.reneged_at`; R-07 tính bội ước theo ngày đó (dữ liệu cũ lấy ngày trả lời); trang offer hiện "Bội ước lúc". Trigger khóa offer định nghĩa lại từ bản `V202612241400`, giữ nguyên các ngoại lệ cũ. | 69a31cb7 |
| D-rec-r2-dev3-06 | Mã mẫu `INTERVIEW_SLOTS_PROPOSED` cho thư mời chọn giờ; `INTERVIEW_SCHEDULED` chỉ để xác nhận lịch. Danh sách 8 mã mẫu tự động ở backend và frontend. | 07c401db |

Kết quả test sau tích hợp (sau khi xử lý D-rec-r3-int-01): backend `:app:test` 1576 test, 0 lỗi, 4 bỏ qua, và `:app:realServerTest` 1/1 đạt; frontend `tsc` và eslint sạch, vitest 84 file / 627 test đạt.

### Tóm tắt điểm mở mới

| Nhóm | Số điểm | GIỮ | ĐỔI | ĐÃ XỬ LÝ | CHỜ module khác | `[PO-confirm]` |
|---|---|---|---|---|---|---|
| Dev1 | 3 | 1 | 2 | 0 | 0 | 0 |
| Dev2 | 2 | 1 | 0 | 0 | 1 | 0 |
| Dev3 | 4 | 4 | 0 | 0 | 0 | 0 |
| Dev4 | 3 | 1 | 2 | 0 | 0 | 0 |
| Tích hợp vòng 3 | 1 | 0 | 0 | 1 | 0 | 0 |
| **Cộng** | **13** | **7** | **4** | **1** | **1** | **0** |

Cần Architect xem trước: D-rec-r3-dev4-01 (giới hạn upload chung đang thấp hơn mặc định 20 MB của Core).

### Điểm mở vòng 3

| ID | Liên quan | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r3-dev1-01 | D-rec-r2-dev1-02 | Không làm script dọn dữ liệu trùng. Nếu một database có bản trùng (migration ghi WARNING và tạo index thường), DBA gộp tay rồi chạy lại khối tạo index trong migration. | Module chưa chạy thật nên chưa có dữ liệu trùng; kiểm tra ở tầng ứng dụng vẫn trả 409. | Không. | Architect | GIỮ | |
| D-rec-r3-dev1-02 | D-rec-r2-dev1-02 | **Đổi:** HR thêm hồ sơ có `internalEmploymentId` trùng nhân viên × tin cũng được kiểm tra trước và trả 409 `already-applied` kèm mã hồ sơ cũ, thay vì 409 `data-conflict` chung. | Một quy tắc và một thông báo cho mọi kênh nộp hồ sơ nội bộ. | Kiểm tra trước trong đường HR; test. | BA | ĐỔI | |
| D-rec-r3-dev1-03 | D-rec-r2-dev1-02 | **Đổi:** bảng tin nội bộ (ESS) hiện câu riêng cho `already-applied` ("Bạn đã ứng tuyển vị trí này"), vi/en. | Hiện nhân viên chỉ thấy lỗi chung. | i18n + vitest. | BA | ĐỔI | |
| D-rec-r3-dev2-01 | D-rec-r2-dev4-06 | Giữ: nếu file có phiên bản đã sạch thì danh sách hiện phiên bản đó (đúng bản sẽ tải về), kể cả khi có bản mới hơn đang quét. | Người dùng thấy đúng thứ họ tải được. Hiện file ứng viên chỉ có một phiên bản. | Không. | BA | GIỮ | |
| D-rec-r3-dev2-02 | D-rec-dev4-13 | File nhiễm mã độc giữ trong danh sách, bị khóa tải. Việc gỡ file chờ API xóa/hủy tài liệu của Core (D-rec-dev4-13); khi có thì thêm nút "gỡ file" cho HR. | Rec không tự xóa được tài liệu Core. | Thêm nút khi có API. | Core BA; Security | CHỜ Core | |
| D-rec-r3-dev3-01 | D-rec-r2-dev3-06 | Chấp nhận: mẫu `INTERVIEW_SCHEDULED` tenant đã soạn ở vòng 2 kèm link cổng không được chuyển đổi tự động. | Module chưa chạy thật; mẫu mặc định chưa có (D-rec-int-04). | Không. | BA | GIỮ | |
| D-rec-r3-dev3-02 | D-rec-r2-dev3-01 | Không bổ sung ngày bội ước cho offer cũ; R-07 lấy ngày trả lời. | Module chưa chạy thật nên không có dữ liệu cũ đáng kể. | Không. | BA | GIỮ | |
| D-rec-r3-dev3-03 | D-rec-r2-dev3-01 | Giữ bội ước là trạng thái cuối (ràng buộc `offer_reneged_at_ck`). | BRD không có luồng hủy bội ước. Nếu sau này có thì nới ràng buộc. | Không. | BA | GIỮ | |
| D-rec-r3-dev3-04 | D-rec-int-04 | Giữ danh sách 8 mã mẫu chép ở backend và frontend. Khi BA gửi nội dung mẫu mặc định (D-rec-int-04) thì chuyển thành mẫu có sẵn và để frontend đọc danh sách qua API. | Tránh làm API riêng cho một danh sách sắp thay đổi. | Làm cùng D-rec-int-04. | BA | GIỮ | |
| D-rec-r3-dev4-01 | D-rec-r2-dev4-04 | **Đổi:** nâng giới hạn upload chung lên 20 MB/file, 40 MB/request (và `max-swallow-size` 50 MB) để khớp mặc định 20 MB của Core (`core.document.max_upload_mb`). Giới hạn riêng của từng loại tài liệu và của rec (CV, scan) vẫn áp dụng bên dưới với lỗi 422. | Con số 10 MB trong D-rec-r2-dev4-04 dựa trên nhận định sai rằng Core giới hạn 10 MB; hiện tài liệu Core 10–20 MB bị từ chối và setting tenant trên 10 MB không có tác dụng. | Sửa `application.yml`, cập nhật `UploadLimitIT`. | Architect; Core BA | ĐỔI | |
| D-rec-r3-dev4-02 | D-rec-r2-dev4-04 | Giữ `server.tomcat.max-swallow-size` (30 MB, hoặc 50 MB nếu duyệt D-rec-r3-dev4-01). Hạ tầng đặt giới hạn body ở proxy/ingress không thấp hơn `max-request-size`. | Không có setting này, request quá lớn bị ngắt kết nối thay vì nhận 413. Cái giá là server đọc bỏ tối đa chừng ấy dữ liệu cho mỗi request bị từ chối. | Hạ tầng cấu hình proxy khi có. | Architect; DevOps | GIỮ | |
| D-rec-r3-dev4-03 | D-rec-r2-dev4-04 | **Đổi:** frontend có câu vi/en cho `upload-too-large` và kiểm tra dung lượng file trước khi gửi (theo giới hạn chung). | Người dùng biết ngay file quá lớn, không phải chờ upload xong mới bị từ chối. | Hàm kiểm tra dùng chung cho các ô upload; i18n; vitest. | BA | ĐỔI | |

### Phát sinh khi tích hợp vòng 3

| ID | Nội dung | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r3-int-01 | Chạy toàn bộ test backend sau merge thì test JVM hết bộ nhớ (heap 768 MB) ở `UploadLimitIT`: test này tạo thêm một Spring context có server thật, nằm cạnh các context đã cache. | Đã xử lý: test có tag `real-server` chạy trong JVM riêng (task `:app:realServerTest`, tự chạy sau `:app:test`). Quy tắc: test cần server thật dùng tag này. | Khi dev chạy riêng test recruitment thì ít context hơn nên không lộ lỗi. | Không. | Architect | ĐÃ XỬ LÝ | |

## Vòng 4: kết quả và điểm mở mới

Vòng 4 (2026-12-24) làm 4 dòng ĐỔI của vòng 3 theo kế hoạch `2026-12-24-rec-p2-round4-plan.md`, trước khi các dòng đó được ký. Đã merge vào `rec/p2` theo thứ tự Dev3 → Dev4 → Dev1 → Dev2, không xung đột.

### Các dòng ĐỔI vòng 3 đã làm

| ID | Kết quả | Commit |
|---|---|---|
| D-rec-r3-dev4-01 | Giới hạn upload chung 20 MB/file, 40 MB/request, `max-swallow-size` 50 MB. Lỗi 413 `upload-too-large` nay có `maxUploadBytes` đúng với giới hạn bị vượt (trước đây Spring trả -1 nên thuộc tính bị bỏ). Tài liệu Core 12 MB được nhận; giới hạn của tenant, của mục pre-boarding và của CV vẫn trả 422 riêng. Test qua Tomcat thật `UploadLimitIT`. | d191d5fb |
| D-rec-r3-dev4-03 | Câu vi/en cho `upload-too-large` dùng được ở mọi module, có số MB. Hằng số `MAX_UPLOAD_BYTES` (20 MB) ở một chỗ (`frontend/src/shared/api/upload.ts`) và `useFeedback().uploadAllowed(file)` để chặn file quá lớn trước khi gửi; đã áp vào tab file ứng viên và ô CV của bảng tin nội bộ. | 876851ec, 25c2a718 |
| D-rec-r3-dev1-02 | HR thêm hồ sơ có `internalEmploymentId` trùng nhân viên × tin: kiểm tra trước khi ghi và trả 409 `already-applied` kèm `applicationId`, `candidateId`; không tạo thêm hồ sơ ứng viên. Áp cả khi nhân viên đã nộp trên bảng tin nội bộ. | 67a4cc92 |
| D-rec-r3-dev1-03 | Frontend chưa có trang bảng tin nội bộ nên đã làm trang tối giản `/recruitment/internal-board` (danh sách, chi tiết, nộp hồ sơ kèm câu hỏi sàng lọc và CV), quyền `rec.internal_board.self`. Lỗi 409 `already-applied` hiện "Bạn đã ứng tuyển vị trí này" thay vì câu dành cho HR. | eb12075e |

Kết quả test sau tích hợp: backend `:app:test` 1580 test, 0 lỗi, 4 bỏ qua, và `:app:realServerTest` 2/2 đạt; frontend `tsc` sạch, vitest 86 file / 639 test đạt.

### Tóm tắt điểm mở mới

| Nhóm | Số điểm | GIỮ | ĐỔI | ĐÃ XỬ LÝ | CHỜ module khác | `[PO-confirm]` |
|---|---|---|---|---|---|---|
| Dev1 | 2 | 1 | 1 | 0 | 0 | 0 |
| Dev2 | 5 | 2 | 2 | 1 | 0 | 0 |
| Dev3 | 4 | 2 | 0 | 1 | 1 | 0 |
| Dev4 | 4 | 2 | 0 | 1 | 1 | 0 |
| **Cộng** | **15** | **7** | **3** | **3** | **2** | **0** |

Cần Architect xem: D-rec-r4-dev3-04 (heap khi upload lớn), D-rec-r4-dev2-05 (lớp bọc fetch trong test frontend dùng chung).

### Điểm mở vòng 4

| ID | Liên quan | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r4-dev1-01 | D-rec-r3-dev1-02 | **Đổi:** HR thêm nhân viên vào tin khác mà không chọn `candidateId` thì dùng lại hồ sơ ứng viên mà hồ sơ nội bộ cũ của nhân viên đang dùng, giống bảng tin nội bộ. | Một nhân viên một hồ sơ ứng viên; tránh phải gộp tay. | Dùng lại ứng viên theo `internalEmploymentId` trong `ApplicationIntake`; test. | BA | ĐỔI | |
| D-rec-r4-dev1-02 | D-rec-r3-dev1-02 | Giữ: đường HR không kiểm tra `internalEmploymentId` còn hiệu lực ở People. | HR chọn nhân viên từ danh sách; kiểm tra cần API People không lọc theo phạm vi quyền (đã có trong "Việc cần module khác"). | Không. | BA | GIỮ | |
| D-rec-r4-dev2-01 | D-rec-r3-dev1-03 | **Đổi:** trang bảng tin nội bộ thêm lọc theo đơn vị, địa điểm, cấp bậc (API đã hỗ trợ). Trang "Hồ sơ ứng tuyển nội bộ của tôi" chỉ làm nếu BA yêu cầu (cần API mới). | Dòng D-rec-r3-dev1-03 giả định trang đã có; vòng 4 làm bản tối giản, chỉ có ô tìm và tối đa 50 tin. | Bộ lọc + vitest. | BA | ĐỔI | |
| D-rec-r4-dev2-02 | D-rec-r3-dev1-03 | Giữ trang trong khu tuyển dụng, cùng chỗ với "Giới thiệu của tôi". Khi shell ESS của SaaS nhận mục menu từ module thì chuyển sang. | Tránh sửa shell ESS dùng chung. | Không. | BA; SaaS BA | GIỮ | |
| D-rec-r4-dev2-03 | D-rec-r3-dev4-03 | Ô CV của bảng tin nội bộ kiểm tra dung lượng trước khi gửi (trùng D-rec-r4-dev4-01). | Hai nhánh song song nên nối khi tích hợp. | Không. | PM | ĐÃ XỬ LÝ (25c2a718) | |
| D-rec-r4-dev2-04 | D-rec-r3-dev1-03 | Giữ câu hỏi sàng lọc không bắt buộc trên trang ESS. | API câu hỏi chưa có cờ bắt buộc; knock-out chỉ là cờ tham khảo. | Không. | BA | GIỮ | |
| D-rec-r4-dev2-05 | Kỹ thuật | **Đổi:** sửa lớp bọc fetch trong `frontend/src/test/setup.ts` để phần multipart dạng Blob đi qua MSW nguyên vẹn (hiện thành chuỗi `"[object File]"`). | Test upload phải spy `fetch` để né lỗi; trình duyệt thật không bị. | Sửa `setup.ts`, bỏ spy trong test bảng tin. | Architect | ĐỔI | |
| D-rec-r4-dev3-01 | D-rec-r3-dev4-03 | Câu `upload-too-large` viết chung cho cả giới hạn file và request ("Tệp tải lên quá lớn: vượt giới hạn X MB…"). Chưa thêm thuộc tính `uploadLimit: file\|request`. | 413 với 3 × 15 MB báo `maxUploadBytes` = 40 MB; câu "tệp tối đa X MB" sẽ sai. | Không. | BA | ĐÃ XỬ LÝ (25c2a718) | |
| D-rec-r4-dev3-02 | D-rec-r3-dev4-01 | Core giới hạn setting `core.document.max_upload_mb` tối đa 20. | Giá trị trên 20 không có tác dụng vì servlet chặn ở 20 MB. | Validation trong Core settings. | Core BA | CHỜ Core | |
| D-rec-r4-dev3-03 | D-rec-r3-dev4-01 | Chấp nhận `maxUploadBytes` đọc từ exception của Tomcat qua reflection; đổi container thì thuộc tính có thể vắng, mã 413 vẫn giữ. | Ứng dụng chạy Tomcat nhúng; `UploadLimitIT` báo nếu Tomcat đổi hành vi. | Không. | Architect | GIỮ | |
| D-rec-r4-dev3-04 | D-rec-r3-dev4-01 | Ghi nhận: tài liệu Core giữ cả nội dung trong bộ nhớ, mỗi upload đồng thời có thể chiếm tới ~40 MB heap. Tính vào heap production; chuyển sang stream khi có object storage thật. | Giới hạn gấp đôi so với vòng 3. | Không (vòng này). | Architect | GIỮ | |
| D-rec-r4-dev4-01 | D-rec-r3-dev4-03 | Nối ô CV bảng tin nội bộ sang hàm kiểm tra chung (cùng D-rec-r4-dev2-03). | | Không. | PM | ĐÃ XỬ LÝ (25c2a718) | |
| D-rec-r4-dev4-02 | D-rec-r3-dev4-03 | Các ô upload của Core, People, T&A, SaaS, Platform thêm `feedback.uploadAllowed(file)` vào `beforeUpload` trong vòng sau của từng module (danh sách file trong báo cáo Dev4). Câu 413 đã hiện đúng ở mọi module. | Rec không sửa file của module khác. | Mỗi module một dòng cho mỗi ô. | PM các module | CHỜ module khác | |
| D-rec-r4-dev4-03 | D-rec-r3-dev4-01 | Giữ kiểm tra theo từng file ở client; khi có ô gửi nhiều file một lần thì thêm `MAX_REQUEST_BYTES`. | Hiện mọi ô chỉ gửi một file mỗi request. | Không. | BA | GIỮ | |
| D-rec-r4-dev4-04 | D-rec-r3-dev4-01 | Giữ hằng số 20 MB ở frontend phải khớp cấu hình server; test `upload.test.ts` khóa con số để phát hiện lệch. | Architect đổi con số thì sửa một dòng ở mỗi phía. | Không. | Architect | GIỮ | |

## Vòng 5: kết quả và điểm mở mới

Vòng 5 (2026-12-24) làm 3 dòng ĐỔI của vòng 4 theo kế hoạch `2026-12-24-rec-p2-round5-plan.md` (3 dev; Dev4 không có việc), trước khi các dòng đó được ký. Đã merge vào `rec/p2` theo thứ tự Dev3 → Dev1 → Dev2, không xung đột.

### Các dòng ĐỔI vòng 4 đã làm

| ID | Kết quả | Commit |
|---|---|---|
| D-rec-r4-dev2-05 | Lớp bọc fetch trong `frontend/src/test/setup.ts` giữ nguyên byte, kiểu và tên của mọi phần multipart (cả file lẫn Blob JSON) khi đi qua MSW; handler đọc được `request.formData()`. Lỗi rộng hơn báo cáo vòng 4: phần file cũng bị biến thành chuỗi `"[object File]"`, nhưng test upload cũ chỉ kiểm tra "có dữ liệu" nên không lộ. Test bảng tin nội bộ bỏ spy `fetch`; test mới `src/test/multipart.test.ts`. | c24da53e |
| D-rec-r4-dev1-01 | HR thêm nhân viên mà không chọn `candidateId` thì dùng lại hồ sơ ứng viên ACTIVE của các lần nộp nội bộ trước (hồ sơ của lần nộp cũ nhất, cùng quy tắc với bảng tin nội bộ); không có thì tạo mới; `candidateId` HR chọn luôn được dùng; không dùng lại hồ sơ đã ẩn danh hóa. Một hàm tìm chung `ApplicationIntake.internalCandidate` cho cả hai đường. Khi tích hợp đã chạy test mới trên code cũ: 3 test dùng lại hồ sơ thất bại như mong đợi. | d572e92f |
| D-rec-r4-dev2-01 | Bảng tin nội bộ có lọc theo đơn vị, địa điểm, cấp bậc, kết hợp với ô tìm; nút xóa bộ lọc; cột cấp bậc. Lựa chọn lấy từ chính các tin trên bảng tin (nhân viên không gọi được API danh mục của Core). Không đổi backend. | 9f3f0b85 |

Kết quả test sau tích hợp: backend `:app:test` 1584 test, 0 lỗi, 4 bỏ qua, và `:app:realServerTest` 2/2 đạt; frontend `tsc` và eslint sạch, vitest 88 file / 645 test đạt (1 test T&A timeout khi máy tải nặng, chạy lại riêng file đó 7/7 đạt).

### Tóm tắt điểm mở mới

| Nhóm | Số điểm | GIỮ | ĐỔI | ĐÃ XỬ LÝ | CHỜ module khác | `[PO-confirm]` |
|---|---|---|---|---|---|---|
| Dev1 | 3 | 2 | 1 | 0 | 0 | 0 |
| Dev2 | 4 | 3 | 0 | 0 | 1 | 0 |
| Dev3 | 3 | 2 | 0 | 0 | 1 | 0 |
| **Cộng** | **10** | **7** | **1** | **0** | **2** | **0** |

### Điểm mở vòng 5

| ID | Liên quan | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r5-dev1-01 | D-rec-r4-dev1-01 | Giữ: khi các lần nộp nội bộ trước trỏ tới nhiều hồ sơ ACTIVE thì dùng hồ sơ của lần nộp cũ nhất. | Cùng quy tắc bảng tin nội bộ đã dùng từ vòng 2; trường hợp hiếm vì hồ sơ trùng thường được gộp. | Không (đổi chỉ cần sửa một dòng `order by`). | BA | GIỮ | |
| D-rec-r5-dev1-02 | D-rec-r4-dev1-01 | Giữ: hồ sơ cũ đã ẩn danh hóa thì tạo hồ sơ mới, không liên kết với hồ sơ cũ. | Ẩn danh hóa là để cắt liên kết với người; nối lại sẽ trái mục đích (PDPL). | Không. | BA; DPO | GIỮ | |
| D-rec-r5-dev1-03 | D-rec-r4-dev1-01 | **Đổi:** khi dùng lại hồ sơ có sẵn, phản hồi báo `candidateReused: true` và frontend hiện câu "Đã dùng hồ sơ ứng viên có sẵn của nhân viên; thông tin vừa nhập không được ghi đè". Không tự cập nhật hồ sơ. | Hiện thông tin HR nhập bị bỏ qua mà không báo. | Thêm cờ vào phản hồi; câu vi/en; test. | BA | ĐỔI | |
| D-rec-r5-dev2-01 | D-rec-r4-dev2-01 | Giữ: lựa chọn lọc lấy từ tối đa 200 tin đang mở. Làm API riêng khi có tenant vượt con số này. | Bảng tin nội bộ hiếm khi có trên 200 tin cùng lúc. | Không. | BA | GIỮ | |
| D-rec-r5-dev2-02 | D-rec-r4-dev2-01 | Giữ: lọc theo đơn vị chỉ khớp đúng đơn vị. Lọc theo cây (gồm đơn vị con) làm khi Core có API cây tổ chức cho module khác. | Cần API cây tổ chức của Core (đã có trong "Việc cần module khác"). | Khi có API. | BA; Core BA | CHỜ Core | |
| D-rec-r5-dev2-03 | D-rec-r4-dev2-01 | Giữ: cấp bậc hiện bằng mã (ví dụ `L3`) cho tới khi có danh mục tên cấp bậc mà nhân viên đọc được. | Chưa có nguồn tên cấp bậc với quyền nhân viên. | Không. | BA | GIỮ | |
| D-rec-r5-dev2-04 | D-rec-r4-dev2-01 | Giữ: bảng tin chưa phân trang, mỗi lần lọc tối đa 50 tin. | Có bộ lọc và ô tìm; số tin nội bộ thường nhỏ. | Không. | BA | GIỮ | |
| D-rec-r5-dev3-01 | D-rec-r4-dev2-05 | Giữ: trong handler MSW, phần file là `File` của Node, nên `instanceof File` (jsdom) là sai; test kiểm tra tên, kiểu, nội dung. | Chưa test nào dựa vào `instanceof`; đã ghi chú trong `setup.ts`. | Không. | Architect | GIỮ | |
| D-rec-r5-dev3-02 | D-rec-r4-dev2-05 | Giữ: lúc MSW đọc multipart, `File` toàn cục tạm là của Node trong chốc lát. | Rủi ro rất thấp; viết bộ đọc multipart riêng thì tốn công hơn nhiều. | Không. | Architect | GIỮ | |
| D-rec-r5-dev3-03 | D-rec-r4-dev2-05 | Test upload của các module khác (Core imports, Platform master-data, T&A ESS...) nên kiểm tra tên, kiểu và nội dung file thay vì chỉ "có dữ liệu"; sửa chú thích đã sai trong `imports.test.tsx`. Mỗi module làm khi sửa tới. | Rec không sửa test của module khác. | Mỗi module. | PM các module | CHỜ module khác | |

## Vòng 6: kết quả và điểm mở mới

Vòng 6 (2026-12-24) làm dòng ĐỔI duy nhất của vòng 5 (Dev1) và, theo yêu cầu bổ sung, việc tạm của D-rec-r2-dev2-05 (Dev2), theo kế hoạch `2026-12-24-rec-p2-round6-plan.md`. Đã merge vào `rec/p2` theo thứ tự Dev1 → Dev2, không xung đột.

### Các việc đã làm

| ID | Kết quả | Commit |
|---|---|---|
| D-rec-r5-dev1-03 | Phản hồi `POST /applications` có `candidateReused`: `true` khi hệ thống tự dùng lại hồ sơ có sẵn và bỏ qua thông tin nhập (hồ sơ nội bộ của nhân viên, hoặc hồ sơ ACTIVE trùng e-mail); `false` khi tạo mới hoặc HR tự chọn `candidateId`. Hồ sơ cũ không bị ghi đè. Frontend trước đó chưa có màn hình HR thêm hồ sơ vào tin, nên đã thêm nút "Thêm hồ sơ" và drawer tối giản trên bảng pipeline; sau khi lưu, nếu `candidateReused` thì hiện câu báo vi/en. | 9eaaabfd |
| D-rec-r2-dev2-05 (việc tạm) | Ẩn danh hóa liệt kê các sự kiện lịch ngoài (`rec.interview.calendar_event_refs`: nhà cung cấp, mã sự kiện, giờ, trạng thái buổi phỏng vấn; không có PII) trong kết quả và trong danh sách "còn lại", ghi số sự kiện vào audit. Mã sự kiện được giữ sau ẩn danh hóa. API mới `GET /recruitment/candidates/{id}/privacy/leftovers` (quyền `rec.privacy.view`); trang quyền riêng tư ứng viên có khung xem phần còn lại và ẩn danh hóa. Không cần migration. Connector lịch hiện là bản giả nên chưa có sự kiện thật. | a000f4ec |

Kết quả test sau tích hợp: backend `:app:test` 1586 test, 0 lỗi, 4 bỏ qua, và `:app:realServerTest` 2/2 đạt; frontend `tsc` và eslint sạch, vitest toàn bộ có 9 test timeout ở 9 file (máy tải nặng, load ~38), chạy lại riêng 9 file đó 86/86 đạt.

### Tóm tắt điểm mở mới

| Nhóm | Số điểm | GIỮ | ĐỔI | ĐÃ XỬ LÝ | CHỜ module khác | `[PO-confirm]` |
|---|---|---|---|---|---|---|
| Dev1 | 4 | 2 | 1 | 0 | 1 | 0 |
| Dev2 | 4 | 4 | 0 | 0 | 0 | 0 |
| **Cộng** | **8** | **6** | **1** | **0** | **1** | **0** |

Cần DPO xác nhận: D-rec-r6-dev2-01 (giữ mã sự kiện lịch sau ẩn danh hóa).

### Điểm mở vòng 6

| ID | Liên quan | Đề xuất quyết định | Lý do | Việc dev | Người duyệt | Trạng thái | Duyệt |
|---|---|---|---|---|---|---|---|
| D-rec-r6-dev1-01 | D-rec-r5-dev1-03 | Giữ: HR tự chọn `candidateId` thì không tính là dùng lại (`candidateReused` = false). | HR đã chọn hồ sơ đó; không có thông tin nào HR nhập bị bỏ qua. | Không. | BA | GIỮ | |
| D-rec-r6-dev1-02 | D-rec-r5-dev1-03 | Giữ một cờ và một câu báo chung cho trường hợp hồ sơ của nhân viên và trường hợp trùng e-mail. | Với HR, hệ quả như nhau: thông tin vừa nhập không ghi đè hồ sơ. | Không (cần câu riêng thì backend thêm `candidateReusedBy`). | BA | GIỮ | |
| D-rec-r6-dev1-03 | D-rec-r5-dev1-03 | **Đổi:** drawer "Thêm hồ sơ" của HR có phần trả lời câu hỏi sàng lọc của tin. CV và lương mong muốn để sau nếu BA cần. | Tin có câu hỏi sàng lọc bắt buộc hiện trả 422 `screening-answer-required`, nên HR không thêm được hồ sơ vào các tin đó từ giao diện. | Phần câu hỏi sàng lọc trong drawer; vitest. | BA | ĐỔI | |
| D-rec-r6-dev1-04 | D-rec-r5-dev1-03 | Ô chọn nhân viên dùng `GET /people/employees`; người dùng tuyển dụng không có quyền xem nhân viên sẽ thấy danh sách trống. Cần API tra cứu nhân viên cho tuyển dụng (gộp với API so khớp người/nhân viên C14). | Rec không tự đọc dữ liệu People. | Đổi ô chọn sang API mới khi có. | BA; People BA | CHỜ People | |
| D-rec-r6-dev2-01 | D-rec-r2-dev2-05 | Giữ `calendar_event_refs` sau ẩn danh hóa để DPO tra lại và xóa tay. | Chỉ là mã mờ của nhà cung cấp; xóa đi thì DPO không còn cách tìm sự kiện. | Không. | DPO | GIỮ | |
| D-rec-r6-dev2-02 | D-rec-r2-dev2-05 | Giữ: liệt kê cả sự kiện của buổi phỏng vấn đã hủy hoặc dời lịch, kèm trạng thái. | Khi chưa có connector thật, không chắc sự kiện đã bị xóa. | Không. | DPO | GIỮ | |
| D-rec-r6-dev2-03 | D-rec-r2-dev2-05 | Giữ: chưa có nút "đã xóa tay". Danh sách hiện cho tới khi có connector xóa được sự kiện. | Tránh làm luồng tạm sẽ bỏ khi có connector. | Không. | DPO | GIỮ | |
| D-rec-r6-dev2-04 | D-rec-r2-dev2-05 | Giữ: không lưu lịch hay người tổ chức của sự kiện; người tổ chức suy ra từ hội đồng phỏng vấn. | Muốn lưu thì connector và cấu trúc jsonb phải đổi. | Không. | DPO | GIỮ | |

## Việc cần module khác (PM tạo story)

| Module | Việc | Liên quan |
|---|---|---|
| People | API HC thực tế tổng hợp theo đơn vị × vị trí, không phụ thuộc phạm vi quyền người gọi (C11) | D-rec-dev1-03 |
| People | API so khớp người/nhân viên (C14), dùng cả cho ô chọn nhân viên của tuyển dụng (không đòi quyền xem nhân viên People) | D-rec-dev2-02, D-rec-dev4-06, D-rec-r6-dev1-04 |
| People | Phát `people.HireHandoffProcessed`, `people.StartDateChanged`; tiêu thụ `rec.CandidateHired` và gọi `HireHandoffs.pull` | D-rec-dev4-01, D-rec-dev4-05 (GAP-019) |
| Core | API ghi position/FTE từ kế hoạch nhân sự (C-25) | D-rec-dev1-05 |
| Core | API cây tổ chức cho module khác; sự kiện vị trí ngừng dùng | D-rec-dev1-06, D-rec-dev1-07 |
| Core | API xóa/hủy tài liệu cho module sở hữu; review `trustedUpload` | D-rec-dev4-13, D-rec-int-01 |
| Core | Mã sự kiện thông báo "nhân viên ứng tuyển nội bộ" — đã làm phía Rec qua `NotificationTemplateCatalogue` ở vòng 2, không cần story | D-rec-dev1-16 |
| People | API quản lý trực tiếp hiện tại của một employment, không lọc theo phạm vi quyền người gọi (hoặc Core: người nhận "quản lý trực tiếp") | D-rec-r2-dev1-01 |
| Core | Xuất `UserPicker` dùng chung cho frontend module khác | D-rec-r2-dev1-03 |
| SaaS | Bản cài đặt `DataKeys` cho môi trường thật (OpenBao transit) | D-rec-r2-dev4-01 |
| SaaS | Connector lịch có API xóa/sửa sự kiện (phục vụ ẩn danh hóa) | D-rec-r2-dev2-05 |
| Chủ cấu hình chung | Giới hạn upload `spring.servlet.multipart.*` | D-rec-r2-dev4-04 |
| Core | Setting `core.document.max_upload_mb` tối đa 20 (khớp giới hạn upload chung) | D-rec-r4-dev3-02 |
| Core, People, T&A, SaaS, Platform | Ô upload dùng `feedback.uploadAllowed(file)` để chặn file quá 20 MB trước khi gửi | D-rec-r4-dev4-02 |
| Core, Platform, T&A | Test upload kiểm tra tên, kiểu, nội dung file (môi trường test đã hỗ trợ từ vòng 5) | D-rec-r5-dev3-03 |
| SaaS | Gửi email/SMS/Zalo tới địa chỉ ngoài qua integration hub | D-rec-dev2-01 |
| SaaS | Định danh ứng viên C25, host trang tuyển dụng, connector lịch (GAP-052) | D-rec-dev1-14, D-rec-dev3-01, D-rec-dev4-02 |
| SaaS | API ghi `consent_record` cho module; merge SPI `RetentionHandler`; khóa LPS `labour.min_working_age_years` | D-rec-dev1-15, D-rec-dev4-08, D-rec-dev4-12, D-rec-dev3-10 |
| Payroll | API mô phỏng gross↔net không gắn employment (C17 / IF-PAY-P-15) | D-rec-dev3-09 |
| Payroll | Đầu vào thưởng giới thiệu (theo lựa chọn ở D-rec-dev4-09) | D-rec-dev4-09 (GAP-051) |

## Việc dev vòng sau nếu các dòng ĐỔI được duyệt

Vòng 2 đã làm các dòng ĐỔI vòng 1 (trừ D-rec-dev4-09, D-rec-int-04); vòng 3 đến 6 lần lượt làm các dòng ĐỔI vòng 2 đến 5; vòng 6 làm thêm việc tạm của D-rec-r2-dev2-05. Vòng 7, nếu được duyệt:

1. D-rec-r6-dev1-03: phần trả lời câu hỏi sàng lọc trong drawer "Thêm hồ sơ" của HR.
2. Nếu PO duyệt D-rec-r2-dev3-05: trang cổng ứng viên.
3. Còn treo: D-rec-dev4-09 (Architect chọn a/b), D-rec-int-04 + D-rec-r3-dev3-04 (sau khi BA gửi nội dung 8 mẫu thư); xóa sự kiện lịch tự động khi SaaS có connector (D-rec-r2-dev2-05).

## Ký duyệt

| Vai trò | Người | Ngày | Ghi chú |
|---|---|---|---|
| PM | | | |
| PO | | | Các dòng `[PO-confirm]`: dev1-11, dev3-09, int-04, int-06; vòng 2: r2-dev3-05 / r2-dev4-05 |
| Architect | | | |
| Security | | | |
| BA-REC | | | |
