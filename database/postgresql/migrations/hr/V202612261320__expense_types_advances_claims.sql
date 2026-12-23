-- hr: expenses and cash advances (People Phase 2, Dev4; BR-PPL-110..113, R2-02 §5 #21 / #6, Q5 closed).
--   * hr.expense_type            expense types: receipt / VAT e-invoice rules, PIT flag, reimbursement route       BR-PPL-110/112
--   * hr.expense_policy_limit    policy limits per item / day / trip / month, by legal entity, grade, trip scope  BR-PPL-110
--   * hr.expense_business_trip   projection of att.BusinessTripApproved (T&A owns trips; People only reads them)  BR-PPL-113
--   * hr.cash_advance            cash advance: request → approval → paid → settled / deduction requested         BR-PPL-111/112
--   * hr.expense_claim           expense claim, settlement against an advance, balance to / from the employee     BR-PPL-111
--   * hr.expense_line            claim lines with the VAT e-invoice data, limit check and reimbursement route     BR-PPL-110/112
--   * hr.expense_export_batch    finance export files of approved FINANCE_EXPORT lines                            BR-PPL-112
-- Salary advances and loans are Payroll's (BR-PAY-090); this is the business cash advance (GAP-037).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ------------------------------------------------------------------------------------------------ expense type
CREATE TABLE hr.expense_type (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL DEFAULT sys.uuid_v7(),
  code                   text NOT NULL,
  name                   text NOT NULL,
  category               text NOT NULL DEFAULT 'OTHER',     -- TRAVEL | ACCOMMODATION | PER_DIEM | MEAL | TRANSPORT | TRAINING | OTHER
  receipt_required       boolean NOT NULL DEFAULT true,
  vat_invoice_required   boolean NOT NULL DEFAULT false,    -- e-invoice no. / seller tax code / date required
  is_taxable             boolean NOT NULL DEFAULT false,    -- PIT flag of the reimbursement paid through payroll
  reimbursement_route    text NOT NULL DEFAULT 'FINANCE_EXPORT', -- PAYROLL | FINANCE_EXPORT (per tenant per type, Q5)
  pay_component_code     text,                              -- soft pay.salary_component code (route PAYROLL)
  gl_account_code        text,                              -- finance export
  business_trip_required boolean NOT NULL DEFAULT false,
  is_active              boolean NOT NULL DEFAULT true,
  created_at             timestamptz NOT NULL DEFAULT now(),
  created_by             uuid,
  updated_at             timestamptz NOT NULL DEFAULT now(),
  updated_by             uuid,
  version                int NOT NULL DEFAULT 0,
  CONSTRAINT expense_type_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT expense_type_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT expense_type_route_ck CHECK (reimbursement_route IN ('PAYROLL','FINANCE_EXPORT')),
  CONSTRAINT expense_type_component_ck CHECK (reimbursement_route <> 'PAYROLL' OR pay_component_code IS NOT NULL)
);
COMMENT ON TABLE hr.expense_type IS 'Expense type (BR-PPL-110) and its reimbursement route (BR-PPL-112).';
COMMENT ON COLUMN hr.expense_type.code IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.name IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.category IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.receipt_required IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.vat_invoice_required IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.is_taxable IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.reimbursement_route IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.pay_component_code IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.gl_account_code IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.business_trip_required IS 'pii:P0';
COMMENT ON COLUMN hr.expense_type.is_active IS 'pii:P0';

-- ------------------------------------------------------------------------------------------------ policy limit
CREATE TABLE hr.expense_policy_limit (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL DEFAULT sys.uuid_v7(),
  expense_type_id        uuid NOT NULL,
  legal_entity_id        uuid,                              -- -> core.legal_entity (soft); NULL = every LE
  grade_id               uuid,                              -- -> core.grade (soft); NULL = every grade
  trip_scope             text NOT NULL DEFAULT 'ANY',       -- ANY | DOMESTIC | OVERSEAS
  basis                  text NOT NULL,                     -- PER_ITEM | PER_DAY | PER_TRIP | PER_MONTH
  limit_amount           sys.money_amount NOT NULL,
  currency_code          sys.currency_code NOT NULL DEFAULT 'VND',
  enforcement            text NOT NULL DEFAULT 'WARN',      -- WARN (reason required) | BLOCK
  valid_from             date NOT NULL,
  valid_to               date,                              -- EXCLUSIVE
  created_at             timestamptz NOT NULL DEFAULT now(),
  created_by             uuid,
  updated_at             timestamptz NOT NULL DEFAULT now(),
  updated_by             uuid,
  version                int NOT NULL DEFAULT 0,
  CONSTRAINT expense_policy_limit_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT expense_policy_limit_type_fk FOREIGN KEY (tenant_id, expense_type_id) REFERENCES hr.expense_type (tenant_id, id),
  CONSTRAINT expense_policy_limit_scope_ck CHECK (trip_scope IN ('ANY','DOMESTIC','OVERSEAS')),
  CONSTRAINT expense_policy_limit_basis_ck CHECK (basis IN ('PER_ITEM','PER_DAY','PER_TRIP','PER_MONTH')),
  CONSTRAINT expense_policy_limit_enforcement_ck CHECK (enforcement IN ('WARN','BLOCK')),
  CONSTRAINT expense_policy_limit_amount_ck CHECK (limit_amount > 0),
  CONSTRAINT expense_policy_limit_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from)
);
CREATE INDEX expense_policy_limit_type_ix ON hr.expense_policy_limit (tenant_id, expense_type_id);
COMMENT ON TABLE hr.expense_policy_limit IS
  'Expense policy limit (BR-PPL-110); the most specific limit (legal entity, grade, trip scope) valid on the expense date applies.';
COMMENT ON COLUMN hr.expense_policy_limit.trip_scope IS 'pii:P0';
COMMENT ON COLUMN hr.expense_policy_limit.basis IS 'pii:P0';
COMMENT ON COLUMN hr.expense_policy_limit.limit_amount IS 'pii:P0';
COMMENT ON COLUMN hr.expense_policy_limit.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.expense_policy_limit.enforcement IS 'pii:P0';
COMMENT ON COLUMN hr.expense_policy_limit.valid_from IS 'pii:P0';
COMMENT ON COLUMN hr.expense_policy_limit.valid_to IS 'pii:P0 exclusive';

-- ------------------------------------------------------------------------------------------------ trip projection
CREATE TABLE hr.expense_business_trip (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL,                     -- = att.business_trip.id (soft)
  employment_id          uuid NOT NULL,
  legal_entity_id        uuid,
  start_date             date NOT NULL,
  end_date               date NOT NULL,                     -- INCLUSIVE
  start_part             text NOT NULL DEFAULT 'FULL',      -- FULL | AM | PM
  end_part               text NOT NULL DEFAULT 'FULL',
  destination            text,
  is_overseas            boolean NOT NULL DEFAULT false,
  country_code           text,
  cost_centre_id         uuid,                              -- -> core.cost_centre (soft)
  status                 text NOT NULL DEFAULT 'APPROVED',  -- APPROVED | CANCELLED
  source_event_id        uuid,
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT expense_business_trip_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT expense_business_trip_dates_ck CHECK (end_date >= start_date),
  CONSTRAINT expense_business_trip_parts_ck CHECK (start_part IN ('FULL','AM','PM') AND end_part IN ('FULL','AM','PM')),
  CONSTRAINT expense_business_trip_status_ck CHECK (status IN ('APPROVED','CANCELLED'))
);
CREATE INDEX expense_business_trip_employment_ix ON hr.expense_business_trip (tenant_id, employment_id, start_date);
COMMENT ON TABLE hr.expense_business_trip IS
  'Projection of att.BusinessTripApproved (IN-16, ATT-P-08) for business-trip expense claims (BR-PPL-113); T&A owns trips.';
COMMENT ON COLUMN hr.expense_business_trip.start_date IS 'pii:P1';
COMMENT ON COLUMN hr.expense_business_trip.end_date IS 'pii:P1 inclusive';
COMMENT ON COLUMN hr.expense_business_trip.start_part IS 'pii:P1';
COMMENT ON COLUMN hr.expense_business_trip.end_part IS 'pii:P1';
COMMENT ON COLUMN hr.expense_business_trip.destination IS 'pii:P1';
COMMENT ON COLUMN hr.expense_business_trip.is_overseas IS 'pii:P1';
COMMENT ON COLUMN hr.expense_business_trip.country_code IS 'pii:P1';
COMMENT ON COLUMN hr.expense_business_trip.status IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ cash advance
CREATE TABLE hr.cash_advance (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL DEFAULT sys.uuid_v7(),
  advance_no             text NOT NULL,
  person_id              uuid NOT NULL,
  employment_id          uuid NOT NULL,
  legal_entity_id        uuid NOT NULL,                     -- -> core.legal_entity (soft)
  business_trip_id       uuid,
  purpose                text NOT NULL,
  amount                 sys.money_amount NOT NULL,
  currency_code          sys.currency_code NOT NULL DEFAULT 'VND',
  needed_date            date,
  settle_by_date         date NOT NULL,                     -- expected settlement date; overdue after it
  deduction_consent      boolean NOT NULL DEFAULT false,    -- employee consents to a payroll deduction when overdue
  deduction_consent_at   timestamptz,
  deduction_consent_ref  text,                              -- consent evidence reference (saas consent registry later)
  status                 text NOT NULL DEFAULT 'DRAFT',
  workflow_instance_id   uuid,
  submitted_at           timestamptz,
  decided_at             timestamptz,
  paid_date              date,
  paid_reference         text,
  settled_amount         sys.money_amount NOT NULL DEFAULT 0, -- offset by approved expense claims
  returned_amount        sys.money_amount NOT NULL DEFAULT 0, -- cash returned by the employee
  deduction_amount       sys.money_amount,                  -- sent to payroll (people.AdvanceDeductionRequested)
  deduction_requested_at timestamptz,
  deduction_reason       text,                              -- OVERDUE | TERMINATION
  note                   text,
  created_at             timestamptz NOT NULL DEFAULT now(),
  created_by             uuid,
  updated_at             timestamptz NOT NULL DEFAULT now(),
  updated_by             uuid,
  version                int NOT NULL DEFAULT 0,
  CONSTRAINT cash_advance_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT cash_advance_no_uq UNIQUE (tenant_id, advance_no),
  CONSTRAINT cash_advance_employment_fk FOREIGN KEY (tenant_id, person_id, employment_id)
    REFERENCES hr.employment (tenant_id, person_id, id),
  CONSTRAINT cash_advance_trip_fk FOREIGN KEY (tenant_id, business_trip_id) REFERENCES hr.expense_business_trip (tenant_id, id),
  CONSTRAINT cash_advance_status_ck CHECK (status IN ('DRAFT','SUBMITTED','APPROVED','REJECTED','PAID','SETTLED',
                                                      'DEDUCTION_REQUESTED','CANCELLED')),
  CONSTRAINT cash_advance_amount_ck CHECK (amount > 0 AND settled_amount >= 0 AND returned_amount >= 0
    AND (deduction_amount IS NULL OR deduction_amount > 0)),
  CONSTRAINT cash_advance_paid_ck CHECK (status NOT IN ('PAID','SETTLED','DEDUCTION_REQUESTED') OR paid_date IS NOT NULL),
  CONSTRAINT cash_advance_consent_ck CHECK (NOT deduction_consent OR deduction_consent_at IS NOT NULL),
  CONSTRAINT cash_advance_deduction_ck CHECK (status <> 'DEDUCTION_REQUESTED'
    OR (deduction_amount IS NOT NULL AND deduction_consent)),
  CONSTRAINT cash_advance_reason_ck CHECK (deduction_reason IS NULL OR deduction_reason IN ('OVERDUE','TERMINATION'))
);
CREATE INDEX cash_advance_employment_ix ON hr.cash_advance (tenant_id, employment_id, status);
COMMENT ON TABLE hr.cash_advance IS
  'Business cash advance (BR-PPL-111): approval, payment, settlement by expense claims, overdue deduction (BR-PPL-112).';
COMMENT ON COLUMN hr.cash_advance.advance_no IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.purpose IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.amount IS 'pii:P2';
COMMENT ON COLUMN hr.cash_advance.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.cash_advance.needed_date IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.settle_by_date IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.deduction_consent IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.deduction_consent_at IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.deduction_consent_ref IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.status IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.submitted_at IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.decided_at IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.paid_date IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.paid_reference IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.settled_amount IS 'pii:P2';
COMMENT ON COLUMN hr.cash_advance.returned_amount IS 'pii:P2';
COMMENT ON COLUMN hr.cash_advance.deduction_amount IS 'pii:P2';
COMMENT ON COLUMN hr.cash_advance.deduction_requested_at IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.deduction_reason IS 'pii:P1';
COMMENT ON COLUMN hr.cash_advance.note IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ export batch
CREATE TABLE hr.expense_export_batch (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL DEFAULT sys.uuid_v7(),
  batch_no               text NOT NULL,
  legal_entity_id        uuid,                              -- -> core.legal_entity (soft); NULL = every LE
  line_count             int NOT NULL,
  total_amount           sys.money_amount NOT NULL,
  currency_code          sys.currency_code NOT NULL DEFAULT 'VND',
  exported_at            timestamptz NOT NULL DEFAULT now(),
  exported_by            uuid,
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT expense_export_batch_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT expense_export_batch_no_uq UNIQUE (tenant_id, batch_no),
  CONSTRAINT expense_export_batch_count_ck CHECK (line_count > 0)
);
COMMENT ON TABLE hr.expense_export_batch IS 'Finance export file of approved FINANCE_EXPORT expense lines (BR-PPL-112).';
COMMENT ON COLUMN hr.expense_export_batch.batch_no IS 'pii:P0';
COMMENT ON COLUMN hr.expense_export_batch.line_count IS 'pii:P0';
COMMENT ON COLUMN hr.expense_export_batch.total_amount IS 'pii:P1';
COMMENT ON COLUMN hr.expense_export_batch.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.expense_export_batch.exported_at IS 'pii:P0';
COMMENT ON COLUMN hr.expense_export_batch.exported_by IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ claim
CREATE TABLE hr.expense_claim (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL DEFAULT sys.uuid_v7(),
  claim_no               text NOT NULL,
  person_id              uuid NOT NULL,
  employment_id          uuid NOT NULL,
  legal_entity_id        uuid NOT NULL,                     -- -> core.legal_entity (soft)
  title                  text NOT NULL,
  business_trip_id       uuid,
  cash_advance_id        uuid,
  cost_centre_id         uuid,                              -- -> core.cost_centre (soft)
  currency_code          sys.currency_code NOT NULL DEFAULT 'VND',
  total_amount           sys.money_amount NOT NULL DEFAULT 0,
  advance_offset_amount  sys.money_amount NOT NULL DEFAULT 0, -- part of the advance settled by this claim
  payable_amount         sys.money_amount NOT NULL DEFAULT 0, -- owed to the employee after the advance
  receivable_amount      sys.money_amount NOT NULL DEFAULT 0, -- owed by the employee (advance not spent)
  status                 text NOT NULL DEFAULT 'DRAFT',
  workflow_instance_id   uuid,
  submitted_at           timestamptz,
  decided_at             timestamptz,
  note                   text,
  created_at             timestamptz NOT NULL DEFAULT now(),
  created_by             uuid,
  updated_at             timestamptz NOT NULL DEFAULT now(),
  updated_by             uuid,
  version                int NOT NULL DEFAULT 0,
  CONSTRAINT expense_claim_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT expense_claim_no_uq UNIQUE (tenant_id, claim_no),
  CONSTRAINT expense_claim_employment_fk FOREIGN KEY (tenant_id, person_id, employment_id)
    REFERENCES hr.employment (tenant_id, person_id, id),
  CONSTRAINT expense_claim_trip_fk FOREIGN KEY (tenant_id, business_trip_id) REFERENCES hr.expense_business_trip (tenant_id, id),
  CONSTRAINT expense_claim_advance_fk FOREIGN KEY (tenant_id, cash_advance_id) REFERENCES hr.cash_advance (tenant_id, id),
  CONSTRAINT expense_claim_status_ck CHECK (status IN ('DRAFT','SUBMITTED','APPROVED','REJECTED','CANCELLED')),
  CONSTRAINT expense_claim_amount_ck CHECK (total_amount >= 0 AND advance_offset_amount >= 0 AND payable_amount >= 0
    AND receivable_amount >= 0)
);
CREATE INDEX expense_claim_employment_ix ON hr.expense_claim (tenant_id, employment_id, status);
CREATE UNIQUE INDEX expense_claim_advance_live_ux ON hr.expense_claim (tenant_id, cash_advance_id)
  WHERE cash_advance_id IS NOT NULL AND status IN ('DRAFT','SUBMITTED','APPROVED');
COMMENT ON TABLE hr.expense_claim IS
  'Expense claim (BR-PPL-111): settles at most one cash advance; balance payable to / receivable from the employee.';
COMMENT ON COLUMN hr.expense_claim.claim_no IS 'pii:P1';
COMMENT ON COLUMN hr.expense_claim.title IS 'pii:P1';
COMMENT ON COLUMN hr.expense_claim.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.expense_claim.total_amount IS 'pii:P2';
COMMENT ON COLUMN hr.expense_claim.advance_offset_amount IS 'pii:P2';
COMMENT ON COLUMN hr.expense_claim.payable_amount IS 'pii:P2';
COMMENT ON COLUMN hr.expense_claim.receivable_amount IS 'pii:P2';
COMMENT ON COLUMN hr.expense_claim.status IS 'pii:P1';
COMMENT ON COLUMN hr.expense_claim.submitted_at IS 'pii:P1';
COMMENT ON COLUMN hr.expense_claim.decided_at IS 'pii:P1';
COMMENT ON COLUMN hr.expense_claim.note IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ line
CREATE TABLE hr.expense_line (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL DEFAULT sys.uuid_v7(),
  claim_id               uuid NOT NULL,
  line_no                int NOT NULL,
  expense_type_id        uuid NOT NULL,
  expense_date           date NOT NULL,
  description            text,
  quantity               sys.quantity NOT NULL DEFAULT 1,   -- days / nights for PER_DAY limits
  amount                 sys.money_amount NOT NULL,         -- incl. VAT, claim currency
  vat_amount             sys.money_amount,
  invoice_no             text,                              -- VAT e-invoice number
  invoice_series         text,                              -- ký hiệu hóa đơn
  invoice_date           date,
  seller_tax_code        text,                              -- MST of the seller (an enterprise, not a person)
  seller_name            text,
  receipt_document_id    uuid,                              -- -> core.document (soft)
  limit_amount           sys.money_amount,                  -- the applicable limit when checked
  over_limit             boolean NOT NULL DEFAULT false,
  over_limit_reason      text,
  route                  text NOT NULL,                     -- copied from the type on submit: PAYROLL | FINANCE_EXPORT
  is_taxable             boolean NOT NULL DEFAULT false,
  pay_component_code     text,
  offset_amount          sys.money_amount NOT NULL DEFAULT 0, -- part settled against the advance
  reimbursement_status   text NOT NULL DEFAULT 'PENDING',   -- PENDING | SENT_TO_PAYROLL | EXPORTED | OFFSET | NONE
  export_batch_id        uuid,
  created_at             timestamptz NOT NULL DEFAULT now(),
  created_by             uuid,
  updated_at             timestamptz NOT NULL DEFAULT now(),
  updated_by             uuid,
  CONSTRAINT expense_line_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT expense_line_no_uq UNIQUE (tenant_id, claim_id, line_no),
  CONSTRAINT expense_line_claim_fk FOREIGN KEY (tenant_id, claim_id) REFERENCES hr.expense_claim (tenant_id, id),
  CONSTRAINT expense_line_type_fk FOREIGN KEY (tenant_id, expense_type_id) REFERENCES hr.expense_type (tenant_id, id),
  CONSTRAINT expense_line_batch_fk FOREIGN KEY (tenant_id, export_batch_id) REFERENCES hr.expense_export_batch (tenant_id, id),
  CONSTRAINT expense_line_amount_ck CHECK (amount > 0 AND quantity > 0 AND (vat_amount IS NULL OR
    (vat_amount >= 0 AND vat_amount <= amount)) AND offset_amount >= 0 AND offset_amount <= amount),
  CONSTRAINT expense_line_route_ck CHECK (route IN ('PAYROLL','FINANCE_EXPORT')),
  CONSTRAINT expense_line_status_ck CHECK (reimbursement_status IN ('PENDING','SENT_TO_PAYROLL','EXPORTED','OFFSET','NONE')),
  CONSTRAINT expense_line_reason_ck CHECK (NOT over_limit OR over_limit_reason IS NOT NULL),
  CONSTRAINT expense_line_tax_code_ck CHECK (seller_tax_code IS NULL OR seller_tax_code ~ '^[0-9]{10}(-[0-9]{3})?$')
);
CREATE INDEX expense_line_claim_ix ON hr.expense_line (tenant_id, claim_id);
CREATE INDEX expense_line_export_ix ON hr.expense_line (tenant_id, route, reimbursement_status);
COMMENT ON TABLE hr.expense_line IS 'Expense claim line with the VAT e-invoice data and the policy check (BR-PPL-110).';
COMMENT ON COLUMN hr.expense_line.line_no IS 'pii:P0';
COMMENT ON COLUMN hr.expense_line.expense_date IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.description IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.quantity IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.amount IS 'pii:P2';
COMMENT ON COLUMN hr.expense_line.vat_amount IS 'pii:P2';
COMMENT ON COLUMN hr.expense_line.invoice_no IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.invoice_series IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.invoice_date IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.seller_tax_code IS 'pii:P0 enterprise tax code';
COMMENT ON COLUMN hr.expense_line.seller_name IS 'pii:P0';
COMMENT ON COLUMN hr.expense_line.limit_amount IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.over_limit IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.over_limit_reason IS 'pii:P1';
COMMENT ON COLUMN hr.expense_line.route IS 'pii:P0';
COMMENT ON COLUMN hr.expense_line.is_taxable IS 'pii:P0';
COMMENT ON COLUMN hr.expense_line.pay_component_code IS 'pii:P0';
COMMENT ON COLUMN hr.expense_line.offset_amount IS 'pii:P2';
COMMENT ON COLUMN hr.expense_line.reimbursement_status IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ RLS + grants
CALL sys.enable_tenant_rls('hr.expense_type');
CALL sys.enable_tenant_rls('hr.expense_policy_limit');
CALL sys.enable_tenant_rls('hr.expense_business_trip');
CALL sys.enable_tenant_rls('hr.cash_advance');
CALL sys.enable_tenant_rls('hr.expense_export_batch');
CALL sys.enable_tenant_rls('hr.expense_claim');
CALL sys.enable_tenant_rls('hr.expense_line');
CALL sys.attach_touch_trigger('hr.expense_type');
CALL sys.attach_touch_trigger('hr.expense_policy_limit');
CALL sys.attach_touch_trigger('hr.expense_business_trip');
CALL sys.attach_touch_trigger('hr.cash_advance');
CALL sys.attach_touch_trigger('hr.expense_export_batch');
CALL sys.attach_touch_trigger('hr.expense_claim');
CALL sys.attach_touch_trigger('hr.expense_line');
GRANT SELECT, INSERT, UPDATE ON hr.expense_type, hr.expense_policy_limit, hr.expense_business_trip, hr.cash_advance,
  hr.expense_export_batch, hr.expense_claim, hr.expense_line TO yhrm_app_hr;
GRANT DELETE ON hr.expense_line, hr.expense_policy_limit TO yhrm_app_hr;
