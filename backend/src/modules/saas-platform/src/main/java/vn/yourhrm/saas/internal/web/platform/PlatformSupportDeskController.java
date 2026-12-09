package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.support.SupportTicketService;
import vn.yourhrm.saas.internal.application.support.SupportTicketService.TicketView;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** The operator support desk (US-SAAS-074): every tenant's tickets, SLA clock, responses. */
@RestController
@RequestMapping("/api/v1/platform/support")
class PlatformSupportDeskController {

    private final SupportTicketService support;

    PlatformSupportDeskController(SupportTicketService support) {
        this.support = support;
    }


    @GetMapping("/tickets")
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<TicketView> tickets(@RequestParam(defaultValue = "true") boolean openOnly,
            @RequestParam(required = false) UUID tenantId) {
        return OperatorCall.call(() -> support.desk(openOnly, tenantId));
    }

    @GetMapping("/tickets/{tenantId}/{id}")
    @RequiresPlatformRole(PLATFORM_OPS)
    public TicketView ticket(@PathVariable UUID tenantId, @PathVariable UUID id) {
        return OperatorCall.call(() -> support.deskGet(tenantId, id));
    }

    @PostMapping("/tickets/{tenantId}/{id}/respond")
    @RequiresPlatformRole(PLATFORM_OPS)
    public TicketView respond(@PathVariable UUID tenantId, @PathVariable UUID id,
            @RequestBody SupportTicketService.StatusChange body) {
        return OperatorCall.call(() -> support.respond(tenantId, id, body));
    }
}
