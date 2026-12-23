-- att: validates the CHECK constraints widened NOT VALID by V202701031100 (T&A P2 Dev2, online time capture), in a
-- transaction of their own so that the validation takes only a SHARE UPDATE EXCLUSIVE lock (reads and writes go on).
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE att.device VALIDATE CONSTRAINT device_connector_ck;
ALTER TABLE att.device VALIDATE CONSTRAINT device_adapter_ck;
ALTER TABLE att.raw_punch VALIDATE CONSTRAINT raw_punch_source_ck;
ALTER TABLE att.raw_punch VALIDATE CONSTRAINT raw_punch_validation_ck;
ALTER TABLE att.raw_punch VALIDATE CONSTRAINT raw_punch_online_ck;
