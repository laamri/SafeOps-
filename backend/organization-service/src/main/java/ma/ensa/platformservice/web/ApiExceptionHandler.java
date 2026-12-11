package ma.ensa.platformservice.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Map;

/** Every refusal leaves as {"code": "...", "status": n}. Nothing internal is echoed back. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, Object>> api(ApiException e) {
        return body(e.status(), e.code());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MissingRequestHeaderException.class, MethodArgumentTypeMismatchException.class, IllegalArgumentException.class})
    ResponseEntity<Map<String, Object>> invalid(Exception e) {
        log.debug("invalid request: {}", e.getMessage());
        return body(HttpStatus.BAD_REQUEST, "INVALID");
    }

    /** The database refused: the last active ORG_ADMIN (trigger), or a row that is not the caller's (row security). */
    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    ResponseEntity<Map<String, Object>> database(org.springframework.dao.DataAccessException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql) {
                String message = String.valueOf(sql.getMessage());
                if ("23514".equals(sql.getSQLState()) && message.contains("ORG_ADMIN")) {
                    return body(HttpStatus.CONFLICT, "LAST_ADMIN");
                }
                if ("42501".equals(sql.getSQLState())) {
                    return body(HttpStatus.FORBIDDEN, "FORBIDDEN");
                }
            }
        }
        throw e;
    }

    static ResponseEntity<Map<String, Object>> body(HttpStatus status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code, "status", status.value()));
    }
}
