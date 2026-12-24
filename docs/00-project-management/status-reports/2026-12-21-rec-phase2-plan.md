# Recruitment Phase 2 (module 05): phân công 4 dev

Ngày: 2026-12-21. Nhánh nền: `rec/p2` (skeleton module `recruitment`, commit `88466b0`).
Nguồn: BRD [05-recruitment.md](../../01-requirements/brd/modules/05-recruitment.md), phase theo [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.5 (BR-REC-012 là P3, không làm), DDL `database/postgresql/ddl/006_rec.sql` (baseline đã đóng băng, thay đổi = migration `migrations/rec/`).

## Phân công

| Dev | Nhánh | Phạm vi BR | Bảng `rec` sở hữu (ghi) | Dải migration `rec/` | Báo cáo tiến độ |
|---|---|---|---|---|---|
| Dev1 | `dev1/rec-plan-requisition` | BR-REC-001..011, 013..019; NFR-REC-002/003 (career site); P6, P7, P8, P11 (REC_PLAN, REC_REQUISITION); R-01, R-02 | staffing_plan, staffing_plan_line, requisition, job_opening, job_posting | `V202612231000`–`V202612231059` | `2026-12-21-rec-p2-dev1.md` |
| Dev2 | `dev2/rec-candidates-pipeline` | BR-REC-020..032; NFR-REC-008/010; R-03, R-04, R-09 | candidate, candidate_file, application, stage_history, pipeline_template, pipeline_stage, screening (nếu cần migration) | `V202612231100`–`V202612231159` | `2026-12-21-rec-p2-dev2.md` |
| Dev3 | `dev3/rec-interview-offer` | BR-REC-033..047; P11 (REC_OFFER), P13; R-07, R-08 | interview, interview_panel, scorecard, assessment, offer | `V202612231200`–`V202612231259` | `2026-12-21-rec-p2-dev3.md` |
| Dev4 | `dev4/rec-hire-referral-privacy` | BR-REC-048..063; NFR-REC-004/005/009/011; P1–P5, P9, P10, P14–P16; R-05, R-06, R-10..R-13 | preboarding_item, hire_handoff, referral_program, referral, candidate_consent_ref, chi phí tuyển dụng, legal hold | `V202612231300`–`V202612231359` | `2026-12-21-rec-p2-dev4.md` |

Báo cáo tiến độ nằm trong `docs/00-project-management/status-reports/` trên nhánh của từng dev.

## Quy tắc chung để 4 nhánh merge được

- Mỗi dev chỉ ghi vào bảng của mình. Khi cần đổi trạng thái `rec.application` (Dev3: chuyển sang Offer; Dev4: Hired/HireCancelled), dùng một lớp nhỏ trong gói của mình ghi `application` + `stage_history`, đánh dấu `// REC-INTEGRATE: thay bằng API pipeline của Dev2`. Bước tích hợp sẽ gom về một chỗ.
- Mã quyền: chỉ thêm vào phần của mình trong `api/RecruitmentPermissions.java`, `internal/application/RecruitmentPermissionCatalogue.java` (method `planning()` / `candidates()` / `selection()` / `hiring()`), và `frontend/src/modules/recruitment/permissions.ts`.
- Gói Java: `vn.yourhrm.recruitment.internal.<area>` (Dev1 `plan`, `requisition`, `opening`; Dev2 `candidate`, `pipeline`; Dev3 `interview`, `offer`; Dev4 `hire`, `referral`, `privacy`, `cost`). Sự kiện và API công khai trong `vn.yourhrm.recruitment.api`, mỗi file một lớp.
- Frontend: `frontend/src/modules/recruitment/areas/{planning|candidates|selection|hiring}`, mỗi area tự có `routes.tsx`, `menu.ts`, i18n riêng.
- Test tích hợp: `backend/src/app/src/test/java/vn/yourhrm/recruitment/<area>/`. Dữ liệu của slice khác trong test: chèn trực tiếp bằng SQL admin.
- Build: `export JAVA_HOME=/u02/code/jdk25`.

## Thứ tự tích hợp dự kiến

Dev2 → Dev1 → Dev3 → Dev4 vào `rec/p2`, sau đó gom các điểm `REC-INTEGRATE` và chạy toàn bộ test.

## Theo dõi

Lịch kiểm tra trong phiên Claude Code: 01:11 và 06:11 hằng ngày. Mỗi lần: đọc báo cáo và `git log` của 4 nhánh. Dev nào dừng giữa chừng (hết limit, lỗi) thì chạy lại để làm tiếp từ mục "Việc tiếp theo" trong báo cáo của dev đó.

## Kết quả tích hợp (2026-12-22)

### Merge

Bốn nhánh đã vào `rec/p2` theo thứ tự Dev2 → Dev1 → Dev3 → Dev4 (merge commit, không rebase). Chỉ có một xung đột: dòng import trong `RecruitmentPermissionCatalogue.java`, giữ cả hai. Sáu migration nằm đúng dải của từng dev, không trùng nhau.

### Lỗi chỉ lộ ra khi ghép bốn phần

| # | Lỗi | Hậu quả nếu để nguyên | Đã sửa |
|---|---|---|---|
| 1 | Ba lớp `CandidateCipher` (Dev1, Dev2, Dev4) trùng tên bean | Ứng dụng không khởi động, 574 test lỗi | Chỉ giữ bản của Dev2; thêm `shred()` và lỗi 410 `candidate-shredded` từ bản của Dev4 |
| 2 | Ba cách tính blind index khác nhau (khác tiền tố, chữ hoa/thường, độ dài) | Ứng viên nộp qua trang tuyển dụng, referral và HR nhập tay không nhận ra là cùng một người | Mọi nơi dùng chỉ mục của Dev2 |
| 3 | AAD khi mã hóa lệch nhau (`email` và `candidate.email_enc`) | Gói bàn giao sang People và DSR export không giải mã được email/SĐT của ứng viên do Dev2 tạo | Dùng tên cột trần (`email`, `phone`, `address`, `id_doc`) |
| 4 | Dev4 tự đặt requisition FILLED mà không phát `RequisitionStatusChanged` | Tuyển đủ người nhưng tin tuyển dụng vẫn mở | Gọi `RequisitionVacancies.fill()` của Dev1 |
| 5 | Dev3 và Dev4 đổi trạng thái hồ sơ mà không cập nhật vòng pipeline | Bảng pipeline hiển thị sai vòng; lịch sử vòng thiếu stage | Đi qua `ApplicationStages` của Dev2 (`markOffered`, `markReadyToHire`, `markHired`, `withdrawHire`, `reopen`) |
| 6 | Câu hỏi sàng lọc: Dev1 lưu `knockoutAnswer`, Dev2 đọc `knockout_answer` | Cờ knock-out không bao giờ bật cho hồ sơ từ trang tuyển dụng | `ScreeningRules` đọc cả hai cách viết, hiểu yes/no/có/không |
| 7 | CV từ trang tuyển dụng không được lưu (tài khoản dịch vụ không có quyền loại tài liệu CV) | Tính năng nộp CV không hoạt động; sau khi nối vào Dev2 thì trả 403 | API mới của Core `Documents.trustedUpload`: có quét virus, bỏ kiểm tra quyền trên ứng viên |
| 8 | Thứ tự hội đồng phỏng vấn không ổn định (lỗi có sẵn ở nhánh Dev3) | Test chập chờn; thứ tự hiển thị đảo | `created_at = clock_timestamp()` cho từng dòng |
| 9 | Dev1 lưu `hiring_team` dạng `userAccountId`, Dev2 lọc theo `user_account_id` (theo DDL) | Người trong đội tuyển dụng không thấy hồ sơ của tin được phân công | Lưu theo DDL (`HiringTeamJson`), đọc được cả hai dạng; API REST giữ nguyên |

### Các điểm REC-INTEGRATE đã gom

- Trang tuyển dụng, bảng tin nội bộ và import từ job board đi qua `ApplicationIntake` của Dev2 (`PipelineCareerIntake` thay `RecIntegrateApplicationWriter`). Consent PENDING ghi qua `CandidateConsents.pending()` của Dev4.
- Referral tạo ứng viên qua `CandidateService` và tạo hồ sơ ứng tuyển qua `ApplicationIntake`.
- Offer (Dev3) và bàn giao (Dev4) đổi bộ đếm requisition qua `RequisitionVacancies` của Dev1.
- Thư cho ứng viên của Dev3 (mời phỏng vấn, nhắc lịch, bài test, offer) đi qua `CandidateMessageService.sendAutomatic` của Dev2.
- Một outbox `RecOutbox` cho cả module.
- Frontend:
  - Hồ sơ ứng tuyển có link sang trang phỏng vấn/offer và pre-boarding.
  - Chi tiết tin tuyển dụng có link sang bảng pipeline.
  - Trang referral và trang chi phí có ô chọn tin tuyển dụng thay cho ô nhập mã.

### Cần PM/BA hoặc chủ module khác xác nhận (phát sinh khi tích hợp)

| Mã | Nội dung | Cách đang làm tạm |
|---|---|---|
| D-rec-int-01 | API Core mới `Documents.trustedUpload` | Chủ module Core review; chỉ dùng cho loại tài liệu của chính module gọi |
| D-rec-int-02 | Kiểm tra trùng ứng viên từ trang tuyển dụng | Theo quy tắc của Dev2: chỉ ghép tự động khi trùng email. Trùng SĐT tạo hồ sơ mới và vào danh sách "có thể trùng" để HR gộp (trước đây Dev1 tự ghép theo SĐT) |
| D-rec-int-03 | Rút hồ sơ sau khi đã HIRED (People hủy tuyển / không đến nhận việc) | Cho phép; thêm lý do rút có sẵn `NO_SHOW` "Không đến nhận việc" |
| D-rec-int-04 | Thư tự động cho ứng viên | Chỉ gửi khi tenant có mẫu với mã `INTERVIEW_SCHEDULED`, `INTERVIEW_RESCHEDULED`, `INTERVIEW_CANCELLED`, `INTERVIEW_REMINDER`, `ASSESSMENT_ASSIGNED`, `OFFER_SENT`; chưa có mẫu mặc định. BA chốt nội dung mẫu |
| D-rec-int-05 | Ẩn danh hóa ứng viên | Xóa nhận xét trong phiếu đánh giá, giữ điểm số cho thống kê phễu; ghi chú phỏng vấn và offer chưa xóa |
| D-rec-int-06 | R-06 "so với ngân sách": model chưa có ngân sách **chi phí tuyển dụng** (ngân sách trong kế hoạch nhân sự là chi phí lương) | Báo cáo chỉ hiện chi phí thực tế và chi phí/người tuyển; BA chốt ngân sách tuyển dụng nằm ở đâu |
| D-rec-int-07 | R-13 theo recruiter: `hiring_team.role` là chuỗi tự do, chưa có mã vai trò "recruiter" | Báo cáo chỉ nhóm theo nguồn; BA chốt danh mục vai trò đội tuyển dụng (ví dụ `RECRUITER`, `HIRING_MANAGER`) |

Cùng với 59 điểm D-rec-dev1..4 trong báo cáo của từng dev.

### Còn chờ (không làm được trong module này)

- People C14 (so khớp ứng viên với nhân viên): đang dùng `UnavailablePersonMatch`.
- People C11 (headcount thực tế cho kế hoạch so với thực tế): đang dùng `PeopleActualHeadcount`, kết quả một phần.
- SaaS RetentionHandler SPI: đang chạy job retention cục bộ.
- Cổng gửi email/SMS/Zalo thật: đang dùng `QueuedMessageGateway`, thư chỉ ghi nhận trên timeline.
- Báo cáo R-06 (so với ngân sách) và R-13 (theo recruiter): chờ D-rec-int-06 và D-rec-int-07.

### Kiểm thử

Trên `rec/p2` sau khi tích hợp (JDK `/u02/code/jdk25`):

| Phần | Kết quả |
|---|---|
| Backend toàn bộ (`./gradlew test`) trước khi gom | 1553 test, 574 lỗi do ứng dụng không khởi động (lỗi #1) |
| Backend toàn bộ sau đợt A và sau đợt B | 1553 test, 0 lỗi, 4 skip (có sẵn từ trước) |
| Backend recruitment + `ArchitectureTest` + `ModularityTest` sau khi sửa lỗi #9 | Pass. Thay đổi chỉ nằm trong module recruitment nên không chạy lại toàn bộ |
| Frontend `vitest run` toàn bộ | 84 file, 615 test pass |
| Frontend `tsc -p tsconfig.app.json`, eslint module recruitment | Sạch |

Chưa push. Nhánh `rec/p2` gồm: khung module, 4 merge commit và các commit tích hợp.
