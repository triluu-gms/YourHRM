# Kế hoạch hoàn thiện P1/P2 cho 6 module (2026-12-29)

- Nguồn: [2026-12-29-ra-soat-brd-toan-bo.md](2026-12-29-ra-soat-brd-toan-bo.md), BRD `docs/01-requirements/brd/modules/0N-*.md`.
- Nhánh gốc: `p2/complete`, tách từ `main` đã merge (commit 134940f8, PR #14).
- Mỗi DEV làm trên một nhánh và một worktree riêng.
- Kiểm tra tiến độ lúc 01:21 và 06:21; DEV nào dừng vì limit sẽ được chạy tiếp.

## Phân công

| DEV | Module | Nhánh | Worktree | Migration |
|---|---|---|---|---|
| Dev1 | 01 Core | `dev1/p2c-core` | `.claude/worktrees/p2c-dev1` | `core/` V2027020110xx |
| Dev2 | 02 People | `dev2/p2c-people` | `.claude/worktrees/p2c-dev2` | `hr/` V2027020111xx |
| Dev3 | 03 T&A | `dev3/p2c-ta` | `.claude/worktrees/p2c-dev3` | `att/` V2027020112xx |
| Dev4 | 04 Payroll | `dev4/p2c-payroll` | `.claude/worktrees/p2c-dev4` | `pay/` V2027020113xx |
| Dev5 | 05 Recruitment | `dev5/p2c-rec` | `.claude/worktrees/p2c-dev5` | `rec/` V2027020114xx |
| Dev6 | 06 SaaS | `dev6/p2c-saas` | `.claude/worktrees/p2c-dev6` | `saas/` V2027020115xx |

Mỗi DEV có thể cần migration ở location của module khác. Khi đó vẫn đánh số trong khối phút của mình, ví dụ Dev4 thêm seed vào `core/` thì dùng V2027020113xx.

Báo cáo của mỗi DEV: `docs/00-project-management/status-reports/2026-12-29-p2c-devN.md`.

## Phạm vi của từng DEV
Mỗi DEV tự rà lại BRD module mình so với code: mọi BR/NFR P1 và P2 đang "dở" hoặc "chưa làm".

DEV làm cả backend lẫn frontend, kèm test. Các mục dưới đây là điểm bắt đầu tối thiểu, lấy từ bản rà soát.

### Dev1 – Core
- BR-CORE-011: đơn vị tổ chức cấp tập đoàn.
- BR-CORE-032: phạm vi dữ liệu theo quy tắc tùy chỉnh. Ghi quyết định vào decision-log với mã CORE-P2C-nn.
- Master data: phường/xã, chi nhánh ngân hàng (080–082). Dữ liệu đánh dấu `[verify-legal]`.
- Màn hình nhập giá trị trường tùy chỉnh (086).
- Lịch SLA lấy từ lịch ngày lễ của T&A (057), qua port của `core.api`.
- Consumer cho sự kiện tái cơ cấu hồi tố (015).
- Port quét mã độc cho tệp (NFR-010), với adapter mặc định.
- Giới hạn tần suất truy cập chung (NFR-014).
- `NotificationService`: kênh P2 (SMS/ZNS/push) tôn trọng quiet hours. Nhánh `fallback()` dùng adapter SaaS cho kênh P2 thay vì ghi SUPPRESSED.
- **Chủ sở hữu duy nhất của `SystemRoleService`.** Dev1 rà danh mục quyền P2 của mọi module và gán quyền phù hợp vào ESS, LINE_MANAGER và các vai trò khác, rồi tăng `TEMPLATE_VERSION` lên 6. Đặc biệt là quyền của T&A, Recruitment và People.
- Cập nhật `01-core.md` theo các quyết định CORE-P2.

### Dev2 – People
- Frontend còn thiếu:
  - kiêm nhiệm, biệt phái (033/034);
  - các bước xử lý kỷ luật (080–083);
  - KPI và đánh giá (091/092);
  - danh mục khóa học (100/102);
  - cấu hình chi phí (110/111);
  - bàn giao khi nghỉ việc (062/076);
  - mẫu checklist (060).
- Nhận `rec.CandidateHired` để tạo nhân viên hoặc hồ sơ chờ nhận việc (050–053 phía People). Đọc payload sự kiện ở code Recruitment; không sửa code Recruitment.
- Chuyển sang `checkAssignment` và `OrgStructureLookup` thật của Core, thay bản giả (031).
- Sổ quản lý lao động: PDF cả sổ (140).
- Script che dữ liệu cho môi trường non-prod (NFR-005).
- `TenantExportContributor` cho schema `hr`.

### Dev3 – T&A
- Dữ liệu ngày lễ 2026–2030 (002): giữ cờ `[verify-legal]`, nhưng dữ liệu phải đầy đủ và dùng được.
- Ánh xạ cột import do tenant tự định nghĩa (021).
- Connector máy chấm công thêm loại khác qua cùng port.
- Agent chấm công cài tại chỗ, ở dạng tối thiểu: API đẩy punch có xác thực.
- Bổ sung các khóa legal pack còn thiếu cho 018 và 064.
- 3 NFR T&A đang dở.
- `TenantExportContributor` cho schema `att`.
- Danh sách quyền P2 mà ESS/LINE_MANAGER cần: ghi vào báo cáo. **Không sửa `SystemRoleService`**, Dev1 sẽ làm.

### Dev4 – Payroll
- Handler DSR cho Payroll (SaaS 081).
- `TenantExportContributor` cho schema `pay`.
- Tối ưu hiệu năng tính lương để tiến tới 10.000 nhân viên trong ≤ 15 phút (NFR-001). Đo và ghi số liệu.
- BR P1/P2 còn dở theo BRD: mẫu file ngân hàng ở dạng cấu hình được (110), các luồng 059 phía nội bộ.
- Adapter giả cho ký số và cổng GDT giữ nguyên, vì chưa chọn nhà cung cấp.
- Nối listener `SecondmentChanged` vì `ppl/p2` đã có trong base. Xử lý các marker `PAY-INTEGRATE` còn lại.
- **Không đổi golden test.**

### Dev5 – Recruitment
- Frontend trang tuyển dụng công khai và cổng ứng viên (career site, nộp hồ sơ, theo dõi hồ sơ).
- r6-dev1-03: câu hỏi sàng lọc trong màn "Thêm hồ sơ".
- Đổi `StubOfferSimulator` sang `PayCostEstimates` hoặc port NET→GROSS thật của Payroll, nếu có.
- Luồng consent để mở talent pool, trong phạm vi BRD cho phép.
- 7 NFR Recruitment đang dở.
- `TenantExportContributor` cho schema `rec`.
- **Không sửa code People**: Dev2 làm phía nhận `CandidateHired`.

### Dev6 – SaaS
- Kiểm thử cách ly tenant phủ các schema `att`, `rec`, `saas` (023).
- Hoàn thiện phần lõi của export tenant (018). Các module tự cài contributor của mình.
- Quét bảo mật trong CI (NFR-009): workflow CI, dependency scan, SAST.
- Backup/DR (NFR-006): script và runbook trong `infra/`.
- Các BR P1/P2 SaaS còn dở theo BRD.
- BR-SAAS-076/077/078 (app mobile native) và NFR-022: **không làm trong vòng này**. Chỉ đề xuất phương án (PWA hay native) trong báo cáo, để PO chốt.

## Quy tắc chung
- Đọc skill `yhrm-conventions` và skill của module trước khi viết code.
- Không sửa file thuộc module khác, trừ ba trường hợp:
  - thêm phương thức hoặc record vào `api/` theo kiểu chỉ cộng thêm;
  - `frontend/src/shared` theo kiểu chỉ cộng thêm;
  - các trường hợp ghi rõ ở trên.
- Nếu bắt buộc phải sửa file của module khác, ghi rõ trong báo cáo với marker `P2C-INTEGRATE`.
- Việc bị chặn vì chưa có quyết định pháp lý, nhà cung cấp hoặc hạ tầng production thì không tự bịa. Làm phần có thể làm (port hoặc adapter giả có cờ cấu hình) và ghi vào mục "Cần PM/BA chốt".
- Commit nhỏ, mỗi commit một BR. Message theo dạng `module: ... (BR-...)`, kết thúc bằng dòng Co-Authored-By.
- **Không push, không merge** sang nhánh khác.
- Test phải chạy được:
  - backend: `export JAVA_HOME=/u02/code/jdk25`. Chạy test của module mình qua `./gradlew --offline :app:test --tests 'vn.yourhrm.<module>.*'`. Dùng init script `-I /home/luunt/.gradle/p2c-test.gradle`: heap 3g, tối đa 2 context, pool DB 3 kết nối.
  - frontend: `npx tsc -b --noEmit` và `npx vitest run --no-file-parallelism src/modules/<module>`.
  - Postgres có giới hạn kết nối. Không chạy song song nhiều lệnh test Gradle, và không đặt `spring.test.context.cache.maxSize` lớn hơn 2.
- Báo cáo bằng tiếng Việt, gồm các mục:
  - đã làm (BR, commit);
  - còn dở;
  - test đã chạy và kết quả;
  - "Cần PM/BA chốt".

## Thứ tự tích hợp dự kiến
Dev1 → Dev6 → Dev2 → Dev3 → Dev4 → Dev5.

Lý do: Dev1 sửa vai trò hệ thống và `core.api`, Dev6 sửa phần lõi export. Merge cần người dùng đồng ý.

## Vòng bổ sung (2026-12-30)
Hai DEV làm trên nhánh mới tách từ `p2/complete` (a9afdf06, đã có code của cả 6 DEV P2C).

| DEV | Việc | Nhánh | Worktree | Migration |
|---|---|---|---|---|
| Dev7 | DSR của Core và T&A | `dev7/p2c-dsr-core-att` | `.claude/worktrees/p2c-dev7` | V2027020120xx |
| Dev8 | 8 lỗ hổng backend People (báo cáo Dev2, mục 2) | `dev8/p2c-people-gaps` | `.claude/worktrees/p2c-dev8` | V2027020121xx |

- **Dev7:** `CoreDsrHandler` và `AttendanceDsrHandler` đã có. Việc của Dev7 gồm:
  - đăng ký danh mục dữ liệu cá nhân của Core (PrivacyIT còn ghi `core` trong `missingModules`);
  - rà để mỗi handler phủ mọi bảng có dữ liệu cá nhân, kể cả các bảng P2/P2C mới (ví dụ credential thiết bị, selfie chấm công, layout import, CUSTOM_RULE, giá trị trường tùy chỉnh, tệp quét mã độc);
  - kiểm tra đủ các thao tác export, erase và rectify theo BR-SAAS-08x;
  - viết test.
- **Dev8:** sửa 8 lỗ hổng backend, kèm frontend nếu cần. Với mục 5, 6, 7, 8, chọn phương án tối thiểu, an toàn và theo BRD, rồi ghi vào "Cần PM/BA chốt".
- Báo cáo: `2026-12-30-p2c-dev7.md`, `2026-12-30-p2c-dev8.md`. Quy tắc chung như trên.
