# Runbook sao lưu và khôi phục thảm họa (NFR-SAAS-006)

Nguồn: BRD 06 NFR-SAAS-006, ADR-0017 (hosting, DR), ADR-0036 (tier riêng, khôi phục theo tenant), DESIGN §14, quyết định D-05 (backup giữ dữ liệu đã xóa tối đa 35 ngày, **chờ tuyên bố DPO**).

| Mục tiêu | Giá trị | Cách đạt |
|---|---|---|
| RPO | ≤ 15 phút | Lưu trữ WAL liên tục (`archive_timeout` 5 phút) sang object storage DC2 + replica cluster ở DC2 trễ vài giây |
| RTO | ≤ 4 h (dùng chung), ≤ 2 h (Enterprise) | Promote replica DC2; hoặc khôi phục từ object storage |
| Sao lưu | Base backup hằng ngày 02:00 (giờ VN), WAL liên tục | `ScheduledBackup` CloudNativePG (Barman Cloud) |
| Lưu giữ | 35 ngày | `retentionPolicy: 35d` |
| Mã hóa | AES-256 | Object storage mã hóa phía server + bucket mặc định mã hóa; bản sao lưu cục bộ mã hóa bằng openssl (passphrase trong vault) |
| Vị trí | DC thứ hai tại VN | Bucket ở DC2, không ra nước ngoài (BR-SAAS-024) |
| Kiểm thử | Hằng quý | `scripts/restore-drill-k8s.sh` (production) / `scripts/local-restore-drill.sh` (máy đơn) |

## 1. Thành phần

| Tệp | Dùng khi |
|---|---|
| `cnpg/cluster-pool.yaml` | Cluster pool ở DC1 + lịch backup hằng ngày (template, render bằng `envsubst` từ overlay `infra/environments/<env>`) |
| `cnpg/replica-cluster-dc2.yaml` | Replica cluster ở DC2 (đọc WAL archive + stream) |
| `cnpg/restore-drill-cluster.yaml` | Cluster tạm khôi phục theo thời điểm (diễn tập, khôi phục theo tenant) |
| `scripts/restore-drill-k8s.sh` | Diễn tập khôi phục trên Kubernetes, ra báo cáo JSON (RTO, bằng chứng RPO) |
| `scripts/local-backup.sh` | Base backup mã hóa của PostgreSQL chạy trong Docker (stack local, VM staging không có CNPG) |
| `scripts/local-restore-drill.sh` | Khôi phục bản trên vào container mới, chạy kiểm tra, ra báo cáo JSON |
| `scripts/verify-restore.sql` | Các kiểm tra sau khôi phục: đủ schema, lịch sử migration, RLS FORCE trên mọi bảng tenant, role ứng dụng, số tenant, sự kiện audit mới nhất (RPO), outbox chưa phát, chuỗi audit khớp, job RUNNING |

Secret (`yhrm-backup-s3`, passphrase backup cục bộ, chứng chỉ replication) lấy từ vault (ADR-0017), không commit.

## 2. Vận hành hằng ngày

- Cảnh báo (PodMonitor CNPG → Prometheus): WAL archive cuối cũ hơn 10 phút; backup thành công cuối cũ hơn 26 giờ; replica DC2 trễ hơn 5 phút; bucket DC2 gần đầy.
- Backup thủ công trước thay đổi lớn (migration phá vỡ, purge tenant): `kubectl cnpg backup <cluster> -n <ns>` rồi chờ `Backup` ở trạng thái `completed`.
- Không bao giờ chạy `pg_restore` / khôi phục đè lên cluster pool đang chạy.

## 3. Diễn tập khôi phục hằng quý

1. Chọn thời điểm mục tiêu (mặc định 15 phút trước). Ghi ticket thay đổi.
2. Chạy ở context của DC2:
   ```bash
   export YHRM_PG_CLUSTER=yhrm-pool-1 YHRM_BACKUP_BUCKET=... YHRM_BACKUP_ENDPOINT=https://... \
          YHRM_PG_STORAGE=200Gi YHRM_PG_STORAGE_CLASS=... YHRM_RTO_SECONDS=14400
   infra/backup/scripts/restore-drill-k8s.sh reports/
   ```
3. Đạt khi: mọi kiểm tra `ok`, tổng thời gian ≤ RTO, và `latestRestoredAuditEvent` cách `recoveryTarget` ≤ 15 phút (RPO).
4. Lưu báo cáo JSON vào hồ sơ SLA (báo cáo SLA nền tảng, BRD §8) và ghi kết quả vào ticket. Thất bại → sự cố mức cao, sửa trước kỳ diễn tập kế tiếp.
5. Enterprise / tier riêng: chạy với `YHRM_RTO_SECONDS=7200` trên repository backup riêng của cluster đó.

Trên máy đơn / staging không có CNPG:
```bash
YHRM_BACKUP_PASSPHRASE_FILE=/run/secrets/backup-pass infra/backup/scripts/local-backup.sh yhrm-postgres /backups
YHRM_BACKUP_PASSPHRASE_FILE=/run/secrets/backup-pass infra/backup/scripts/local-restore-drill.sh /backups/yhrm-<stamp>.tar.gz.enc
```
(chỉ khôi phục tới thời điểm backup; PITR cần WAL archive, tức CNPG).

Kết quả chạy thử 2026-12-29 trên PostgreSQL 17.11 nạp DDL baseline: backup 5,8 MB trong 3 giây, diễn tập PASSED trong 5 giây, 9/9 kiểm tra đạt; passphrase sai → dừng (mã 2), không khởi động container.

## 4. Chuyển sang DC2 (failover)

Quyết định failover: Incident Commander + PO trực (DC1 mất > 30 phút hoặc mất dữ liệu ở DC1).

1. Dừng ghi ở DC1 nếu còn chạy (scale ứng dụng về 0) để tránh split-brain.
2. Promote replica: `kubectl -n <ns> patch cluster yhrm-pool-1-dc2 --type merge -p '{"spec":{"replica":{"enabled":false}}}'`; chờ `Ready`.
3. Argo CD ở DC2: đồng bộ ứng dụng với chuỗi kết nối DC2; Keycloak, Valkey, object storage theo runbook của từng dịch vụ (object storage đã sao chép hai site).
4. Chuyển DNS (script của nhà cung cấp hạ tầng).
5. Kiểm tra: chạy `verify-restore.sql` trên primary mới; job scheduler tự đưa job `RUNNING` cũ về `READY` (`saas.requeue_stale_jobs`); outbox relay tiếp tục từ `published_at IS NULL`.
6. Thông báo tenant (mẫu sự cố) và ghi platform audit.
7. Khi DC1 trở lại: dựng DC1 thành replica của DC2 rồi chuyển về theo kế hoạch (cửa sổ bảo trì).

## 5. Khôi phục dữ liệu của một tenant (dùng chung)

Không bao giờ khôi phục một phần vào pool dùng chung (DESIGN §3, ADR-0036 §4):
1. PITR cluster pool vào cluster tạm (`cnpg/restore-drill-cluster.yaml`, thời điểm trước sự cố).
2. Xuất tenant từ cluster tạm theo định dạng `yhrm-tenant-export/1` (BR-SAAS-018).
3. Nhập vào một sandbox tenant (BR-SAAS-031) để tenant đối chiếu; chỉnh dữ liệu thật qua chức năng nghiệp vụ hoặc adjustment có audit.
4. Xóa cluster tạm; ghi `operator_access_log` + platform audit (truy cập dữ liệu tenant có lý do, ticket).

Tenant tier riêng: khôi phục nguyên cluster của tenant.

## 6. Dữ liệu đã xóa trong backup (D-05)

- Crypto-shred (DSR, purge tenant) có hiệu lực ngay với cột P3 trong backup vì DEK/KEK nằm ở keyring của platform cluster, không nằm trong backup pool (ADR-0026, ADR-0036).
- Dữ liệu P2 dạng rõ còn trong backup tối đa 35 ngày rồi hết hạn. Khôi phục một backup cũ hơn một lần xóa theo DSR / purge: **phải chạy lại các yêu cầu xóa** đã hoàn tất sau thời điểm khôi phục (danh sách từ `saas.data_subject_request` và `saas.tenant_purge_run` của platform cluster) trước khi mở cho người dùng.

## 7. Còn chờ

- Hạ tầng production (Kubernetes DC1/DC2, object storage có object lock, KMS): chưa có; các manifest là template.
- Tuyên bố DPO về D-05; xác nhận 35 ngày với pháp chế.
- Đo RTO/RPO thật trên dữ liệu kích thước production (10.000+ nhân viên mỗi tenant lớn).
