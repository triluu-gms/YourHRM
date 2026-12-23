-- att (Dev1 ta-p2): rotating schedule patterns (BR-ATT-011 rotation part), flexible schedules with core hours
-- (BR-ATT-012) and split shifts (BR-ATT-013).
--
--   * att.schedule_pattern.pattern_type   WEEKLY (P1) | ROTATING (N-day cycle on any anchor date, e.g. 4 teams x
--                                         4 weeks: one pattern per team with its own anchor) | FLEX (weekly cycle of
--                                         flexible shifts, std_hours_week = hours required per week).
--   * att.shift_definition.shift_kind     FIXED (P1) | SPLIT (two or more blocks: the gaps are unpaid breaks flagged
--                                         is_split_gap) | FLEX (start / end = the band in which work may lie,
--                                         std_hours = hours required that day, core_start_time / core_end_time =
--                                         optional core hours: late / early are measured against them only).
--   * att.shift_break.is_split_gap        the break separates two blocks of a SPLIT shift (unpaid, fixed times).
-- Expand only: new columns with constant defaults, CHECKs added NOT VALID then validated.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE att.schedule_pattern DROP CONSTRAINT schedule_pattern_type_ck;
ALTER TABLE att.schedule_pattern ADD CONSTRAINT schedule_pattern_type_ck
  CHECK (pattern_type IN ('WEEKLY','ROTATING','FLEX')) NOT VALID;
ALTER TABLE att.schedule_pattern VALIDATE CONSTRAINT schedule_pattern_type_ck;

ALTER TABLE att.shift_definition ADD COLUMN shift_kind text NOT NULL DEFAULT 'FIXED';
ALTER TABLE att.shift_definition ADD CONSTRAINT shift_definition_kind_ck
  CHECK (shift_kind IN ('FIXED','SPLIT','FLEX')) NOT VALID;
ALTER TABLE att.shift_definition VALIDATE CONSTRAINT shift_definition_kind_ck;
-- core hours belong to flexible shifts only (BR-ATT-012)
ALTER TABLE att.shift_definition ADD CONSTRAINT shift_definition_core_kind_ck
  CHECK (core_start_time IS NULL OR shift_kind = 'FLEX') NOT VALID;
ALTER TABLE att.shift_definition VALIDATE CONSTRAINT shift_definition_core_kind_ck;

ALTER TABLE att.shift_break ADD COLUMN is_split_gap boolean NOT NULL DEFAULT false;
ALTER TABLE att.shift_break ADD CONSTRAINT shift_break_split_gap_ck
  CHECK (NOT is_split_gap OR (NOT is_paid AND NOT is_flexible)) NOT VALID;
ALTER TABLE att.shift_break VALIDATE CONSTRAINT shift_break_split_gap_ck;

COMMENT ON COLUMN att.schedule_pattern.pattern_type IS
  'pii:P0 WEEKLY | ROTATING (N-day cycle, any anchor, BR-ATT-011 P2) | FLEX (flexible shifts, std_hours_week = required weekly hours, BR-ATT-012)';
COMMENT ON COLUMN att.shift_definition.shift_kind IS
  'pii:P0 FIXED | SPLIT (blocks separated by is_split_gap breaks, BR-ATT-013) | FLEX (band start-end, std_hours required, optional core hours, BR-ATT-012)';
COMMENT ON COLUMN att.shift_break.is_split_gap IS
  'pii:P0 the unpaid gap between two blocks of a SPLIT shift (BR-ATT-013); not a rest break for the VN-03 check';
