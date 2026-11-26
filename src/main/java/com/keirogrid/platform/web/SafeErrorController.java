package com.keirogrid.platform.web;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
public class SafeErrorController implements ErrorController {
    @RequestMapping("/error")
    String error(HttpServletRequest request, Model model) {
        Object rawStatus = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int status = rawStatus instanceof Integer number ? number : 500;
        model.addAttribute("status", status);
        model.addAttribute("requestId", request.getAttribute("requestId"));
        model.addAttribute("messageKey", "error." + switch (status) {
            case 400, 403, 404, 409, 413, 415, 429, 503 -> status;
            default -> 500;
        });
        return "error/generic";
    }
}
