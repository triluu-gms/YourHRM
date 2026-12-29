-- core: custom-rule data scope of a role assignment (BR-CORE-032, P2C Dev1, decision CORE-P2C-03).
--
-- scope_type CUSTOM_RULE: the assignment reaches the employments whose employee category and / or grade (range of
-- one grade structure, by rank) match scope_rule on the evaluation date; People resolves the match
-- (EmploymentAttributeMatcher SPI). Grant requests of privileged roles (BR-CORE-036) carry the same rule.
-- scope_rule: {"employeeCategoryCodes":[..],"gradeStructureId":"<uuid>|null","gradeMinRank":n|null,"gradeMaxRank":n|null}
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE core.role_assignment ADD COLUMN scope_rule jsonb;
COMMENT ON COLUMN core.role_assignment.scope_rule IS
  'pii:P0 BR-CORE-032 custom rule of a CUSTOM_RULE scope (employee categories, grade range); NULL otherwise';
ALTER TABLE core.role_assignment DROP CONSTRAINT role_assignment_scope_ck;
ALTER TABLE core.role_assignment ADD CONSTRAINT role_assignment_scope_ck
  CHECK (scope_type IN ('TENANT','LEGAL_ENTITY','LOCATION','ORG_UNIT','SELF','DIRECT_REPORTS','ALL_REPORTS',
                        'CUSTOM_RULE')) NOT VALID;
ALTER TABLE core.role_assignment VALIDATE CONSTRAINT role_assignment_scope_ck;
ALTER TABLE core.role_assignment ADD CONSTRAINT role_assignment_scope_rule_ck
  CHECK ((scope_type = 'CUSTOM_RULE') = (scope_rule IS NOT NULL)) NOT VALID;
ALTER TABLE core.role_assignment VALIDATE CONSTRAINT role_assignment_scope_rule_ck;

ALTER TABLE core.role_grant_request ADD COLUMN scope_rule jsonb;
COMMENT ON COLUMN core.role_grant_request.scope_rule IS 'pii:P0 BR-CORE-032 custom rule of a CUSTOM_RULE scope';
ALTER TABLE core.role_grant_request DROP CONSTRAINT role_grant_request_scope_ck;
ALTER TABLE core.role_grant_request ADD CONSTRAINT role_grant_request_scope_ck
  CHECK (scope_type IN ('TENANT','LEGAL_ENTITY','LOCATION','ORG_UNIT','SELF','DIRECT_REPORTS','ALL_REPORTS',
                        'CUSTOM_RULE')) NOT VALID;
ALTER TABLE core.role_grant_request VALIDATE CONSTRAINT role_grant_request_scope_ck;
ALTER TABLE core.role_grant_request ADD CONSTRAINT role_grant_request_scope_rule_ck
  CHECK ((scope_type = 'CUSTOM_RULE') = (scope_rule IS NOT NULL)) NOT VALID;
ALTER TABLE core.role_grant_request VALIDATE CONSTRAINT role_grant_request_scope_rule_ck;
