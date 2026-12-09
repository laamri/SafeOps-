package ma.ensa.onboarding_service.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.Map;

@RestControllerAdvice
class OnboardingErrors {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String,Object>> refused(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(Map.of("code", failure.getReason(), "status", failure.getStatusCode().value()));
    }
}
