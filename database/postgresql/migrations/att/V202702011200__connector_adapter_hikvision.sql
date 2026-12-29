-- att (P2C Dev3, BR-ATT-021): a second vendor adapter through the same connector port: Hikvision ISAPI JSON events.
-- The CHECK is widened NOT VALID here and validated by V202702011201 in a transaction of its own.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE att.device DROP CONSTRAINT IF EXISTS device_adapter_ck;
ALTER TABLE att.device ADD CONSTRAINT device_adapter_ck
  CHECK ((connector_type = 'FILE_IMPORT' AND adapter_code IS NULL)
      OR (connector_type <> 'FILE_IMPORT'
          AND adapter_code IN ('ZKTECO_ADMS','GENERIC_JSON','FAKE','HIKVISION_ISAPI'))) NOT VALID;
COMMENT ON COLUMN att.device.adapter_code IS
  'pii:P0 vendor protocol of an online device: ZKTECO_ADMS | HIKVISION_ISAPI | GENERIC_JSON | FAKE (BR-ATT-021)';
