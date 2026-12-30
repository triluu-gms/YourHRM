-- core: Tenant Owner self-approval in the workflow engine (decisions CORE-P2-01/02, Dev2 core-p2).
--
-- 1. core.process_type.allows_self_approval: a module registers its process type with self-approval on
--    (ProcessTypeDefinition.allowSelfApproval). When a step then resolves to the requester among its approvers, the
--    engine approves that step at once as the requester instead of excluding them. Off for every existing type, so the
--    Phase-1 rule "a requester never approves their own request" is unchanged.
-- 2. core.workflow_action_log: new trail action SELF_APPROVE (also written to audit.audit_event).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE core.process_type ADD COLUMN allows_self_approval boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN core.process_type.allows_self_approval IS
  'pii:P0 A requester who is among the resolved approvers of a step approves it at once (SELF_APPROVE); CORE-P2-01/02';

ALTER TABLE core.workflow_action_log DROP CONSTRAINT workflow_action_log_action_ck;
ALTER TABLE core.workflow_action_log ADD CONSTRAINT workflow_action_log_action_ck
  CHECK (action IN ('SUBMIT','APPROVE','REJECT','RETURN','REQUEST_INFO','PROVIDE_INFO',
                    'WITHDRAW','FORWARD','COMMENT','ATTACH','REASSIGN','DELEGATE',
                    'SKIP','ESCALATE','REMIND','AUTO_APPROVE','AUTO_REJECT','CANCEL',
                    'RERESOLVE','COMPLETE','ACKNOWLEDGE','SELF_APPROVE')) NOT VALID;
ALTER TABLE core.workflow_action_log VALIDATE CONSTRAINT workflow_action_log_action_ck;
