import { useEffect, type ReactNode } from 'react';
import { logoUrl } from './api';
import { useBranding } from './queries';

/**
 * White-label in the shell (BR-SAAS-029): the tenant's logo and product name at the top of the side menu, and the
 * browser tab title. Shows `fallback` ("YourHRM") while loading, without the add-on or on any error.
 */
export function ProductBrand({ collapsed, fallback }: { collapsed: boolean; fallback: ReactNode }) {
  const { data } = useBranding();
  const name = data?.productName ?? null;
  useEffect(() => {
    if (name) document.title = name;
  }, [name]);
  if (!data || (!name && !data.logoVersion)) return <>{fallback}</>;
  return (
    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
      {data.logoVersion ? (
        <img
          src={logoUrl(data.logoVersion)}
          alt={name ?? ''}
          style={{ height: 28, maxWidth: collapsed ? 32 : 64, objectFit: 'contain' }}
        />
      ) : null}
      {collapsed ? (data.logoVersion ? null : (name ?? '').slice(0, 1)) : (
        <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{name ?? fallback}</span>
      )}
    </span>
  );
}

/** The tenant's primary colour for the shell's theme, undefined = YourHRM blue. */
export function useBrandColor(): string | undefined {
  const { data } = useBranding();
  return data?.primaryColor ?? undefined;
}
