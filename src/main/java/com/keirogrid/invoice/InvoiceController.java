package com.keirogrid.invoice;

import com.keirogrid.identity.domain.ActionToken;
import com.keirogrid.identity.service.IdentityService;
import com.keirogrid.identity.web.ClientAddress;
import com.keirogrid.merchant.MerchantService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class InvoiceController {
    private final InvoiceService invoices;
    private final MerchantService merchants;
    private final PublicCheckoutService checkout;
    private final ClientAddress addresses;
    public InvoiceController(InvoiceService invoices,MerchantService merchants,PublicCheckoutService checkout,ClientAddress addresses){this.invoices=invoices;this.merchants=merchants;this.checkout=checkout;this.addresses=addresses;}
    @GetMapping("/app/invoices")
    String list(@RequestParam(required=false) UUID store,@RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String order,
            @RequestParam(defaultValue="") String from,@RequestParam(defaultValue="") String until,@RequestParam(defaultValue="created-desc") String sort,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size,HttpServletRequest request,Model model) {
        try {model.addAttribute("invoices",invoices.list(user(request),store,status,order,from,until,sort,page,size));}
        catch(IllegalArgumentException|java.time.DateTimeException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST);}
        model.addAttribute("stores",merchants.stores(user(request)));model.addAttribute("statuses",InvoiceService.STATUSES);
        model.addAttribute("filter",new Filter(store,status,order,from,until,sort,size));return "invoice/list";
    }
    @GetMapping("/app/invoices/new")
    String create(HttpServletRequest request,Model model){model.addAttribute("form",new Form(null,"","","","",30,ActionToken.generate().value()));return form(request,model);}
    private String form(HttpServletRequest request,Model model){model.addAttribute("stores",merchants.stores(user(request)).stream().filter(s->s.status().equals("ACTIVE")).toList());return "invoice/form";}
    @PostMapping("/app/invoices")
    String save(@RequestParam UUID store,@RequestParam(defaultValue="") String orderId,@RequestParam(defaultValue="") String title,
            @RequestParam(defaultValue="") String description,@RequestParam(defaultValue="") String amount,@RequestParam(defaultValue="30") int minutes,
            @RequestParam String submissionKey,HttpServletRequest request,Model model) {
        try {return "redirect:/app/invoices/"+invoices.create(user(request),store,orderId,title,description,amount,minutes,submissionKey,requestId(request)).id();}
        catch(IllegalArgumentException ex){model.addAttribute("error",true);model.addAttribute("form",new Form(store,orderId,title,description,amount,minutes,submissionKey));return form(request,model);}
    }
    @GetMapping("/app/invoices/{id}")
    String details(@PathVariable UUID id,HttpServletRequest request,Model model){model.addAttribute("invoice",invoices.get(user(request),id));return "invoice/details";}
    @PostMapping("/app/invoices/{id}/cancel")
    String cancel(@PathVariable UUID id,@RequestParam long version,HttpServletRequest request){invoices.cancel(user(request),id,version,requestId(request));return "redirect:/app/invoices/"+id;}
    @PostMapping("/app/invoices/{id}/simulate")
    String simulate(@PathVariable UUID id,@RequestParam long version,@RequestParam String outcome,HttpServletRequest request){
        try {invoices.simulate(user(request),id,outcome,version,requestId(request));}catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST);}
        return "redirect:/app/invoices/"+id;
    }
    @GetMapping("/app/integration")
    String integration(Model model){model.addAttribute("capabilities",invoices.capabilities());return "invoice/integration";}
    @GetMapping("/pay/{token}")
    String checkout(@PathVariable String token,HttpServletRequest request,Model model){model.addAttribute("checkout",checkout.get(token,addresses.of(request)));return "invoice/checkout";}
    @GetMapping("/pay/{token}/status") @ResponseBody
    PublicCheckoutService.Checkout status(@PathVariable String token,HttpServletRequest request){return checkout.get(token,addresses.of(request));}
    private static UUID user(HttpServletRequest request){return ((IdentityService.User)request.getAttribute("currentUser")).id();}
    private static UUID requestId(HttpServletRequest request){Object value=request.getAttribute("requestId");return value instanceof String id?UUID.fromString(id):UUID.randomUUID();}
    public record Form(UUID store,String orderId,String title,String description,String amount,int minutes,String submissionKey) {@Override public String toString(){return "InvoiceForm[redacted]";}}
    public record Filter(UUID store,String status,String order,String from,String until,String sort,int size) {}
}
