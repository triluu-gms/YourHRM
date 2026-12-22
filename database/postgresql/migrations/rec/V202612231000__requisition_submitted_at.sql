-- rec: submission time of a requisition (report R-02, approval cycle time = approved_at - submitted_at; BRD 05 §8).
-- Expand only: one nullable column. rec.requisition is in pub_rpt_rec with a column list that does not name it, so
-- the publication is unchanged.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.requisition ADD COLUMN submitted_at timestamptz;

COMMENT ON COLUMN rec.requisition.submitted_at IS 'pii:P0 last submission for approval (R-02 approval cycle time)';
