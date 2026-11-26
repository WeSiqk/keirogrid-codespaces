package com.keirogrid.identity.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class ClientAddress {
    private final String proxyHost;
    public ClientAddress(Environment environment) { proxyHost = environment.getProperty("keirogrid.trusted-proxy-host", ""); }

    public String of(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (proxyHost.isBlank()) return remote;
        try {
            boolean trusted = Arrays.stream(InetAddress.getAllByName(proxyHost))
                    .anyMatch(address -> address.getHostAddress().equals(remote));
            String forwarded = request.getHeader("X-KeiroGrid-Client-IP");
            if (trusted && forwarded != null && forwarded.length() <= 45 && forwarded.matches("[0-9a-fA-F:.]+")
                    && (forwarded.contains(":") || forwarded.matches("[0-9]+(?:\\.[0-9]+){3}"))) {
                return InetAddress.getByName(forwarded).getHostAddress();
            }
        } catch (UnknownHostException ex) { /* Ignore untrusted/unresolvable proxy information. */ }
        return remote;
    }
}
