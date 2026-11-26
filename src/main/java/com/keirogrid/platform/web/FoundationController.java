package com.keirogrid.platform.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class FoundationController {
    @GetMapping("/")
    String index() {
        return "public/home";
    }

    @GetMapping("/status")
    String status() {
        return "public/status";
    }
}
