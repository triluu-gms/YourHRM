package vn.yourhrm.saas.internal.web.whitelabel;

import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.whitelabel.TenantHostService;
import vn.yourhrm.saas.internal.application.whitelabel.TenantHostService.HostView;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * Before sign-in (BR-SAAS-029/030): which tenant a host name belongs to, with its branding and logo, for the sign-in
 * page; and the edge's question whether it may obtain a TLS certificate for a host name (on-demand TLS "ask").
 */
@RestController
@RequestMapping("/api/v1/public")
class PublicTenantHostController {

    private final TenantHostService hosts;

    PublicTenantHostController(TenantHostService hosts) {
        this.hosts = hosts;
    }

    @GetMapping("/tenant-host")
    @PublicEndpoint(reason = "The sign-in page of a tenant host shows that tenant's name and look; slug only, no ids")
    public ResponseEntity<HostView> resolve(@RequestParam String host) {
        return hosts.resolve(host)
                .map(v -> ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(5))).body(v))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/tenant-host/logo")
    @PublicEndpoint(reason = "The logo on the tenant's own sign-in page")
    public ResponseEntity<byte[]> logo(@RequestParam String host) {
        return hosts.logo(host)
                .map(l -> ResponseEntity.ok().contentType(MediaType.parseMediaType(l.mediaType()))
                        .cacheControl(CacheControl.maxAge(Duration.ofHours(1))).eTag(l.sha256())
                        .header("X-Content-Type-Options", "nosniff").body(l.content()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** 200 = the edge may obtain / renew a certificate for {@code domain}; 404 = refuse the handshake. */
    @GetMapping("/edge/domain-check")
    @PublicEndpoint(reason = "The edge's on-demand TLS check; answers yes/no on a host name already public in DNS")
    public ResponseEntity<Void> domainCheck(@RequestParam String domain) {
        return hosts.edgeMayIssue(domain) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }
}
