-- pay: variable inputs pushed through the API by SaaS API clients (BR-PAY-029 Phase 2, Dev1).
--
--   * pay.input_api_request  one row per client batch key (idempotency): the pay period, the SHA-256 of the
--                            canonical request and the input batch (source API) it created. The same key with the same
--                            content answers the first batch again; with other content it is refused. The batch is
--                            rolled back like any other batch until an approved run consumed it.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.input_api_request (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  client_key       text NOT NULL,                                -- the client's batchId
  pay_period_id    uuid NOT NULL,
  request_sha256   text NOT NULL,
  input_batch_id   uuid,                                         -- set in the same transaction
  row_count        int NOT NULL DEFAULT 0,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  CONSTRAINT input_api_request_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT input_api_request_key_uq UNIQUE (tenant_id, client_key),
  CONSTRAINT input_api_request_period_fk FOREIGN KEY (tenant_id, pay_period_id)
    REFERENCES pay.pay_period (tenant_id, id),
  CONSTRAINT input_api_request_batch_fk FOREIGN KEY (tenant_id, input_batch_id)
    REFERENCES pay.input_batch (tenant_id, id),
  CONSTRAINT input_api_request_key_ck CHECK (length(client_key) BETWEEN 1 AND 128),
  CONSTRAINT input_api_request_sha_ck CHECK (request_sha256 ~ '^[0-9a-f]{64}$')
);
CREATE INDEX input_api_request_batch_ix ON pay.input_api_request (tenant_id, input_batch_id);
COMMENT ON TABLE pay.input_api_request IS
  'Idempotency of variable-input batches pushed through the API (BR-PAY-029 P2): client key -> input batch';
COMMENT ON COLUMN pay.input_api_request.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.input_api_request.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.input_api_request.client_key IS 'pii:P0 the API client''s batch key (idempotency key)';
COMMENT ON COLUMN pay.input_api_request.pay_period_id IS 'pii:P0 pay period of the batch';
COMMENT ON COLUMN pay.input_api_request.request_sha256 IS 'pii:P0 SHA-256 of the canonical request content';
COMMENT ON COLUMN pay.input_api_request.input_batch_id IS 'pii:P0 the input batch (source API) created';
COMMENT ON COLUMN pay.input_api_request.row_count IS 'pii:P0 rows in the request';
COMMENT ON COLUMN pay.input_api_request.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.input_api_request.created_by IS 'pii:P1 user account / API client';

CALL sys.enable_tenant_rls('pay.input_api_request'::regclass);
CALL audit.attach_row_audit('pay.input_api_request'::regclass);
GRANT SELECT, INSERT, UPDATE ON pay.input_api_request TO yhrm_app_pay;
