package com.keirogrid.platform.web;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class RequestLimitExceeded extends ResponseStatusException {
    private final int retryAfter;
    public RequestLimitExceeded(int seconds){super(HttpStatus.TOO_MANY_REQUESTS);retryAfter=seconds;}
    @Override public HttpHeaders getHeaders(){var headers=new HttpHeaders();headers.set(HttpHeaders.RETRY_AFTER,Integer.toString(retryAfter));return headers;}
}
