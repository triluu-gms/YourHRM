-- core: workflow engine Phase 2 (BR-CORE-051/053/055/057/058/059, Dev2 core-p2).
--
-- 1. core.workflow_instance.start_context: what the owner module passed to start() besides the columns already kept
--    (condition values, requester picks, location, employee category). The approver chain is re-resolved from it when
--    the organisation changes (BR-CORE-058).
-- 2. core.workflow_task: parallel branches (branch_key exists; branch_step_no = the step inside the branch),
--    reminder schedule (next_reminder_at, reminder_count) for SLA reminders (BR-CORE-057).
-- 3. core.workflow_action_log: new trail action ACKNOWLEDGE (an FYI step was read, BR-CORE-053).
-- 4. core.approval_delegation.pending_applied_at: when the delegator's pending tasks were moved to the delegate
--    (include_pending, BR-CORE-055); the scheduled job applies delegations that start later.
-- 5. core.workflow_action_link: signed one-time action links sent by e-mail / Zalo (BR-CORE-059). Only the SHA-256 of
--    the link secret is stored; a link is used once, expires after at most 72 hours and is bound to its recipient.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- 1 ------------------------------------------------------------------------------------------------------------------
ALTER TABLE core.workflow_instance ADD COLUMN start_context jsonb;
COMMENT ON COLUMN core.workflow_instance.start_context IS
  'pii:P2 start() inputs kept for approver re-resolution (conditionValues, pickedApprovers, locationId, employeeCategoryId)';

-- 2 ------------------------------------------------------------------------------------------------------------------
ALTER TABLE core.workflow_task ADD COLUMN branch_step_no int;
COMMENT ON COLUMN core.workflow_task.branch_step_no IS 'pii:P0 step number inside the parallel branch branch_key (1..n)';
ALTER TABLE core.workflow_task ADD COLUMN next_reminder_at timestamptz;
COMMENT ON COLUMN core.workflow_task.next_reminder_at IS 'pii:P0 next SLA reminder (working-time threshold), NULL = none left';
ALTER TABLE core.workflow_task ADD COLUMN reminder_count smallint NOT NULL DEFAULT 0;
COMMENT ON COLUMN core.workflow_task.reminder_count IS 'pii:P0 SLA reminders already sent for this task';
ALTER TABLE core.workflow_task ADD CONSTRAINT workflow_task_branch_ck
  CHECK ((branch_key IS NULL) = (branch_step_no IS NULL)) NOT VALID;
ALTER TABLE core.workflow_task VALIDATE CONSTRAINT workflow_task_branch_ck;

-- the SLA job: open tasks with a reminder due
CREATE INDEX workflow_task_reminder_ix ON core.workflow_task (tenant_id, next_reminder_at)
  WHERE status = 'PENDING' AND next_reminder_at IS NOT NULL;

-- 3 ------------------------------------------------------------------------------------------------------------------
ALTER TABLE core.workflow_action_log DROP CONSTRAINT workflow_action_log_action_ck;
ALTER TABLE core.workflow_action_log ADD CONSTRAINT workflow_action_log_action_ck
  CHECK (action IN ('SUBMIT','APPROVE','REJECT','RETURN','REQUEST_INFO','PROVIDE_INFO',
                    'WITHDRAW','FORWARD','COMMENT','ATTACH','REASSIGN','DELEGATE',
                    'SKIP','ESCALATE','REMIND','AUTO_APPROVE','AUTO_REJECT','CANCEL',
                    'RERESOLVE','COMPLETE','ACKNOWLEDGE')) NOT VALID;
ALTER TABLE core.workflow_action_log VALIDATE CONSTRAINT workflow_action_log_action_ck;

-- 4 ------------------------------------------------------------------------------------------------------------------
ALTER TABLE core.approval_delegation ADD COLUMN pending_applied_at timestamptz;
COMMENT ON COLUMN core.approval_delegation.pending_applied_at IS
  'pii:P0 when the delegator''s pending tasks were moved to the delegate (include_pending)';

-- 5 ------------------------------------------------------------------------------------------------------------------
CREATE TABLE core.workflow_action_link (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  workflow_task_id   uuid NOT NULL,
  recipient_user_id  uuid NOT NULL,
  channel            text NOT NULL DEFAULT 'EMAIL_LINK',
  secret_sha256      bytea NOT NULL,
  expires_at         timestamptz NOT NULL,
  used_at            timestamptz,
  used_action        text,
  revoked_at         timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT workflow_action_link_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT workflow_action_link_task_fk FOREIGN KEY (tenant_id, workflow_task_id)
    REFERENCES core.workflow_task (tenant_id, id),
  CONSTRAINT workflow_action_link_user_fk FOREIGN KEY (tenant_id, recipient_user_id)
    REFERENCES core.user_account (tenant_id, id),
  CONSTRAINT workflow_action_link_channel_ck CHECK (channel IN ('EMAIL_LINK','ZALO_LINK','MOBILE')),
  CONSTRAINT workflow_action_link_action_ck CHECK (used_action IS NULL OR used_action IN ('APPROVE','REJECT')),
  CONSTRAINT workflow_action_link_used_ck CHECK ((used_at IS NULL) = (used_action IS NULL)),
  CONSTRAINT workflow_action_link_expiry_ck CHECK (expires_at > created_at AND expires_at <= created_at + interval '72 hours')
);
CREATE INDEX workflow_action_link_task_ix ON core.workflow_action_link (tenant_id, workflow_task_id);
COMMENT ON TABLE core.workflow_action_link IS
  '[P2] Signed one-time approval links (BR-CORE-059): token = tenant.id.secret.hmac; only sha256(secret) is stored';
COMMENT ON COLUMN core.workflow_action_link.secret_sha256 IS 'pii:P1 SHA-256 of the link secret (the secret is never stored)';
COMMENT ON COLUMN core.workflow_action_link.recipient_user_id IS 'pii:P1 the only user the link acts for';
COMMENT ON COLUMN core.workflow_action_link.channel IS 'pii:P0 EMAIL_LINK, ZALO_LINK or MOBILE';
COMMENT ON COLUMN core.workflow_action_link.used_action IS 'pii:P0 APPROVE or REJECT once used';
CALL sys.enable_tenant_rls('core.workflow_action_link');
CALL sys.attach_touch_trigger('core.workflow_action_link');
GRANT SELECT, INSERT, UPDATE ON core.workflow_action_link TO yhrm_app_core;
