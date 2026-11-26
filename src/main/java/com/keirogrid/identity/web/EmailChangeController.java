package com.keirogrid.identity.web;

import com.keirogrid.identity.service.EmailChangeService;
import com.keirogrid.identity.service.IdentityService;
import com.keirogrid.identity.service.IdentitySessionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class EmailChangeController {
    private final EmailChangeService changes;
    private final IdentitySessionService sessions;
    private final ClientAddress addresses;
    public EmailChangeController(EmailChangeService changes,IdentitySessionService sessions,ClientAddress addresses) {
        this.changes=changes;this.sessions=sessions;this.addresses=addresses;
    }
    @GetMapping("/app/security/email")
    String settings(HttpServletRequest request,Model model) {
        var user=(IdentityService.User)request.getAttribute("currentUser");
        model.addAttribute("mfaEnabled",user.mfa());
        return "identity/email-change";
    }
    @PostMapping("/app/security/email")
    String request(@RequestParam(defaultValue="") String email,@RequestParam(defaultValue="") String password,
            @RequestParam(defaultValue="") String code,HttpServletRequest request,Model model) {
        var user=(IdentityService.User)request.getAttribute("currentUser");
        try {
            boolean accepted=changes.request(user,email,password,code,addresses.of(request),requestId(request));
            model.addAttribute(accepted?"notice":"error",true);
        } catch(IllegalArgumentException ex) {model.addAttribute("error",true);}
        return settings(request,model);
    }
    @GetMapping({"/auth/email/confirm-old","/auth/email/confirm-new"})
    String confirmation(@RequestParam(defaultValue="") String token,HttpServletRequest request,Model model) {
        String target=changes.target(token,purpose(request),addresses.of(request));
        model.addAttribute("valid",target!=null);
        if(target!=null) {model.addAttribute("target",target);model.addAttribute("token",token);}
        model.addAttribute("path",request.getRequestURI());
        return "identity/email-confirm";
    }
    @PostMapping({"/auth/email/confirm-old","/auth/email/confirm-new"})
    String confirm(@RequestParam(defaultValue="") String token,HttpServletRequest request,Model model) {
        var result=changes.confirm(token,purpose(request),addresses.of(request),requestId(request));
        if(result==null) {model.addAttribute("valid",false);model.addAttribute("path",request.getRequestURI());return "identity/email-confirm";}
        if(result.completed()) {sessions.revokeAll(result.user());sessions.signOut(request);}
        model.addAttribute("completed",result.completed());
        model.addAttribute("confirmed",true);
        model.addAttribute("valid",false);
        return "identity/email-confirm";
    }
    private static String purpose(HttpServletRequest request) { return request.getRequestURI().endsWith("confirm-old")?"EMAIL_OLD":"EMAIL_NEW"; }
    private static UUID requestId(HttpServletRequest request) {
        Object value=request.getAttribute("requestId");return value instanceof String id?UUID.fromString(id):UUID.randomUUID();
    }
}
