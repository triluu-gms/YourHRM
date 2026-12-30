-- att (P2C Dev3): validates the CHECK widened NOT VALID by V202702011200 (SHARE UPDATE EXCLUSIVE lock only).
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE att.device VALIDATE CONSTRAINT device_adapter_ck;
