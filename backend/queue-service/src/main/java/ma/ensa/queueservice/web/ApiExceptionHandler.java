package ma.ensa.queueservice.web;

import ma.ensa.queueservice.domain.TicketTransitionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.Map;

/** Every refusal leaves as {"code": "...", "status": n}, the shape every Tiko service uses. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    /** PostgreSQL: "new row violates row-level security policy". */
    private static final String RLS_VIOLATION = "42501";

    @ExceptionHandler(TicketTransitionException.class)
    ResponseEntity<Map<String, Object>> transition(TicketTransitionException e) {
        return body(HttpStatus.CONFLICT, "INVALID_TRANSITION");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, Object>> status(ResponseStatusException e) {
        return body(e.getStatusCode(), e.getReason() == null ? "ERROR" : e.getReason());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Map<String, Object>> invalid(Exception e) {
        return body(HttpStatus.BAD_REQUEST, "INVALID");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<Map<String, Object>> method(HttpRequestMethodNotSupportedException e) {
        return body(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED");
    }

    /** A write the database refused because the row is not the caller's: 403, never a 500. */
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Map<String, Object>> database(DataAccessException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && RLS_VIOLATION.equals(sql.getSQLState())) {
                return body(HttpStatus.FORBIDDEN, "FORBIDDEN");
            }
        }
        if (e instanceof org.springframework.dao.DataIntegrityViolationException) {
            return body(HttpStatus.CONFLICT, "CONFLICT");
        }
        log.error("database error", e);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "ERROR");
    }

    private static ResponseEntity<Map<String, Object>> body(HttpStatusCode status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code, "status", status.value()));
    }
}
