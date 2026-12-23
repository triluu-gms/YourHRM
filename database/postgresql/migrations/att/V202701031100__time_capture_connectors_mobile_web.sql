-- att: online time capture, T&A phase 2 Dev2 (BRD 03 BR-ATT-021/023/024/026/085, NFR-ATT-001/004/008/009/011).
--
--   * att.device                 connector type / adapter of an online device (AGENT_PUSH / AGENT_PULL / DIRECT_PUSH,
--                                BR-ATT-021); FILE_IMPORT devices are unchanged. Heartbeat, agent buffer and measured
--                                clock offset live in att.device_connector_state (BR-ATT-026, NFR-ATT-004).
--   * att.device_ingest_batch    one receipt per batch pushed by a connector or the public API: idempotent by
--                                (device scope, batch_key) so an agent that re-sends its offline buffer never doubles
--                                punches (NFR-ATT-001/004). Append-only.
--   * att.raw_punch              new sources DEVICE / MOBILE / WEB / API; new statuses MERGED (duplicate inside the
--                                merge window, BR-ATT-026) and REVIEW (mobile / web punch outside the zone or flagged
--                                as spoofed, BR-ATT-023, NFR-ATT-009); provenance columns. GPS / selfie are NOT stored
--                                on the punch: geo_enc / photo_ref_enc stay NULL (raw_punch_p2_ck unchanged) because
--                                evidence is append-only and these values must be purged after their retention.
--   * att.geofence(_wifi)        allowed check-in zones: centre + radius per legal entity / location, allowed Wi-Fi
--                                SSID / BSSID (BR-ATT-023).
--   * att.punch_capture          every mobile / web / API check-in attempt with its outcome; coordinates and IP are
--                                encrypted / purgeable sensitive data (NFR-ATT-008, PDPL 2025 / ND 13/2023
--                                [verify-legal]); only the decision columns and the purge may change.
--   * att.punch_selfie           the selfie of a check-in, encrypted under the person's subject key, purged after
--                                the retention (default 90 days). No biometric template is ever stored.
SET lock_timeout = '3s';
SET statement_timeout = '120s';

-- ------------------------------------------------------------------------------------------------ device connector
ALTER TABLE att.device
  ADD COLUMN IF NOT EXISTS adapter_code            text,
  ADD COLUMN IF NOT EXISTS apply_clock_correction  boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN att.device.adapter_code IS 'pii:P0 vendor protocol of an online device: ZKTECO_ADMS | GENERIC_JSON | FAKE (BR-ATT-021)';
COMMENT ON COLUMN att.device.apply_clock_correction IS 'pii:P0 normalise punch_at by the measured clock offset (BR-ATT-026); off = alert only';

-- runtime state of an online connector, kept apart from att.device so that heartbeats do not flood the row audit
CREATE TABLE att.device_connector_state (
  tenant_id               uuid NOT NULL,
  device_id               uuid NOT NULL,
  clock_offset_sec        int,
  clock_checked_at        timestamptz,
  clock_drift_alerted_at  timestamptz,
  last_heartbeat_at       timestamptz,
  last_batch_at           timestamptz,
  agent_version           text,
  buffered_count          int,
  oldest_buffered_at      timestamptz,
  updated_at              timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT device_connector_state_pk PRIMARY KEY (tenant_id, device_id),
  CONSTRAINT device_connector_state_device_fk FOREIGN KEY (tenant_id, device_id) REFERENCES att.device (tenant_id, id),
  CONSTRAINT device_connector_state_buffer_ck CHECK (buffered_count IS NULL OR buffered_count >= 0)
);
COMMENT ON TABLE att.device_connector_state IS 'Heartbeat, agent buffer and clock state of online devices (BR-ATT-021/026, NFR-ATT-004)';
COMMENT ON COLUMN att.device_connector_state.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.device_connector_state.device_id IS 'pii:P0 device';
COMMENT ON COLUMN att.device_connector_state.clock_offset_sec IS 'pii:P0 device clock minus server clock (seconds) at the last batch / heartbeat';
COMMENT ON COLUMN att.device_connector_state.clock_checked_at IS 'pii:P0 when the offset was measured';
COMMENT ON COLUMN att.device_connector_state.clock_drift_alerted_at IS 'pii:P0 last clock drift alert (one per day at most)';
COMMENT ON COLUMN att.device_connector_state.last_heartbeat_at IS 'pii:P0 last heartbeat of the connector agent';
COMMENT ON COLUMN att.device_connector_state.last_batch_at IS 'pii:P0 last punch batch received';
COMMENT ON COLUMN att.device_connector_state.agent_version IS 'pii:P0 connector agent version';
COMMENT ON COLUMN att.device_connector_state.buffered_count IS 'pii:P0 punches waiting in the agent offline buffer (NFR-ATT-004)';
COMMENT ON COLUMN att.device_connector_state.oldest_buffered_at IS 'pii:P0 oldest buffered punch of the agent';
COMMENT ON COLUMN att.device_connector_state.updated_at IS 'pii:P0 last change';

ALTER TABLE att.device DROP CONSTRAINT IF EXISTS device_connector_ck;
ALTER TABLE att.device ADD CONSTRAINT device_connector_ck
  CHECK (connector_type IN ('FILE_IMPORT','AGENT_PUSH','AGENT_PULL','DIRECT_PUSH')) NOT VALID;
ALTER TABLE att.device VALIDATE CONSTRAINT device_connector_ck;
ALTER TABLE att.device ADD CONSTRAINT device_adapter_ck
  CHECK ((connector_type = 'FILE_IMPORT' AND adapter_code IS NULL)
      OR (connector_type <> 'FILE_IMPORT' AND adapter_code IN ('ZKTECO_ADMS','GENERIC_JSON','FAKE'))) NOT VALID;
ALTER TABLE att.device VALIDATE CONSTRAINT device_adapter_ck;

-- ---------------------------------------------------------------------------------------------- ingest batches
CREATE TABLE att.device_ingest_batch (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  device_id          uuid,                                 -- NULL for the public API without a device
  scope_key          uuid GENERATED ALWAYS AS (coalesce(device_id, '00000000-0000-0000-0000-000000000000'::uuid)) STORED,
  batch_key          text NOT NULL,                        -- sender's batch id, or sha256 of the payload
  source             text NOT NULL,
  adapter_code       text,
  client_ref         text,                                 -- API client / technical account that sent it
  device_clock_at    timestamptz,                          -- device clock when the batch was sent
  clock_offset_sec   int,
  item_count         int NOT NULL,
  inserted_count     int NOT NULL,
  duplicate_count    int NOT NULL,
  merged_count       int NOT NULL,
  quarantined_count  int NOT NULL,
  rejected_count     int NOT NULL,
  first_punch_at     timestamptz,
  last_punch_at      timestamptz,
  received_at        timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT device_ingest_batch_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT device_ingest_batch_key_uq UNIQUE (tenant_id, scope_key, batch_key),
  CONSTRAINT device_ingest_batch_device_fk FOREIGN KEY (tenant_id, device_id) REFERENCES att.device (tenant_id, id),
  CONSTRAINT device_ingest_batch_source_ck CHECK (source IN ('DEVICE','API')),
  CONSTRAINT device_ingest_batch_key_ck CHECK (length(batch_key) BETWEEN 1 AND 128),
  CONSTRAINT device_ingest_batch_counts_ck CHECK (item_count >= 0 AND inserted_count >= 0 AND duplicate_count >= 0
    AND merged_count >= 0 AND quarantined_count >= 0 AND rejected_count >= 0)
);
CREATE INDEX device_ingest_batch_device_ix ON att.device_ingest_batch (tenant_id, device_id, received_at);
COMMENT ON TABLE att.device_ingest_batch IS
  'Receipts of punch batches from online connectors / the public API (BR-ATT-021/085): idempotent by batch key (NFR-ATT-004)';
COMMENT ON COLUMN att.device_ingest_batch.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.device_ingest_batch.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.device_ingest_batch.device_id IS 'pii:P0 device that sent the batch (NULL: public API without device)';
COMMENT ON COLUMN att.device_ingest_batch.scope_key IS 'pii:P0 device id or the zero uuid (uniqueness scope of batch_key)';
COMMENT ON COLUMN att.device_ingest_batch.batch_key IS 'pii:P0 sender batch id or payload hash (idempotency)';
COMMENT ON COLUMN att.device_ingest_batch.source IS 'pii:P0 DEVICE | API';
COMMENT ON COLUMN att.device_ingest_batch.adapter_code IS 'pii:P0 adapter that parsed the payload';
COMMENT ON COLUMN att.device_ingest_batch.client_ref IS 'pii:P1 API client / technical account reference';
COMMENT ON COLUMN att.device_ingest_batch.device_clock_at IS 'pii:P0 device clock at send time';
COMMENT ON COLUMN att.device_ingest_batch.clock_offset_sec IS 'pii:P0 measured device clock offset (seconds)';
COMMENT ON COLUMN att.device_ingest_batch.item_count IS 'pii:P0 punches in the batch';
COMMENT ON COLUMN att.device_ingest_batch.inserted_count IS 'pii:P0 punches stored (incl. quarantined / merged)';
COMMENT ON COLUMN att.device_ingest_batch.duplicate_count IS 'pii:P0 punches already stored (same identity)';
COMMENT ON COLUMN att.device_ingest_batch.merged_count IS 'pii:P0 punches stored as MERGED duplicates (BR-ATT-026)';
COMMENT ON COLUMN att.device_ingest_batch.quarantined_count IS 'pii:P0 punches stored as QUARANTINED_*';
COMMENT ON COLUMN att.device_ingest_batch.rejected_count IS 'pii:P0 items refused (invalid, too old, month not open)';
COMMENT ON COLUMN att.device_ingest_batch.first_punch_at IS 'pii:P0 earliest punch of the batch';
COMMENT ON COLUMN att.device_ingest_batch.last_punch_at IS 'pii:P0 latest punch of the batch';
COMMENT ON COLUMN att.device_ingest_batch.received_at IS 'pii:P0 when the batch was received';
COMMENT ON COLUMN att.device_ingest_batch.created_by IS 'pii:P1 user account / technical account';

CREATE OR REPLACE FUNCTION att.tg_append_only_capture()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND sys.purge_bypass(OLD.tenant_id) THEN
    RETURN OLD;                                          -- D9 tenant purge (DESIGN §3.7)
  END IF;
  RAISE EXCEPTION '% is append-only', TG_TABLE_NAME USING ERRCODE = '55000';
END $$;
CREATE TRIGGER trg_device_ingest_batch_guard BEFORE UPDATE OR DELETE ON att.device_ingest_batch
  FOR EACH ROW EXECUTE FUNCTION att.tg_append_only_capture();

-- ------------------------------------------------------------------------------------------------- raw punch
ALTER TABLE att.raw_punch
  ADD COLUMN IF NOT EXISTS ingest_batch_id   uuid,
  ADD COLUMN IF NOT EXISTS capture_id        uuid,
  ADD COLUMN IF NOT EXISTS merged_into_id    uuid,
  ADD COLUMN IF NOT EXISTS clock_offset_sec  int;
COMMENT ON COLUMN att.raw_punch.ingest_batch_id IS 'pii:P0 att.device_ingest_batch of a DEVICE / API punch';
COMMENT ON COLUMN att.raw_punch.capture_id IS 'pii:P0 att.punch_capture of a MOBILE / WEB punch';
COMMENT ON COLUMN att.raw_punch.merged_into_id IS 'pii:P0 the punch a MERGED duplicate was merged into (BR-ATT-026)';
COMMENT ON COLUMN att.raw_punch.clock_offset_sec IS 'pii:P0 device clock offset applied to punch_at (local_ts stays as received)';

ALTER TABLE att.raw_punch DROP CONSTRAINT IF EXISTS raw_punch_source_ck;
ALTER TABLE att.raw_punch ADD CONSTRAINT raw_punch_source_ck
  CHECK (source IN ('IMPORT','DEVICE','MOBILE','WEB','API')) NOT VALID;
ALTER TABLE att.raw_punch VALIDATE CONSTRAINT raw_punch_source_ck;
ALTER TABLE att.raw_punch DROP CONSTRAINT IF EXISTS raw_punch_validation_ck;
ALTER TABLE att.raw_punch ADD CONSTRAINT raw_punch_validation_ck CHECK (validation_status IN
  ('PENDING','VALID','QUARANTINED_UNMAPPED','QUARANTINED_EXPIRED','QUARANTINED_UNKNOWN_DEVICE','IGNORED',
   'MERGED','REVIEW')) NOT VALID;
ALTER TABLE att.raw_punch VALIDATE CONSTRAINT raw_punch_validation_ck;
ALTER TABLE att.raw_punch ADD CONSTRAINT raw_punch_online_ck
  CHECK ((source NOT IN ('DEVICE','API') OR ingest_batch_id IS NOT NULL)
     AND (source NOT IN ('MOBILE','WEB') OR capture_id IS NOT NULL)
     AND (validation_status <> 'MERGED' OR (merged_into_id IS NOT NULL AND employment_id IS NOT NULL))
     AND (validation_status <> 'REVIEW' OR employment_id IS NOT NULL)) NOT VALID;
ALTER TABLE att.raw_punch VALIDATE CONSTRAINT raw_punch_online_ck;
CREATE INDEX IF NOT EXISTS raw_punch_review_ix ON att.raw_punch (tenant_id, work_date_hint)
  WHERE validation_status = 'REVIEW';

-- MERGED is a final state like VALID / IGNORED; REVIEW is resolved once (VALID or IGNORED)
CREATE OR REPLACE FUNCTION att.tg_raw_punch_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  allowed constant text[] := ARRAY['employment_id','legal_entity_id','org_unit_id','enrolment_mapping_id',
                                   'validation_status','matched_at','matched_by'];
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF sys.purge_bypass(OLD.tenant_id) THEN
      RETURN OLD;                                          -- D9 tenant purge (DESIGN §3.7)
    END IF;
    RAISE EXCEPTION 'att.raw_punch is append-only (BR-ATT-027); purge only by partition detach/archive'
      USING ERRCODE = '55000';
  END IF;
  IF (to_jsonb(NEW) - allowed) IS DISTINCT FROM (to_jsonb(OLD) - allowed) THEN
    RAISE EXCEPTION 'att.raw_punch evidence columns are immutable (BR-ATT-027); only matching columns may change'
      USING ERRCODE = '55000';
  END IF;
  IF OLD.validation_status IN ('VALID','IGNORED','MERGED') THEN
    RAISE EXCEPTION 'att.raw_punch % is already resolved (%)', OLD.id, OLD.validation_status USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;

-- ---------------------------------------------------------------------------------------------------- geofence
CREATE TABLE att.geofence (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  code             text NOT NULL,
  name             text NOT NULL,
  legal_entity_id  uuid NOT NULL,                        -- -> core.legal_entity (soft)
  location_id      uuid,                                 -- -> core.location (soft); NULL = every location of the LE
  latitude         numeric(9,6),                         -- NULL with radius = the location's coordinates (Core)
  longitude        numeric(9,6),
  radius_m         int,                                  -- NULL = Wi-Fi only zone
  status           text NOT NULL DEFAULT 'ACTIVE',
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT geofence_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT geofence_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT geofence_status_ck CHECK (status IN ('ACTIVE','INACTIVE')),
  CONSTRAINT geofence_coord_ck CHECK ((latitude IS NULL) = (longitude IS NULL)
    AND (latitude IS NULL OR latitude BETWEEN -90 AND 90) AND (longitude IS NULL OR longitude BETWEEN -180 AND 180)),
  CONSTRAINT geofence_radius_ck CHECK (radius_m IS NULL OR radius_m BETWEEN 10 AND 5000),
  CONSTRAINT geofence_centre_ck CHECK (latitude IS NULL OR radius_m IS NOT NULL)
);
CREATE INDEX geofence_scope_ix ON att.geofence (tenant_id, legal_entity_id, location_id);
COMMENT ON TABLE att.geofence IS 'Allowed check-in zones per legal entity / location (BR-ATT-023)';
COMMENT ON COLUMN att.geofence.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.geofence.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.geofence.code IS 'pii:P0 zone code';
COMMENT ON COLUMN att.geofence.name IS 'pii:P0 zone name';
COMMENT ON COLUMN att.geofence.legal_entity_id IS 'pii:P0 legal entity (soft)';
COMMENT ON COLUMN att.geofence.location_id IS 'pii:P0 work location (soft), NULL = whole legal entity';
COMMENT ON COLUMN att.geofence.latitude IS 'pii:P0 workplace centre (not personal data)';
COMMENT ON COLUMN att.geofence.longitude IS 'pii:P0 workplace centre (not personal data)';
COMMENT ON COLUMN att.geofence.radius_m IS 'pii:P0 radius in metres';
COMMENT ON COLUMN att.geofence.status IS 'pii:P0 ACTIVE | INACTIVE';
COMMENT ON COLUMN att.geofence.created_at IS 'pii:P0 created';
COMMENT ON COLUMN att.geofence.created_by IS 'pii:P1 creator';
COMMENT ON COLUMN att.geofence.updated_at IS 'pii:P0 updated';
COMMENT ON COLUMN att.geofence.updated_by IS 'pii:P1 last editor';
COMMENT ON COLUMN att.geofence.version IS 'pii:P0 optimistic lock';

CREATE TABLE att.geofence_wifi (
  tenant_id     uuid NOT NULL,
  id            uuid NOT NULL DEFAULT sys.uuid_v7(),
  geofence_id   uuid NOT NULL,
  ssid          text,
  bssid         text,                                    -- lower-case aa:bb:cc:dd:ee:ff
  created_at    timestamptz NOT NULL DEFAULT now(),
  created_by    uuid,
  CONSTRAINT geofence_wifi_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT geofence_wifi_geofence_fk FOREIGN KEY (tenant_id, geofence_id) REFERENCES att.geofence (tenant_id, id)
    ON DELETE CASCADE,
  CONSTRAINT geofence_wifi_any_ck CHECK (ssid IS NOT NULL OR bssid IS NOT NULL),
  CONSTRAINT geofence_wifi_bssid_ck CHECK (bssid IS NULL OR bssid ~ '^([0-9a-f]{2}:){5}[0-9a-f]{2}$'),
  CONSTRAINT geofence_wifi_ssid_ck CHECK (ssid IS NULL OR length(ssid) BETWEEN 1 AND 32)
);
CREATE UNIQUE INDEX geofence_wifi_uq ON att.geofence_wifi (tenant_id, geofence_id, coalesce(ssid, ''), coalesce(bssid, ''));
COMMENT ON TABLE att.geofence_wifi IS 'Wi-Fi networks that place a check-in inside the zone (BR-ATT-023)';
COMMENT ON COLUMN att.geofence_wifi.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.geofence_wifi.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.geofence_wifi.geofence_id IS 'pii:P0 zone';
COMMENT ON COLUMN att.geofence_wifi.ssid IS 'pii:P0 office network name';
COMMENT ON COLUMN att.geofence_wifi.bssid IS 'pii:P0 office access point MAC';
COMMENT ON COLUMN att.geofence_wifi.created_at IS 'pii:P0 created';
COMMENT ON COLUMN att.geofence_wifi.created_by IS 'pii:P1 creator';

-- ---------------------------------------------------------------------------------------------- punch capture
CREATE TABLE att.punch_capture (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id        uuid NOT NULL,                    -- -> hr.employment (soft)
  person_id            uuid NOT NULL,                    -- -> hr.person (soft); subject key of the sealed values
  channel              text NOT NULL,
  client_ref           text NOT NULL,                    -- client idempotency key (offline replay)
  captured_at          timestamptz NOT NULL DEFAULT now(),  -- server time = punch time (online)
  client_captured_at   timestamptz,                      -- device time of an offline capture
  legal_entity_id      uuid,
  location_id          uuid,
  direction            text NOT NULL DEFAULT 'UNKNOWN',
  outcome              text NOT NULL,
  reasons              text[] NOT NULL DEFAULT '{}',
  geofence_id          uuid,
  distance_m           int,
  accuracy_m           int,
  wifi_matched         boolean,
  ip_allowed           boolean,
  mock_location        boolean NOT NULL DEFAULT false,
  integrity_flags      text[] NOT NULL DEFAULT '{}',
  geo_enc              bytea,                            -- {"lat","lng","acc"} sealed under the person's key
  ip_enc               bytea,                            -- client IP sealed under the person's key
  key_version          int,
  selfie_id            uuid,
  raw_punch_id         uuid,
  punch_hint           date,
  review_status        text,
  reviewed_at          timestamptz,
  reviewed_by          uuid,
  review_note          text,
  purge_after          date NOT NULL,
  purged_at            timestamptz,
  created_by           uuid,
  CONSTRAINT punch_capture_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT punch_capture_client_uq UNIQUE (tenant_id, employment_id, client_ref),
  CONSTRAINT punch_capture_channel_ck CHECK (channel IN ('MOBILE','WEB')),
  CONSTRAINT punch_capture_direction_ck CHECK (direction IN ('IN','OUT','UNKNOWN')),
  CONSTRAINT punch_capture_outcome_ck CHECK (outcome IN ('ACCEPTED','REVIEW','REJECTED')),
  CONSTRAINT punch_capture_ref_ck CHECK (length(client_ref) BETWEEN 1 AND 80),
  CONSTRAINT punch_capture_punch_ck CHECK ((outcome = 'REJECTED') = (raw_punch_id IS NULL)
    AND (raw_punch_id IS NULL) = (punch_hint IS NULL)),
  CONSTRAINT punch_capture_review_ck CHECK (review_status IS NULL OR review_status IN ('PENDING','APPROVED','REJECTED')),
  CONSTRAINT punch_capture_sealed_ck CHECK ((geo_enc IS NULL AND ip_enc IS NULL) OR key_version IS NOT NULL)
);
CREATE INDEX punch_capture_employment_ix ON att.punch_capture (tenant_id, employment_id, captured_at);
CREATE INDEX punch_capture_review_ix ON att.punch_capture (tenant_id, legal_entity_id, captured_at)
  WHERE review_status = 'PENDING';
CREATE INDEX punch_capture_purge_ix ON att.punch_capture (tenant_id, purge_after) WHERE purged_at IS NULL;
COMMENT ON TABLE att.punch_capture IS
  'Mobile / web check-in attempts (BR-ATT-023/024, NFR-ATT-009); sensitive values sealed and purged after retention (NFR-ATT-008)';
COMMENT ON COLUMN att.punch_capture.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.punch_capture.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.punch_capture.employment_id IS 'pii:P1 employment (soft)';
COMMENT ON COLUMN att.punch_capture.person_id IS 'pii:P1 person (soft), subject key owner';
COMMENT ON COLUMN att.punch_capture.channel IS 'pii:P0 MOBILE | WEB';
COMMENT ON COLUMN att.punch_capture.client_ref IS 'pii:P0 client idempotency key';
COMMENT ON COLUMN att.punch_capture.captured_at IS 'pii:P2 presence data: server time of the check-in';
COMMENT ON COLUMN att.punch_capture.client_captured_at IS 'pii:P2 presence data: device time of an offline check-in';
COMMENT ON COLUMN att.punch_capture.legal_entity_id IS 'pii:P0 legal entity on the day (data scope)';
COMMENT ON COLUMN att.punch_capture.location_id IS 'pii:P0 work location on the day';
COMMENT ON COLUMN att.punch_capture.direction IS 'pii:P0 IN | OUT | UNKNOWN';
COMMENT ON COLUMN att.punch_capture.outcome IS 'pii:P0 ACCEPTED | REVIEW | REJECTED';
COMMENT ON COLUMN att.punch_capture.reasons IS 'pii:P1 why it was not accepted (codes only)';
COMMENT ON COLUMN att.punch_capture.geofence_id IS 'pii:P0 nearest / matched zone';
COMMENT ON COLUMN att.punch_capture.distance_m IS 'pii:P2 distance to the zone (metres), derived from GPS';
COMMENT ON COLUMN att.punch_capture.accuracy_m IS 'pii:P1 reported GPS accuracy';
COMMENT ON COLUMN att.punch_capture.wifi_matched IS 'pii:P1 the reported Wi-Fi was an allowed one';
COMMENT ON COLUMN att.punch_capture.ip_allowed IS 'pii:P1 the IP was in an allowed range (web)';
COMMENT ON COLUMN att.punch_capture.mock_location IS 'pii:P1 spoofed location detected (NFR-ATT-009)';
COMMENT ON COLUMN att.punch_capture.integrity_flags IS 'pii:P1 integrity signals (ROOTED, MOCK_PROVIDER, ...)';
COMMENT ON COLUMN att.punch_capture.geo_enc IS 'pii:P3 GPS coordinates, subject DEK, purged after retention';
COMMENT ON COLUMN att.punch_capture.ip_enc IS 'pii:P3 client IP address, subject DEK, purged after retention';
COMMENT ON COLUMN att.punch_capture.key_version IS 'pii:P0 subject key version of the sealed values';
COMMENT ON COLUMN att.punch_capture.selfie_id IS 'pii:P0 att.punch_selfie';
COMMENT ON COLUMN att.punch_capture.raw_punch_id IS 'pii:P0 att.raw_punch created (NULL when rejected)';
COMMENT ON COLUMN att.punch_capture.punch_hint IS 'pii:P0 work_date_hint of the raw punch';
COMMENT ON COLUMN att.punch_capture.review_status IS 'pii:P0 PENDING | APPROVED | REJECTED for REVIEW captures';
COMMENT ON COLUMN att.punch_capture.reviewed_at IS 'pii:P0 decision time';
COMMENT ON COLUMN att.punch_capture.reviewed_by IS 'pii:P1 reviewer';
COMMENT ON COLUMN att.punch_capture.review_note IS 'pii:P1 reviewer note';
COMMENT ON COLUMN att.punch_capture.purge_after IS 'pii:P0 date after which the sealed values are purged';
COMMENT ON COLUMN att.punch_capture.purged_at IS 'pii:P0 when the sealed values were purged';
COMMENT ON COLUMN att.punch_capture.created_by IS 'pii:P1 user account';

CREATE OR REPLACE FUNCTION att.tg_punch_capture_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  allowed constant text[] := ARRAY['review_status','reviewed_at','reviewed_by','review_note',
                                   'geo_enc','ip_enc','purged_at'];
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF sys.purge_bypass(OLD.tenant_id) THEN
      RETURN OLD;
    END IF;
    RAISE EXCEPTION 'att.punch_capture is append-only' USING ERRCODE = '55000';
  END IF;
  IF (to_jsonb(NEW) - allowed) IS DISTINCT FROM (to_jsonb(OLD) - allowed) THEN
    RAISE EXCEPTION 'att.punch_capture: only the review decision and the purge may change' USING ERRCODE = '55000';
  END IF;
  IF (NEW.geo_enc IS NOT NULL AND NEW.geo_enc IS DISTINCT FROM OLD.geo_enc)
     OR (NEW.ip_enc IS NOT NULL AND NEW.ip_enc IS DISTINCT FROM OLD.ip_enc) THEN
    RAISE EXCEPTION 'att.punch_capture: sealed values can only be purged' USING ERRCODE = '55000';
  END IF;
  IF OLD.review_status IN ('APPROVED','REJECTED') AND NEW.review_status IS DISTINCT FROM OLD.review_status THEN
    RAISE EXCEPTION 'att.punch_capture % is already decided', OLD.id USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_punch_capture_guard BEFORE UPDATE OR DELETE ON att.punch_capture
  FOR EACH ROW EXECUTE FUNCTION att.tg_punch_capture_guard();

CREATE TABLE att.punch_selfie (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  capture_id        uuid NOT NULL,
  person_id         uuid NOT NULL,
  content_type      text NOT NULL,
  byte_size         int NOT NULL,
  photo_enc         bytea,                                 -- NULL once purged
  key_version       int NOT NULL,
  liveness_score    numeric(4,3),
  liveness_passed   boolean,
  retain_until      date NOT NULL,
  purged_at         timestamptz,
  created_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT punch_selfie_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT punch_selfie_capture_fk FOREIGN KEY (tenant_id, capture_id) REFERENCES att.punch_capture (tenant_id, id),
  CONSTRAINT punch_selfie_capture_uq UNIQUE (tenant_id, capture_id),
  CONSTRAINT punch_selfie_type_ck CHECK (content_type IN ('image/jpeg','image/png','image/webp')),
  CONSTRAINT punch_selfie_size_ck CHECK (byte_size BETWEEN 1 AND 2097152),
  CONSTRAINT punch_selfie_score_ck CHECK (liveness_score IS NULL OR liveness_score BETWEEN 0 AND 1),
  CONSTRAINT punch_selfie_purge_ck CHECK ((photo_enc IS NULL) = (purged_at IS NOT NULL))
);
CREATE INDEX punch_selfie_retention_ix ON att.punch_selfie (tenant_id, retain_until) WHERE purged_at IS NULL;
COMMENT ON TABLE att.punch_selfie IS
  'Check-in selfies (BR-ATT-023), encrypted under the person''s key, purged after retention (NFR-ATT-008, default 90 days)';
COMMENT ON COLUMN att.punch_selfie.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.punch_selfie.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.punch_selfie.capture_id IS 'pii:P0 check-in attempt';
COMMENT ON COLUMN att.punch_selfie.person_id IS 'pii:P1 person (soft), subject key owner';
COMMENT ON COLUMN att.punch_selfie.content_type IS 'pii:P0 image type';
COMMENT ON COLUMN att.punch_selfie.byte_size IS 'pii:P0 image size';
COMMENT ON COLUMN att.punch_selfie.photo_enc IS 'pii:P3 face photo, subject DEK; never a biometric template';
COMMENT ON COLUMN att.punch_selfie.key_version IS 'pii:P0 subject key version';
COMMENT ON COLUMN att.punch_selfie.liveness_score IS 'pii:P1 liveness score reported by the client SDK';
COMMENT ON COLUMN att.punch_selfie.liveness_passed IS 'pii:P1 liveness check passed';
COMMENT ON COLUMN att.punch_selfie.retain_until IS 'pii:P0 purge date';
COMMENT ON COLUMN att.punch_selfie.purged_at IS 'pii:P0 when the photo was purged';
COMMENT ON COLUMN att.punch_selfie.created_at IS 'pii:P0 stored';

CREATE OR REPLACE FUNCTION att.tg_punch_selfie_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF sys.purge_bypass(OLD.tenant_id) THEN
      RETURN OLD;
    END IF;
    RAISE EXCEPTION 'att.punch_selfie rows are never deleted; the photo is purged' USING ERRCODE = '55000';
  END IF;
  IF (to_jsonb(NEW) - ARRAY['photo_enc','purged_at']) IS DISTINCT FROM (to_jsonb(OLD) - ARRAY['photo_enc','purged_at'])
     OR NEW.photo_enc IS NOT NULL AND NEW.photo_enc IS DISTINCT FROM OLD.photo_enc THEN
    RAISE EXCEPTION 'att.punch_selfie: only the purge may change a row' USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_punch_selfie_guard BEFORE UPDATE OR DELETE ON att.punch_selfie
  FOR EACH ROW EXECUTE FUNCTION att.tg_punch_selfie_guard();

-- ------------------------------------------------------------------------------------------ RLS, audit, grants
CALL sys.enable_tenant_rls('att.device_connector_state'::regclass);
CALL sys.enable_tenant_rls('att.device_ingest_batch'::regclass);
CALL sys.enable_tenant_rls('att.geofence'::regclass);
CALL sys.enable_tenant_rls('att.geofence_wifi'::regclass);
CALL sys.enable_tenant_rls('att.punch_capture'::regclass);
CALL sys.enable_tenant_rls('att.punch_selfie'::regclass);
CALL sys.attach_touch_trigger('att.geofence'::regclass);
-- configuration only: capture / selfie rows are not row-audited (the audit store would keep the sealed values);
-- the services record business actions without coordinates
CALL audit.attach_row_audit('att.geofence'::regclass);
CALL audit.attach_row_audit('att.geofence_wifi'::regclass);

GRANT SELECT, INSERT, UPDATE ON att.device_connector_state TO yhrm_app_att;
GRANT SELECT, INSERT ON att.device_ingest_batch TO yhrm_app_att;
GRANT SELECT, INSERT, UPDATE ON att.geofence TO yhrm_app_att;
GRANT SELECT, INSERT, DELETE ON att.geofence_wifi TO yhrm_app_att;
GRANT SELECT, INSERT ON att.punch_capture, att.punch_selfie TO yhrm_app_att;
GRANT UPDATE (review_status, reviewed_at, reviewed_by, review_note, geo_enc, ip_enc, purged_at)
  ON att.punch_capture TO yhrm_app_att;
GRANT UPDATE (photo_enc, purged_at) ON att.punch_selfie TO yhrm_app_att;
