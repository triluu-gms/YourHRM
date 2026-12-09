<#import "template.ftl" as layout>
<@layout.registrationLayout displayMessage=true; section>
    <#if section = "header">
        ${msg("yhrmOtpTitle")}
    <#elseif section = "form">
        <p id="yhrm-otp-sent">${msg("yhrmOtpSent", email)}</p>
        <form id="kc-otp-login-form" class="${properties.kcFormClass!}" action="${url.loginAction}" method="post">
            <div class="${properties.kcFormGroupClass!}">
                <label for="code" class="${properties.kcLabelClass!}">${msg("yhrmOtpCode")}</label>
                <input id="code" name="code" type="text" inputmode="numeric" autocomplete="one-time-code"
                       autofocus class="${properties.kcInputClass!}" />
            </div>
            <div class="${properties.kcFormGroupClass!}">
                <input class="${properties.kcButtonClass!} ${properties.kcButtonPrimaryClass!} ${properties.kcButtonBlockClass!} ${properties.kcButtonLargeClass!}"
                       name="login" id="kc-login" type="submit" value="${msg("doLogIn")}" />
            </div>
        </form>
        <form id="yhrm-otp-resend-form" action="${url.loginAction}" method="post">
            <input type="hidden" name="resend" value="true" />
            <button type="submit" class="${properties.kcButtonClass!} ${properties.kcButtonSecondaryClass!} ${properties.kcButtonBlockClass!}">${msg("yhrmOtpResend")}</button>
        </form>
    </#if>
</@layout.registrationLayout>
