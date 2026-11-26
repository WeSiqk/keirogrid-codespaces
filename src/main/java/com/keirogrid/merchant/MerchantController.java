package com.keirogrid.merchant;

import com.keirogrid.identity.service.IdentityService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class MerchantController {
    private final MerchantService merchants;
    public MerchantController(MerchantService merchants) {this.merchants=merchants;}

    @GetMapping({"/app/profile","/app/merchant"})
    String profile(HttpServletRequest request,Model model) {
        model.addAttribute("profile",merchants.profile(user(request)));
        return "merchant/profile";
    }
    @PostMapping("/app/profile")
    String updateProfile(@RequestParam(defaultValue="") String name,@RequestParam(defaultValue="") String description,
            @RequestParam(defaultValue="") String contactEmail,@RequestParam(defaultValue="ru") String locale,
            @RequestParam(defaultValue="Europe/Minsk") String timezone,@RequestParam long version,HttpServletRequest request,Model model) {
        try {merchants.updateProfile(user(request),name,description,contactEmail,locale,timezone,version,requestId(request));}
        catch(IllegalArgumentException ex) {model.addAttribute("error",true);return profile(request,model);}
        return "redirect:/app/profile?saved";
    }
    @GetMapping("/app/stores")
    String stores(HttpServletRequest request,Model model) {
        model.addAttribute("stores",merchants.stores(user(request)));
        model.addAttribute("profile",merchants.profile(user(request)));
        return "merchant/stores";
    }
    @GetMapping("/app/stores/new")
    String create(HttpServletRequest request,Model model) {
        model.addAttribute("store",new MerchantService.Store(null,"","",null,merchants.profile(user(request)).contactEmail(),"ACTIVE",0));
        model.addAttribute("formAction","/app/stores");
        return "merchant/store-form";
    }
    @PostMapping("/app/stores")
    String saveNew(@RequestParam(defaultValue="") String name,@RequestParam(defaultValue="") String description,
            @RequestParam(defaultValue="") String website,@RequestParam(defaultValue="") String supportEmail,HttpServletRequest request,Model model) {
        try {
            UUID id=merchants.createStore(user(request),name,description,website,supportEmail,requestId(request));
            return "redirect:/app/stores/"+id;
        } catch(IllegalArgumentException ex) {
            model.addAttribute("error",true);
            model.addAttribute("store",new MerchantService.Store(null,name,description,website,supportEmail,"ACTIVE",0));
            model.addAttribute("formAction","/app/stores");
            return "merchant/store-form";
        }
    }
    @GetMapping("/app/stores/{id}")
    String view(@PathVariable UUID id,HttpServletRequest request,Model model) {
        model.addAttribute("store",merchants.store(user(request),id));
        return "merchant/store";
    }
    @GetMapping("/app/stores/{id}/edit")
    String edit(@PathVariable UUID id,HttpServletRequest request,Model model) {
        model.addAttribute("store",merchants.store(user(request),id));
        model.addAttribute("formAction","/app/stores/"+id);
        return "merchant/store-form";
    }
    @PostMapping("/app/stores/{id}")
    String update(@PathVariable UUID id,@RequestParam(defaultValue="") String name,@RequestParam(defaultValue="") String description,
            @RequestParam(defaultValue="") String website,@RequestParam(defaultValue="") String supportEmail,@RequestParam long version,
            HttpServletRequest request,Model model) {
        try {merchants.updateStore(user(request),id,name,description,website,supportEmail,version,requestId(request));}
        catch(IllegalArgumentException ex) {model.addAttribute("error",true);return edit(id,request,model);}
        return "redirect:/app/stores/"+id;
    }
    @PostMapping("/app/stores/{id}/status")
    String status(@PathVariable UUID id,@RequestParam String status,@RequestParam long version,HttpServletRequest request) {
        try {merchants.changeStoreStatus(user(request),id,status,version,requestId(request));}
        catch(IllegalArgumentException ex) {throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST);}
        return "redirect:/app/stores/"+id;
    }
    private static UUID user(HttpServletRequest request) {return ((IdentityService.User)request.getAttribute("currentUser")).id();}
    private static UUID requestId(HttpServletRequest request) {Object value=request.getAttribute("requestId");return value instanceof String id?UUID.fromString(id):UUID.randomUUID();}
}
