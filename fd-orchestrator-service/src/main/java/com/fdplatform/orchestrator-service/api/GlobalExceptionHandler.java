package com.fdplatform.orchestrator.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.fdplatform.orchestrator.api.dto.ErrorResponse;
import com.fdplatform.orchestrator.api.dto.ErrorResponse.FieldViolation;
import com.fdplatform.orchestrator.bank.exception.BankProtocolException;
import com.fdplatform.orchestrator.bank.exception.BankTimeoutException;
import com.fdplatform.orchestrator.bank.exception.BankUnavailableException;
import com.fdplatform.orchestrator.service.exception.DepositNotFoundException;

/**
 * Turns every failure into the same {@link ErrorResponse} shape.
 *
 * <p>Two rules are enforced here without exception:
 *
 * <ul>
 *   <li>the {@code message} sent to a caller is always written by us, never
 *       taken from an exception or forwarded from the bank;</li>
 *   <li>logs record the exception <em>type</em> and our own stable code, never
 *       the stack trace or message, at anything above DEBUG.</li>
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // ------------------------------------------------------------------
    // 400 - the caller got the request wrong
    // ------------------------------------------------------------------

    /** Body failed bean validation. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException ex) {

        List<FieldViolation> violations = new ArrayList<>();

        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            violations.add(new FieldViolation(fieldError.getField(), fieldError.getDefaultMessage()));
        }
        for (var globalError : ex.getBindingResult().getGlobalErrors()) {
            violations.add(new FieldViolation(globalError.getObjectName(), globalError.getDefaultMessage()));
        }
        violations.sort(Comparator.comparing(FieldViolation::field));

        log.info("request.rejected code=VALIDATION_ERROR fields={}", violations.size());
        return ResponseEntity.badRequest()
                .body(ErrorResponse.validation("Request validation failed.", violations));
    }

    /** Header or path variable constraints failed (Spring 6.1+ method validation). */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleMethodValidation(HandlerMethodValidationException ex) {

        List<FieldViolation> violations = new ArrayList<>();

        ex.getParameterValidationResults().forEach(result -> {
            String name = describeParameter(result.getMethodParameter());
            result.getResolvableErrors().forEach(error ->
                    violations.add(new FieldViolation(name, error.getDefaultMessage())));
        });
        violations.sort(Comparator.comparing(FieldViolation::field));

        log.info("request.rejected code=VALIDATION_ERROR fields={}", violations.size());
        return ResponseEntity.badRequest()
                .body(ErrorResponse.validation("Request validation failed.", violations));
    }

    /** Programmatic validation outside the MVC parameter machinery. */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException ex) {

        List<FieldViolation> violations = new ArrayList<>();
        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            String path = violation.getPropertyPath() == null ? null : violation.getPropertyPath().toString();
            violations.add(new FieldViolation(lastSegment(path), violation.getMessage()));
        }
        violations.sort(Comparator.comparing(FieldViolation::field));

        log.info("request.rejected code=VALIDATION_ERROR fields={}", violations.size());
        return ResponseEntity.badRequest()
                .body(ErrorResponse.validation("Request validation failed.", violations));
    }

    /** A mandatory header such as Idempotency-Key was not sent at all. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ErrorResponse> handleMissingHeader(MissingRequestHeaderException ex) {

        String header = ex.getHeaderName();
        log.info("request.rejected code=MISSING_HEADER header={}", header);

        return ResponseEntity.badRequest().body(new ErrorResponse(
                "MISSING_HEADER",
                "Mandatory header '" + header + "' is missing.",
                null,
                List.of(new FieldViolation(header, "header is required")),
                java.time.Instant.now()));
    }

    /** Body was absent, truncated or not valid JSON. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException ex) {
        log.info("request.rejected code=MALFORMED_REQUEST");
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                "MALFORMED_REQUEST",
                "Request body is missing or is not valid JSON."));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        log.info("request.rejected code=MALFORMED_REQUEST parameter={}", ex.getName());
        return ResponseEntity.badRequest().body(ErrorResponse.of(
                "MALFORMED_REQUEST",
                "Parameter '" + ex.getName() + "' has the wrong type."));
    }

    // ------------------------------------------------------------------
    // 404 / 405 / 415
    // ------------------------------------------------------------------

    @ExceptionHandler(DepositNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleDepositNotFound(DepositNotFoundException ex) {
        log.info("request.rejected code=TRANSACTION_NOT_FOUND ref={}", ex.getTransactionRef());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse.of(
                "TRANSACTION_NOT_FOUND",
                "No deposit exists for the supplied transaction reference.",
                ex.getTransactionRef()));
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ErrorResponse> handleNoHandler(Exception ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ErrorResponse.of(
                "NOT_FOUND", "No endpoint matches this request."));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotAllowed(HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(ErrorResponse.of(
                "METHOD_NOT_ALLOWED", "This HTTP method is not supported on this endpoint."));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(ErrorResponse.of(
                "UNSUPPORTED_MEDIA_TYPE", "Content-Type must be application/json."));
    }

    // ------------------------------------------------------------------
    // Bank side problems
    // ------------------------------------------------------------------

    /** Circuit breaker is open: fail fast and let the bank recover. */
    @ExceptionHandler(CallNotPermittedException.class)
    public ResponseEntity<ErrorResponse> handleCircuitOpen(CallNotPermittedException ex) {
        log.warn("bank.circuit.open breaker={} - rejecting without calling the bank", ex.getCausingCircuitBreakerName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse.of(
                "CIRCUIT_OPEN",
                "The bank is currently unreachable and requests are being rejected to let it recover. "
                        + "Retry shortly with the same Idempotency-Key."));
    }

    /** The bank is down and the deposit provably was not created. */
    @ExceptionHandler(BankUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleBankUnavailable(BankUnavailableException ex) {
        log.warn("bank.unavailable operation={} transport={}", ex.getOperation(), ex.isTransportLevel());
        log.debug("bank.unavailable.detail", ex);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ErrorResponse.of(
                "BANK_UNAVAILABLE",
                "The bank is temporarily unavailable and the deposit was not created. "
                        + "Retry with the same Idempotency-Key."));
    }

    /**
     * A status read timed out. Reached only by {@code GET /v1/deposits/{ref}} -
     * a create that times out is converted to PENDING inside the service.
     */
    @ExceptionHandler(BankTimeoutException.class)
    public ResponseEntity<ErrorResponse> handleBankTimeout(BankTimeoutException ex) {
        log.warn("bank.timeout operation={}", ex.getOperation());
        log.debug("bank.timeout.detail", ex);
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(ErrorResponse.of(
                "BANK_TIMEOUT", "The bank did not respond in time. Please retry."));
    }

    @ExceptionHandler(BankProtocolException.class)
    public ResponseEntity<ErrorResponse> handleBankProtocol(BankProtocolException ex) {
        log.warn("bank.protocolError operation={}", ex.getOperation());
        log.debug("bank.protocolError.detail", ex);
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(ErrorResponse.of(
                "BANK_PROTOCOL_ERROR", "The bank returned an unexpected response."));
    }

    // ------------------------------------------------------------------
    // Everything else
    // ------------------------------------------------------------------

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
        // Type only at WARN; the stack trace is available at DEBUG for operators
        // who have deliberately turned it on.
        log.warn("request.failed code=INTERNAL_ERROR exception={}", ex.getClass().getSimpleName());
        log.debug("request.failed.detail", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ErrorResponse.of(
                "INTERNAL_ERROR", "The request could not be processed."));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /**
     * Names the offending parameter the way the caller sees it: the HTTP header
     * name for a header, the path variable name for a path variable, and only
     * then the Java parameter name.
     */
    private String describeParameter(MethodParameter parameter) {

        RequestHeader header = parameter.getParameterAnnotation(RequestHeader.class);
        if (header != null && !header.name().isEmpty()) {
            return header.name();
        }

        PathVariable pathVariable = parameter.getParameterAnnotation(PathVariable.class);
        if (pathVariable != null && !pathVariable.name().isEmpty()) {
            return pathVariable.name();
        }

        String parameterName = parameter.getParameterName();
        return parameterName != null ? parameterName : "request";
    }

    private String lastSegment(String propertyPath) {
        if (propertyPath == null || propertyPath.isEmpty()) {
            return "request";
        }
        int index = propertyPath.lastIndexOf('.');
        return index < 0 ? propertyPath : propertyPath.substring(index + 1);
    }
}
