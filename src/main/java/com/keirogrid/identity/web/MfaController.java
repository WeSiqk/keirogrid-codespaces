package com.keirogrid.identity.web;

import com.keirogrid.identity.service.IdentityService;
import com.keirogrid.identity.service.IdentitySessionService;
import com.keirogrid.identity.service.MfaService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class MfaController {
    private final MfaService mfa;
    private final IdentitySessionService sessions;
    private final ClientAddress addresses;
    public MfaController(MfaService mfa,IdentitySessionService sessions,ClientAddress addresses) {
        this.mfa=mfa; this.sessions=sessions; this.addresses=addresses;
    }

    @GetMapping("/auth/mfa")
    String challenge(HttpServletRequest request,Model model) {
        var challenge=mfa.pending(challengeId(request));
        if (challenge==null || challenge.enroll()) return "redirect:/auth/login";
        return "identity/mfa-challenge";
    }

    @PostMapping("/auth/mfa")
    String verify(@RequestParam(defaultValue="") String code,HttpServletRequest request,Model model) {
        var user=mfa.completeLogin(challengeId(request),code,addresses.of(request),requestId(request));
        if (user!=null) { sessions.signIn(request,user); return user.role().equals("ADMIN") ? "redirect:/admin" : "redirect:/app"; }
        if (mfa.pending(challengeId(request))==null) { sessions.signOut(request); return "redirect:/auth/login"; }
        model.addAttribute("error",true);
        return "identity/mfa-challenge";
    }

    @GetMapping("/app/security/mfa")
    String settings(HttpServletRequest request,Model model) {
        model.addAttribute("enabled",user(request).mfa());
        return "identity/mfa-settings";
    }

    @PostMapping("/app/security/mfa/setup")
    String begin(@RequestParam(defaultValue="") String password,HttpServletRequest request,Model model) {
        var setup=mfa.beginSetup(user(request),password,addresses.of(request),requestId(request));
        if (setup==null) return settingsError(request,model);
        saveSetup(request,user(request),setup);
        return setupPage(setup,false,model);
    }

    @PostMapping("/app/security/mfa/confirm")
    String confirm(@RequestParam(defaultValue="") String code,HttpServletRequest request,Model model) {
        var user=user(request);
        var codes=mfa.confirmSetup(user,setupToken(request,user),code,addresses.of(request),requestId(request));
        if (codes!=null) return completed(user,codes,request,model);
        var setup=mfa.setupView(user,setupToken(request,user));
        if (setup==null) return settingsError(request,model);
        model.addAttribute("error",true);
        return setupPage(setup,false,model);
    }

    @GetMapping("/auth/mfa/setup")
    String adminStart(HttpServletRequest request,Model model) {
        var challenge=mfa.pending(challengeId(request));
        if (challenge==null || !challenge.enroll()) return "redirect:/auth/login";
        var setup=mfa.setupView(challenge.user(),setupToken(request,challenge.user()));
        return setup==null ? "identity/mfa-admin-start" : setupPage(setup,true,model);
    }

    @PostMapping("/auth/mfa/setup")
    String adminBegin(HttpServletRequest request,Model model) {
        var challenge=mfa.pending(challengeId(request));
        if (challenge==null || !challenge.enroll()) return "redirect:/auth/login";
        var setup=mfa.beginAdminSetup(challenge.id(),addresses.of(request),requestId(request));
        if (setup==null) return "redirect:/auth/login";
        saveSetup(request,challenge.user(),setup);
        return setupPage(setup,true,model);
    }

    @PostMapping("/auth/mfa/setup/confirm")
    String adminConfirm(@RequestParam(defaultValue="") String code,HttpServletRequest request,Model model) {
        var challenge=mfa.pending(challengeId(request));
        if (challenge==null || !challenge.enroll()) return "redirect:/auth/login";
        var user=challenge.user();
        var codes=mfa.confirmSetup(user,setupToken(request,user),code,addresses.of(request),requestId(request));
        if (codes!=null) { mfa.clear(challenge.id()); return completed(user,codes,request,model); }
        var setup=mfa.setupView(user,setupToken(request,user));
        if (setup==null) { mfa.clear(challenge.id()); sessions.signOut(request); return "redirect:/auth/login"; }
        model.addAttribute("error",true);
        return setupPage(setup,true,model);
    }

    @PostMapping("/app/security/mfa/recovery")
    String regenerate(@RequestParam(defaultValue="") String password,@RequestParam(defaultValue="") String code,
            HttpServletRequest request,Model model) {
        var user=user(request);
        var codes=mfa.regenerate(user,password,code,addresses.of(request),requestId(request));
        return codes==null ? settingsError(request,model) : completed(user,codes,request,model);
    }

    @PostMapping("/app/security/mfa/disable")
    String disable(@RequestParam(defaultValue="") String password,@RequestParam(defaultValue="") String code,
            HttpServletRequest request,Model model) {
        var user=user(request);
        if (!mfa.disable(user,password,code,addresses.of(request),requestId(request))) return settingsError(request,model);
        sessions.revokeAll(user.id()); sessions.signOut(request);
        return "redirect:/auth/login?completed";
    }

    private String completed(IdentityService.User user,List<String> codes,HttpServletRequest request,Model model) {
        sessions.revokeAll(user.id()); sessions.signOut(request);
        model.addAttribute("codes",codes);
        return "identity/mfa-recovery";
    }
    private String settingsError(HttpServletRequest request,Model model) {
        model.addAttribute("error",true); return settings(request,model);
    }
    private String setupPage(MfaService.Setup setup,boolean admin,Model model) {
        model.addAttribute("secret",setup.secret());
        model.addAttribute("confirmPath",admin?"/auth/mfa/setup/confirm":"/app/security/mfa/confirm");
        return "identity/mfa-setup";
    }
    private void saveSetup(HttpServletRequest request,IdentityService.User user,MfaService.Setup setup) {
        request.getSession().setAttribute("mfaSetupToken",setup.token());
        request.getSession().setAttribute("mfaSetupUser",user.id().toString());
    }
    private String setupToken(HttpServletRequest request,IdentityService.User user) {
        var session=request.getSession(false);
        return session!=null && user.id().toString().equals(session.getAttribute("mfaSetupUser"))
                ? (String)session.getAttribute("mfaSetupToken") : null;
    }
    private String challengeId(HttpServletRequest request) {
        var session=request.getSession(false);
        return session==null ? null : (String)session.getAttribute("mfaChallengeId");
    }
    private static IdentityService.User user(HttpServletRequest request) { return (IdentityService.User)request.getAttribute("currentUser"); }
    private static UUID requestId(HttpServletRequest request) {
        Object id=request.getAttribute("requestId"); return id instanceof String value ? UUID.fromString(value) : UUID.randomUUID();
    }
}
