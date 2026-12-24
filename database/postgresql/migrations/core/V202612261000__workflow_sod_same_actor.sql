-- core: SoD SAME_ACTOR in the workflow engine (BR-CORE-037, decision CORE-P2-16 / D-core-14, Dev A).
--
-- 1. core.process_type.approval_permission: the permission code an approval step of the type exercises, declared by
--    the owner module (ProcessTypeDefinition.approvalPermission); a step of a definition may override it
--    (StepTemplate.permission, in workflow_definition_version.steps). NULL = no SoD check (every existing type).
-- 2. core.workflow_task.permission_code: the permission the task's step exercised (snapshot at assignment). When a
--    step opens, the engine keeps out the approvers who acted on an earlier step of the instance with a permission
--    that an ACTIVE SAME_ACTOR rule (BLOCK) bars from being combined with the step's permission.
-- 3. core.workflow_action_log: new trail action SOD_EXCLUDE (approvers kept out of a step, with the rule codes).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE core.process_type ADD COLUMN approval_permission text;
ALTER TABLE core.process_type ADD CONSTRAINT process_type_approval_permission_ck
  CHECK (approval_permission IS NULL OR approval_permission ~ '^[a-z]+(\.[a-z0-9_]+)+$');
COMMENT ON COLUMN core.process_type.approval_permission IS
  'pii:P0 Permission code exercised by the approval steps of the type (SoD SAME_ACTOR, CORE-P2-16); NULL = no check';

ALTER TABLE core.workflow_task ADD COLUMN permission_code text;
COMMENT ON COLUMN core.workflow_task.permission_code IS
  'pii:P0 Permission the step of this task exercises (step override, else the process type''s); SoD SAME_ACTOR';

ALTER TABLE core.workflow_action_log DROP CONSTRAINT workflow_action_log_action_ck;
ALTER TABLE core.workflow_action_log ADD CONSTRAINT workflow_action_log_action_ck
  CHECK (action IN ('SUBMIT','APPROVE','REJECT','RETURN','REQUEST_INFO','PROVIDE_INFO',
                    'WITHDRAW','FORWARD','COMMENT','ATTACH','REASSIGN','DELEGATE',
                    'SKIP','ESCALATE','REMIND','AUTO_APPROVE','AUTO_REJECT','CANCEL',
                    'RERESOLVE','COMPLETE','ACKNOWLEDGE','SELF_APPROVE','SOD_EXCLUDE')) NOT VALID;
ALTER TABLE core.workflow_action_log VALIDATE CONSTRAINT workflow_action_log_action_ck;
