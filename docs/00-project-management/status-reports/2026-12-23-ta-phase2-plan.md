# Time & Attendance Phase 2 (module 03): phân công 4 dev

Ngày: 2026-12-23. Nhánh nền: `ta/p2` = `ppl/p2` (`10ced1a`, People P2 Dev2–4 đã merge) + `core/p2` đã tích hợp (`5b49ab4`), commit merge `39d0f94`.
Nguồn: BRD [03-time-attendance.md](../../01-requirements/brd/modules/03-time-attendance.md), phase theo [mvp-scope.md](../../01-requirements/brd/mvp-scope.md) §9.3, backlog [time-attendance-backlog.md](../../01-requirements/user-stories/time-attendance-backlog.md), skill `yhrm-time-attendance` + `yhrm-conventions`. DDL baseline `att` đã đóng băng: thay đổi = migration `database/postgresql/migrations/att/`.

Phạm vi P2 (§9.3): BR-ATT-004, 011 (phần xoay ca), 012, 013, 017, 018, 019, 021, 023, 024, 026, 034, 043, 047, 050, 051, 064, 066, 069, 070, 077, 078, 081, 083, 084, 085; NFR-ATT-001, 004, 009, 011. Ngoài phạm vi: mục P3 và NFR-ATT-008/010 (đã là P1; chỉ mở rộng phần GPS/selfie/endpoint máy chấm công khi Dev2 làm).
People P2 Dev1 (`dev1/ppl-p2-assignment-org`: kiêm nhiệm, biệt phái, ủy quyền) chưa merge vào nền: chỗ cần thì định nghĩa interface nhỏ phía T&A, đánh dấu `// TA-INTEGRATE: <việc>`.

## Phân công

| Dev | Nhánh | Phạm vi | Báo cáo tiến độ | Dải migration `att/` |
|---|---|---|---|---|
| Dev1 | `dev1/ta-p2-scheduling` | Ca & xếp ca: BR-ATT-004 (hoán đổi ngày / ngày làm bù), 011 phần xoay ca (mẫu xoay ca nhiều tuần), 012 (lịch làm việc linh hoạt, core hours), 013 (ca gãy, ca đêm qua nửa đêm, gán lượt chấm vào ngày công), 017 (lập/sao chép/kiểm tra/công bố phân ca theo đơn vị/địa điểm, nhân viên xem lịch), 018 (kiểm tra hợp lệ: nghỉ giữa ca < 12h, nghỉ tuần, giới hạn giờ), 019 (đổi ca giữa đồng nghiệp, phê duyệt hai bên + trưởng ca) | `2026-12-23-ta-p2-dev1.md` | `V202701031000`–`V202701031059` |
| Dev2 | `dev2/ta-p2-time-capture` | Thu nhận chấm công: BR-ATT-021 (connector máy chấm công trực tuyến, đăng ký thiết bị, ít nhất 1 adapter + adapter giả), 023 (check-in mobile: geofence, Wi-Fi SSID/BSSID, selfie; API cho mobile), 024 (chấm công trên web ESS), 026 (gộp bản ghi trùng & lệch đồng hồ thiết bị), 085 (Public API đẩy lượt chấm, đọc bảng công/số dư, theo API client SaaS), NFR-ATT-001 (500 lượt/s, test tải), 004 (bộ đệm offline connector ≥7 ngày, idempotent), 009 (phát hiện vị trí giả), 011 (thời gian phản hồi chấm công ESS) | `2026-12-23-ta-p2-dev2.md` | `V202701031100`–`V202701031159` |
| Dev3 | `dev3/ta-p2-rules-overtime` | Chính sách & làm thêm giờ: BR-ATT-034 (chính sách dung sai đi muộn/về sớm cấu hình được), 043 (phát hiện OT từ lượt chấm, chờ xác nhận), 047 (giới hạn OT năm liên pháp nhân, theo LPS), 050 (nghỉ bù thay trả lương OT, số dư TOIL, hạn dùng), 051 (cảnh báo OT nhiều ngày liên tiếp không nghỉ), 083 (gán bộ chính sách theo ngày hiệu lực, thay một bộ/pháp nhân) | `2026-12-23-ta-p2-dev3.md` | `V202701031200`–`V202701031259` |
| Dev4 | `dev4/ta-p2-leave-period-mss` | Nghỉ phép, xác nhận bảng công, MSS: BR-ATT-064 (theo dõi ngày nghỉ ốm hưởng BHXH), 066 (hủy/rút ngắn nghỉ phép có hồi tố, kéo theo retro delta), 069 (lịch nghỉ của nhóm), 070 (công tác & WFH là loại yêu cầu riêng, không còn là mã nghỉ), 077 (nhân viên xác nhận bảng công), 078 (quản lý ký duyệt bảng công), 081 (dashboard MSS ai đang có mặt), 084 (tự động leo thang trước khóa kỳ, dùng SLA/leo thang workflow Core P2) | `2026-12-23-ta-p2-dev4.md` | `V202701031300`–`V202701031359` |

Báo cáo tiến độ nằm trong `docs/00-project-management/status-reports/` trên nhánh của từng dev, viết tiếng Việt, gồm: đã làm (BR, file, test), test đã chạy và kết quả, "Cần PM/BA chốt", "Việc tiếp theo".

## Quy tắc chung để 4 nhánh merge được

- Mỗi dev chỉ ghi vào bảng/gói của mình. Dev1: `att.shift*` (phần ca gãy/linh hoạt), `att.rotation*`, `att.roster*`, `att.day_swap*`, `att.shift_swap*`. Dev2: `att.device*` (connector, buffer), `att.punch*` (phần nguồn mobile/web/API, gộp trùng), `att.geofence*`, `att.punch_selfie*`. Dev3: `att.policy*`, `att.tolerance*`, `att.ot_detect*`, `att.toil*`, `att.ot_cap*`. Dev4: `att.si_sick*`, `att.leave_cancel*`, `att.trip*`/`att.wfh*`, `att.timesheet_confirm*`, `att.timesheet_signoff*`, `att.escalation*`.
- Điểm chạm chung (xử lý bảng công ngày, `DayCalculator`, quy tắc tính giờ): sửa tối thiểu, tách logic mới vào lớp riêng có hook rõ ràng; ghi trong báo cáo dòng nào đã chạm để người tích hợp biết. Dev1 sở hữu cách gán lượt chấm vào ngày công (013); Dev3 sở hữu đi muộn/về sớm và OT; Dev2 chỉ đưa lượt chấm vào nguồn chung.
- Chỗ cần phần của dev khác: định nghĩa interface nhỏ trong gói của mình, đánh dấu `// TA-INTEGRATE: <dev, việc>`. Phê duyệt dùng workflow Core (đã có Core P2: tự phê duyệt, SLA, leo thang).
- Sự kiện: mỗi file một lớp trong `vn.yourhrm.attendance.api`, tên `attendance.<Event>`; payload không chứa PII nhóm cao, không chứa tọa độ GPS/ảnh selfie.
- Mã quyền: chỉ thêm phần của mình trong `AttendancePermissions.java`, `AttendancePermissionCatalogue.java` và `frontend/src/modules/time-attendance/permissions.ts`, đặt trong một khối có chú thích `// Dev<N> ta-p2`. Menu/i18n tương tự.
- Gói Java: `vn.yourhrm.attendance.internal.{application,domain,infra,web}/<vùng>`; vùng mới đặt tên riêng (`roster`, `swap`, `capture`, `device`, `policy`, `toil`, `signoff`, `mss`...).
- Frontend: `frontend/src/modules/time-attendance/areas/<area>`, i18n VI/EN, vitest.
- Test tích hợp: `backend/src/app/src/test/java/vn/yourhrm/`; unit test trong `backend/src/modules/time-attendance/src/test`. Không làm hỏng bộ golden/regression T&A và Payroll hiện có.
- Migration: tên `V<yyyyMMddHHmm>__<mô_tả>.sql` trong dải của mình, có `SET statement_timeout`, RLS theo tenant, chạy `scripts/ci/lint-new-migrations.sh`.
- Build: `export JAVA_HOME=/u02/code/jdk25`.

## Thứ tự tích hợp dự kiến

Dev1 → Dev3 → Dev2 → Dev4 vào `ta/p2` (Dev1 đổi cách gán ngày công mà Dev3 dựa vào; Dev4 cuối vì xác nhận/ký duyệt bảng công đọc kết quả của cả ba), sau đó gom các điểm `TA-INTEGRATE` và chạy toàn bộ test.

## Theo dõi

Lịch kiểm tra trong phiên Claude Code: 19:30 ngày 2026-12-23. Đọc báo cáo và `git log` của 4 nhánh. Dev nào dừng giữa chừng (hết limit, lỗi) thì chạy lại để làm tiếp từ mục "Việc tiếp theo" trong báo cáo của dev đó.
