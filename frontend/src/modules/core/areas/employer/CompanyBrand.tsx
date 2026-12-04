import type { ReactNode } from 'react';
import { useCompanyLogo } from './queries';

/**
 * The tenant's logo in the header, in place of the tenant name, for every user of the tenant whatever their legal
 * entity (`GET /core/company-group/logo` needs no permission). The tenant name shows while there is no clean logo,
 * and stays as the picture's alt text and tooltip.
 */
export function CompanyBrand({
  tenantName,
  compact,
  fallback,
}: {
  tenantName: string;
  compact: boolean;
  fallback: ReactNode;
}) {
  const logo = useCompanyLogo();
  const url = logo.data?.url;
  if (!url) return <>{fallback}</>;
  return (
    <img
      src={url}
      alt={tenantName}
      title={tenantName}
      style={{ display: 'block', maxHeight: 36, maxWidth: compact ? 120 : 200, objectFit: 'contain' }}
    />
  );
}
