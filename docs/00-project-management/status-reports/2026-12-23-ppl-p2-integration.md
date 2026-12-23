# People Phase 2 – tích hợp với Core P2 (2026-12-23)

Nhánh `ppl/p2-integrate` (tách từ `ppl/p2` @ 13d7259). Chưa push, chưa merge vào `ppl/p2`.

## Điểm đã nối

| # | Điểm | File chính | Test |
|---|---|---|---|
| 1 | Vị trí / người giữ vị trí (BR-PPL-038) | `people/internal/infra/position/CorePositionDirectory` (adapter `PositionDirectory` ← `core.api.Positions` + setting `core.position_control` qua `core.api.Settings`), `PeoplePositionHolders` (People cài `core.api.PositionHolders` + `OrgUnitMembers` bằng `PositionIncumbencyService`) | `PositionIncumbencyIT` chạy trên vị trí Core thật (STRICT chặn, SOFT cảnh báo, Core đọc holders/members của People, `Positions.checkAssignment` BLOCK theo holders People) |
| 2 | Tái cơ cấu (BR-PPL-039) | `people/internal/infra/reorg/CoreReorgPackageSource` (adapter ← `core.api.ReorgMappings`; trả lời `mappingCompleted` trong transaction Core riêng **sau khi** transaction People commit), `CoreReorgListener` (`@TransactionalEventListener(AFTER_COMMIT)` của `OrgRestructured` → `ReorgActivations`, eventId suy từ packageId) | `ReorgMappingIT` viết lại: gói Core thật (MERGE, auto-mapping, Tenant Owner tự duyệt, kích hoạt) → People chuyển NV → gói Core `ACTIVE` / `ACTIVATED_WITH_ERRORS` (lỗi `position-full` khi STRICT), sửa + chạy lại; `ReorgPackageIT` vẫn xanh |

### Sửa code Core (lý do)
- `core.api.Positions#inOrgUnit(orgUnitId, asOf)` + cài trong `PositionService`: People cần liệt kê cả vị trí **trống** của một đơn vị cho màn hình định biên (BR-PPL-038/BR-CORE-024); API Core chỉ có tra theo id.
- `OrgPositionBusConsumers.ReorgMappingConsumer`: đọc thêm `failures[].errorCode` (People công bố `errorCode`, Core chỉ đọc `error` → mã lỗi bị mất khi đi qua bus).

### Test support
- Xóa `TestPositionDirectory`, `TestReorgPackageSource` (và bean trong `PeopleOrgTestBeans`).
- `OrgPositionTestBeans` (Core dùng cho `ReorgPackageIT`/`PositionApiIT`, holders/members giả với employment bịa) thêm bean `@Primary ReorgActivations` không làm gì: tắt lần chạy ánh xạ của People trong ngữ cảnh đó (employment bịa không có trong `hr`); hai IT này tự gửi `people.ReorgMappingCompleted`. Chuỗi thật do `ReorgMappingIT` phủ. Bean `@Primary PositionHolders/OrgUnitMembers` của Core vẫn đè cài đặt People trong ngữ cảnh đó → không trùng bean.

## Đang làm / còn lại
3. Ủy quyền (BR-PPL-122), 4. Lưu trữ tài liệu / ký điện tử, 5. Lọc đơn vị đánh giá, 6. Nội bộ People (kỷ luật → nâng bậc; tạm ứng quá hạn trong `PeopleDailyJob`).

## Điểm còn giữ marker và lý do
(cập nhật dần)

## Kết quả test
(cập nhật khi chạy đủ hai lệnh)

## Cần PM/BA chốt
1. Kiểm soát vị trí: People vẫn tính quyết định bằng quy tắc của People (`PositionIncumbencyService.decide`) trên ngân sách Core; khác Core ở chỗ People **không** đòi vị trí khi STRICT (`position-required` của `Positions.checkAssignment`). Cần chốt có bắt buộc vị trí khi STRICT ở phía People không.
2. `OrgStructureLookup` (kiểm tra đơn vị/vị trí tồn tại khi phân công, suy ra quản lý theo vị trí) vẫn là stub `NONE` — không có marker PPL-INTEGRATE và bật lên sẽ làm mọi IT People dùng id đơn vị/vị trí phải tồn tại ở Core. Đề xuất làm riêng.
