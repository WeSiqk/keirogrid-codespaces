package com.keirogrid.platform.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Objects;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.ModelAndView;

@ControllerAdvice
public class InfrastructureErrorAdvice {
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ModelAndView unavailable(HttpServletRequest request) {
        return new ModelAndView("error/generic", Map.of(
                "status", 503,
                "messageKey", "error.503",
                "requestId", Objects.toString(request.getAttribute("requestId"), "")),
                HttpStatus.SERVICE_UNAVAILABLE);
    }
}
