package com.keirogrid.identity.web;

import com.keirogrid.identity.service.AccountSecurityService;
import com.keirogrid.identity.service.IdentityService;
import com.keirogrid.identity.service.IdentitySessionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class AccountSecurityController {
    private final AccountSecurityService security;
    private final IdentitySessionService sessions;
    private final ClientAddress addresses;
    public AccountSecurityController(AccountSecurityService security,IdentitySessionService sessions,ClientAddress addresses){this.security=security;this.sessions=sessions;this.addresses=addresses;}
    @GetMapping("/app/security")
    String security(@RequestParam(defaultValue="0") int page,HttpServletRequest request,Model model){
        var user=(IdentityService.User)request.getAttribute("currentUser");
        try{model.addAttribute("events",security.events(user.id(),page));}catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST);}
        model.addAttribute("mfaEnabled",user.mfa());model.addAttribute("page",page);return "identity/security";
    }
    @PostMapping("/app/security/password")
    String change(@RequestParam(defaultValue="") String currentPassword,@RequestParam(defaultValue="") String code,
            @RequestParam(defaultValue="") String password,@RequestParam(defaultValue="") String passwordConfirmation,HttpServletRequest request,Model model){
        var user=(IdentityService.User)request.getAttribute("currentUser");Object id=request.getAttribute("requestId");
        if(!security.changePassword(user,currentPassword,code,password,passwordConfirmation,addresses.of(request),id instanceof String text?UUID.fromString(text):UUID.randomUUID())) {
            model.addAttribute("error",true);return security(0,request,model);
        }
        sessions.revokeAll(user.id());sessions.signOut(request);return "redirect:/auth/login?completed";
    }
}
