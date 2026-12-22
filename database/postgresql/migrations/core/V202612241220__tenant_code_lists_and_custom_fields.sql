-- core (Dev3 core-p2): tenant-defined code lists (BR-CORE-083) and the custom field framework (BR-CORE-086).
--
-- 1. core.tenant_code_list: lists a tenant defines itself (code prefix T_, so a vendor list can never collide). Their
--    values are ordinary tenant rows of core.code_value, so every module reads them through the X-02 view
--    core.v_code_value_effective like vendor values. Global lists stay in core.code_list.
-- 2. core.code_value.list_code and core.custom_field_def.code_list_code referenced core.code_list only; they now accept
--    a vendor list or a list of the row's own tenant (trigger core.tg_code_list_ref). Vendor rows (sentinel tenant)
--    still need a vendor list.
-- 3. core.custom_field_def: edit permission, export / report exposure flags and the masking style.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE core.tenant_code_list (
  tenant_id    uuid NOT NULL,
  list_code    text NOT NULL,
  name_vi      text NOT NULL,
  name_en      text NOT NULL,
  description  text,
  is_active    boolean NOT NULL DEFAULT true,
  created_at   timestamptz NOT NULL DEFAULT now(),
  created_by   uuid,
  updated_at   timestamptz NOT NULL DEFAULT now(),
  updated_by   uuid,
  version      int NOT NULL DEFAULT 0,
  CONSTRAINT tenant_code_list_pk PRIMARY KEY (tenant_id, list_code),
  CONSTRAINT tenant_code_list_code_ck CHECK (list_code ~ '^T_[A-Z0-9_]{1,60}$')
);
COMMENT ON TABLE core.tenant_code_list IS 'BR-CORE-083: code lists defined by the tenant (values in core.code_value)';
COMMENT ON COLUMN core.tenant_code_list.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.tenant_code_list.list_code IS 'pii:P0 T_<CODE>';
COMMENT ON COLUMN core.tenant_code_list.name_vi IS 'pii:P0';
COMMENT ON COLUMN core.tenant_code_list.name_en IS 'pii:P0';
COMMENT ON COLUMN core.tenant_code_list.description IS 'pii:P0';
COMMENT ON COLUMN core.tenant_code_list.is_active IS 'pii:P0';
COMMENT ON COLUMN core.tenant_code_list.created_at IS 'pii:P0';
COMMENT ON COLUMN core.tenant_code_list.created_by IS 'pii:P1';
COMMENT ON COLUMN core.tenant_code_list.updated_at IS 'pii:P0';
COMMENT ON COLUMN core.tenant_code_list.updated_by IS 'pii:P1';
COMMENT ON COLUMN core.tenant_code_list.version IS 'pii:P0';

CALL sys.enable_tenant_rls('core.tenant_code_list');
CALL sys.attach_touch_trigger('core.tenant_code_list');
CALL audit.attach_row_audit('core.tenant_code_list');
GRANT SELECT, INSERT, UPDATE ON core.tenant_code_list TO yhrm_app_core;   -- no DELETE: deactivate instead

-- A code-list reference is a vendor list, or a list of the row's own tenant.
CREATE OR REPLACE FUNCTION core.tg_code_list_ref()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
  v_code text := to_jsonb(NEW) ->> CASE TG_TABLE_NAME WHEN 'code_value' THEN 'list_code' ELSE 'code_list_code' END;
BEGIN
  IF v_code IS NULL OR EXISTS (SELECT 1 FROM core.code_list WHERE list_code = v_code) THEN
    RETURN NEW;
  END IF;
  IF NEW.tenant_id <> sys.global_tenant_id() THEN
    BEGIN
      IF EXISTS (SELECT 1 FROM core.tenant_code_list WHERE tenant_id = NEW.tenant_id AND list_code = v_code) THEN
        RETURN NEW;
      END IF;
    EXCEPTION WHEN insufficient_privilege THEN
      NULL; -- roles without access to tenant lists (e.g. the platform release role) see vendor lists only
    END;
  END IF;
  RAISE EXCEPTION 'insert or update on table % violates code list reference: unknown list %', TG_TABLE_NAME, v_code
    USING ERRCODE = 'foreign_key_violation';
END $$;
REVOKE EXECUTE ON FUNCTION core.tg_code_list_ref() FROM PUBLIC;

ALTER TABLE core.code_value DROP CONSTRAINT IF EXISTS code_value_list_code_fkey;
CREATE TRIGGER code_value_list_ref BEFORE INSERT OR UPDATE OF list_code ON core.code_value
  FOR EACH ROW EXECUTE FUNCTION core.tg_code_list_ref();

ALTER TABLE core.custom_field_def DROP CONSTRAINT IF EXISTS custom_field_def_list_fk;
CREATE TRIGGER custom_field_def_list_ref BEFORE INSERT OR UPDATE OF code_list_code ON core.custom_field_def
  FOR EACH ROW EXECUTE FUNCTION core.tg_code_list_ref();

ALTER TABLE core.custom_field_def
  ADD COLUMN edit_permission_code text,
  ADD COLUMN is_exportable        boolean NOT NULL DEFAULT true,
  ADD COLUMN is_reportable        boolean NOT NULL DEFAULT false,
  ADD COLUMN mask_style           text NOT NULL DEFAULT 'FULL',
  ADD COLUMN help_vi              text,
  ADD COLUMN help_en              text;
ALTER TABLE core.custom_field_def
  ADD CONSTRAINT custom_field_def_edit_perm_fk FOREIGN KEY (edit_permission_code)
    REFERENCES core.permission (permission_code) NOT VALID,
  ADD CONSTRAINT custom_field_def_mask_ck CHECK (mask_style IN ('FULL','LAST4','NONE')) NOT VALID;
ALTER TABLE core.custom_field_def VALIDATE CONSTRAINT custom_field_def_edit_perm_fk;
ALTER TABLE core.custom_field_def VALIDATE CONSTRAINT custom_field_def_mask_ck;
COMMENT ON COLUMN core.custom_field_def.edit_permission_code IS 'pii:P0 field-level permission to change the value';
COMMENT ON COLUMN core.custom_field_def.is_exportable IS 'pii:P0 offered in import templates and exports';
COMMENT ON COLUMN core.custom_field_def.is_reportable IS 'pii:P0 published to the reporting store (never for P3)';
COMMENT ON COLUMN core.custom_field_def.mask_style IS
  'pii:P0 how a value is shown without the view permission: FULL (hidden) | LAST4 | NONE (P0/P1 only)';
COMMENT ON COLUMN core.custom_field_def.help_vi IS 'pii:P0';
COMMENT ON COLUMN core.custom_field_def.help_en IS 'pii:P0';
