package com.keirogrid.admin;

import com.keirogrid.identity.service.IdentityService;
import com.keirogrid.identity.web.ClientAddress;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class AdminController {
    private final AdminService admin;
    private final ClientAddress addresses;
    public AdminController(AdminService admin,ClientAddress addresses){this.admin=admin;this.addresses=addresses;}
    @GetMapping("/admin")
    String dashboard(HttpServletRequest request,Model model){model.addAttribute("overview",admin.overview(actor(request)));return "admin/dashboard";}
    @GetMapping("/admin/users")
    String users(@RequestParam(defaultValue="") String query,@RequestParam(defaultValue="0") int page,HttpServletRequest request,Model model){
        try {model.addAttribute("users",admin.users(actor(request),query,page));}catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST);}
        model.addAttribute("query",query);model.addAttribute("page",page);return "admin/users";
    }
    @GetMapping("/admin/users/{id}")
    String user(@PathVariable UUID id,HttpServletRequest request,Model model){model.addAttribute("details",admin.details(actor(request),id,requestId(request)));return "admin/user";}
    @PostMapping("/admin/users/{id}/status")
    String status(@PathVariable UUID id,@RequestParam String status,@RequestParam long version,@RequestParam String reason,@RequestParam String password,@RequestParam String code,HttpServletRequest request){
        try {admin.status(actor(request),id,status,version,reason,password,code,addresses.of(request),requestId(request));}catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST);}
        return "redirect:/admin/users/"+id;
    }
    @GetMapping("/admin/audit")
    String audit(@RequestParam(defaultValue="0") int page,HttpServletRequest request,Model model){try{model.addAttribute("events",admin.audit(actor(request),page));}catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST);}model.addAttribute("page",page);return "admin/audit";}
    @GetMapping("/admin/stores")
    String stores(@RequestParam(defaultValue="0") int page,HttpServletRequest request,Model model){try{model.addAttribute("stores",admin.stores(actor(request),page,requestId(request)));}catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST);}model.addAttribute("page",page);return "admin/stores";}
    @GetMapping({"/admin/jobs","/admin/system"})
    String jobs(HttpServletRequest request,Model model){model.addAttribute("jobs",admin.jobs(actor(request)));return "admin/jobs";}
    @PostMapping("/admin/jobs/{id}/retry")
    String retry(@PathVariable UUID id,@RequestParam String reason,@RequestParam String password,@RequestParam String code,HttpServletRequest request){
        try{admin.retryDemo(actor(request),id,reason,password,code,addresses.of(request),requestId(request));}catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST);}return "redirect:/admin/jobs";
    }
    private static UUID actor(HttpServletRequest request){return ((IdentityService.User)request.getAttribute("currentUser")).id();}
    private static UUID requestId(HttpServletRequest request){Object value=request.getAttribute("requestId");return value instanceof String id?UUID.fromString(id):UUID.randomUUID();}
}
