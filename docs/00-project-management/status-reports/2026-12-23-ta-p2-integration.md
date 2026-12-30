# Time & Attendance Phase 2: báo cáo tích hợp

Ngày: 2026-12-23. Nhánh: `ta/p2` (chưa push). Kế hoạch: [2026-12-23-ta-phase2-plan.md](2026-12-23-ta-phase2-plan.md). Báo cáo từng dev: `2026-12-23-ta-p2-dev1.md` … `-dev4.md` (đầy đủ "Cần PM/BA chốt").

## 1. Các lần merge

| Thứ tự | Nhánh | Commit cuối của dev | Commit merge | Xung đột |
|---|---|---|---|---|
| 0 | `core/p2` (Core P2 đã tích hợp) vào nền `ppl/p2` | `5b49ab4` | `39d0f94` | `frontend/src/app/router.tsx` (giữ cả `corePublicRoutes` và `peoplePublicRoutes`) |
| 1 | `dev1/ta-p2-scheduling` | `2dfab61` | `9e95abd` | không |
| 2 | `dev3/ta-p2-rules-overtime` | `cfd1f11` | `02564a2` | khối quyền/menu/i18n/routes (giữ cả hai khối) |
| 3 | `dev2/ta-p2-time-capture` | `18123e8` | `c06aef2` | như trên |
| 4 | `dev4/ta-p2-leave-period-mss` | `22aa108` | `6cbd147` | như trên + `menu.ts` |

Mọi xung đột đều là "giữ cả hai khối" trong `AttendancePermissions`, `AttendancePermissionCatalogue`, `permissions.ts`, `menu.ts`, `index.ts`, `i18n/{vi,en}.json`. Các chỗ chạm chung về logic (`DayCalculator`, `TimesheetProcessor`, `PeriodService`, `NightlyJobService`, `TimesheetStore`) git tự gộp được; bộ test bên dưới xác nhận hành vi.
Migration `att/` mới: 14 file trong 4 dải riêng `V202701031000`–`V202701031340`, không trùng phiên bản (7 phiên bản trùng giữa các thư mục module là có từ trước, không thuộc vòng này).

## 2. Việc tích hợp đã làm

- **Hủy / rút ngắn nghỉ bù (Dev4 BR-066 × Dev3 BR-050)** — commit `13c6c70`: trước đó hủy một đơn nghỉ loại TOIL chỉ hoàn sổ phép thường, phút nghỉ bù đã trừ trong `att.toil_ledger` bị mất. Nay `LeaveCancellationService` gọi `ToilService.returnLeave`: trả phần không còn dùng về đúng lô đã rút (lô mới nhất trước), dạng dòng `ADJUST` gắn `leave_request_id`, idempotent. Không cần migration (CHECK của bảng đã cho phép). `ToilIT` thêm bước hủy rồi xin lại.
- **Rà phần sửa ngoài T&A của Dev4**: Core `WorkflowEngine.escalateByOwner` + `WorkflowSlaService.escalateByOwner` (~40 dòng, dùng lại đúng logic leo thang SLA, log ghi lý do) và Payroll `AttendanceSiYears` (adapter đọc số năm đóng BHXH cho BR-ATT-064). Giữ nguyên; Core team nên xem lại khi merge `ta/p2` về nhánh chung.

## 3. Kết quả test (chạy trên `6cbd147`, phần sửa ở `13c6c70` chạy lại riêng)

| Lệnh | Kết quả |
|---|---|
| `:app:test` — `vn.yourhrm.attendance.*`, `vn.yourhrm.payroll.*` (gồm golden), `Modul*`, `*Architecture*`, `*Workflow*`, `saas.PrivacyIT`, `saas.PlatformOperationsIT`, `*PermissionCatalogue*`, `*Dsr*` | **510/510 xanh** (21 phút 52 giây) |
| `:modules:payroll:test`, `:modules:core:test` | 507 + 55, 0 lỗi |
| Sau commit `13c6c70`: `ToilIT`, `LeaveCancellationIT` | 1 + 3, xanh |
| Frontend `tsc -b --noEmit` | sạch |
| Frontend `vitest src/modules/time-attendance` | 120/121 khi chạy song song với test backend (1 test quá 15 s, mỗi lần một test khác: `roster`, `ess`); chạy lại riêng `areas/ess` + `areas/roster` 18/18 xanh |
| `scripts/ci/lint-new-migrations.sh` | **chưa chạy**: máy không có `squawk`. Dev2 có chạy ở máy khác cho dải 11xx: 3 cảnh báo `ban-drop-constraint` (nới CHECK, chấp nhận như core/p2) |

Chưa chạy: toàn bộ `:app:test` của mọi module (People, Recruitment, SaaS ngoài PrivacyIT) trên `ta/p2`.

## 4. TA-INTEGRATE còn mở

| Điểm | Chủ | Ghi chú |
|---|---|---|
| Connector / Public API xác thực bằng tài khoản kỹ thuật | SaaS (BR-SAAS-055/056 trên `saas/p2-integration`) | Chuyển sang API client SaaS, rate limit lên gateway |
| Handler DSR chung cho module `att` (lượt chấm, bảng công, nghỉ phép, BHXH) | T&A | Hiện `CaptureDsrHandler` chỉ phủ GPS/IP/selfie |
| Đổi ca "cùng nhóm năng lực" | People P2 | Tạm so chức danh |
| Danh bạ đồng nghiệp cho ESS (lịch nhóm, đổi ca) | People | Đang mượn nhãn phê duyệt; cũng là câu hỏi DPO |
| Công tác / WFH bắt buộc check-in mobile | T&A (Dev2 × Dev4) | Hiện ngày công tác tính công không cần lượt chấm |
| Dashboard MSS dùng chính sách dung sai (BR-034) và ca gãy / qua đêm (BR-013) | T&A | Hiện dùng `grace_in_min` của ca và giờ bắt đầu ca |
| Quyền mới vào vai trò ESS / LINE_MANAGER của Core (`att.shift_swap.request`, `att.trip.request`, `att.timesheet.confirm`, `att.punch.checkin`, `att.mss.view`…) | Core | Chưa sửa vai trò hệ thống |
| Khóa LPS mới (`LABOUR.REST.*`, `LABOUR.NORMAL_HOURS.MAX_DAY_WEEKLY`, `LABOUR.NIGHT.PROTECTED_RULES`, giới hạn OT theo người, `LEAVE.SI_SICK.ENTITLEMENT_DAYS`) | SaaS/Legal | Cần đưa vào gói pháp lý |
| Sự kiện `att.BusinessTripApproved` sang People | People | Chưa có adapter |
| People P2 Dev1 (kiêm nhiệm, biệt phái) chưa có trong nền | People | Dashboard MSS chỉ xét assignment chính |

## 5. Cần PM/BA chốt (gom từ 4 báo cáo, chi tiết ở báo cáo từng dev)

- **Pháp lý**: tự duyệt OT phát hiện khi chưa có đồng ý của NLĐ (BLLĐ Đ.107); mức giới hạn năm khi các pháp nhân khác chế độ 200h/300h; cơ sở pháp lý và thời hạn lưu GPS/selfie/IP (đề xuất 90 ngày), DPIA mobile; thời hạn giữ lượt chấm khi xóa theo DSR; mức hưởng ốm BHXH 30/40/60 ngày; xoay ca vi phạm VN-05 đang chỉ cảnh báo; lao động được bảo vệ làm ca đêm cần nơi ghi nhận đồng ý.
- **DPO**: nhân viên thấy họ tên đồng nghiệp trong danh sách đổi ca và lịch nghỉ nhóm.
- **C&B / nghiệp vụ**: TOIL hết hạn / nghỉ việc trả theo loại OT gốc, có tự quyết toán theo `people.EmployeeTerminated`; ca linh hoạt làm quá giờ trong khung có tính OT; hủy/rút ngắn phép có cần phê duyệt; công tác/WFH vào ngày nghỉ có sinh OT/nghỉ bù; bảng công tính lại sau xác nhận/ký có tự hủy xác nhận/chữ ký; leo thang 1 lần/kỳ hay hằng ngày; chính sách gán theo đơn vị có kế thừa cho đơn vị con (cần API cây tổ chức Core).
- **Kỹ thuật/PM**: định dạng ZKTeco ADMS cần thử máy thật; NFR-ATT-001 lấy 500/s nền tảng + 50/s/tenant, đường connector có giới hạn theo tenant.

## 6. Việc tiếp theo

1. Chạy `lint-new-migrations.sh` trên máy có `squawk`.
2. Chạy toàn bộ `:app:test` trên `ta/p2`.
3. Lập file đề xuất quyết định PM/BA cho T&A P2 (như `2026-12-22-rec-phase2-decisions.md`).
4. Xử lý các TA-INTEGRATE ở mục 4 khi People P2 Dev1 và SaaS P2 vào nhánh chung.
