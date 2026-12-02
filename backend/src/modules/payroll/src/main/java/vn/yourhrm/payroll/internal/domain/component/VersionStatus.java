package vn.yourhrm.payroll.internal.domain.component;

/**
 * Life cycle of a component version: {@code DRAFT -> ACTIVE -> RETIRED} (a DRAFT may also be deleted). Only a DRAFT can
 * be changed; an ACTIVE version's content never changes and its period only by being ended when a successor is
 * activated. Only ACTIVE versions take part in date resolution, in the configuration snapshot and in the no-overlap rule
 * (DDL {@code component_version_period_ex}). Retiring or ending a version a protected run used is refused
 * ({@link ApprovedRunGuard}).
 */
public enum VersionStatus {
    DRAFT, ACTIVE, RETIRED
}
