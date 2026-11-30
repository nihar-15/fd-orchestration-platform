package com.fdplatform.orchestrator.api;

import java.net.URI;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.validation.annotation.Validated;

import com.fdplatform.orchestrator.api.dto.DepositRequest;
import com.fdplatform.orchestrator.api.dto.DepositResponse;
import com.fdplatform.orchestrator.api.dto.DepositStatus;
import com.fdplatform.orchestrator.api.dto.ErrorResponse;
import com.fdplatform.orchestrator.service.DepositCommand;
import com.fdplatform.orchestrator.service.DepositOutcome;
import com.fdplatform.orchestrator.service.DepositService;

/**
 * The customer-facing API.
 *
 * <p>Thin on purpose: it validates, delegates, and chooses an HTTP status. All
 * decisions about duplicate prevention and timeout recovery live in
 * {@link DepositService}.
 */
@Validated
@RestController
@RequestMapping("/v1/deposits")
@Tag(name = "Deposits", description = "Customer facing fixed deposit API")
public class DepositController {

    /** Header used by the customer to make a retry recognisable as the same attempt. */
    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    /** Header identifying the calling client; scopes the idempotency key. */
    public static final String CLIENT_ID_HEADER = "X-Client-Id";

    /** Echoes the derived reference so callers can correlate without parsing the body. */
    public static final String TRANSACTION_REF_HEADER = "X-Transaction-Ref";

    private final DepositService depositService;

    public DepositController(DepositService depositService) {
        this.depositService = depositService;
    }

    @PostMapping
    @Operation(
            summary = "Book a fixed deposit",
            description = """
                    Idempotent. The transaction reference is derived from
                    X-Client-Id + Idempotency-Key, so repeating an identical request
                    returns the original outcome instead of creating a second deposit.

                    201 - the deposit was created by this call
                    200 - the deposit already existed (replay), or the bank rejected it
                    202 - the bank has not confirmed yet; retry the same request to resolve
                    """)
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Fixed deposit created"),
            @ApiResponse(responseCode = "200", description = "Replayed result, or business rejection"),
            @ApiResponse(responseCode = "202", description = "Outcome not yet confirmed by the bank"),
            @ApiResponse(responseCode = "400", description = "Validation error or missing mandatory header",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Bank unavailable or circuit breaker open",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<DepositResponse> createDeposit(

            @Parameter(description = "Unique key identifying this booking attempt", required = true,
                    example = "d1f4b4a0-1f1a-4a8e-9f0c-7a2b3c4d5e6f")
            @RequestHeader(IDEMPOTENCY_KEY_HEADER)
            @NotBlank(message = "Idempotency-Key must not be blank")
            @Size(min = 8, max = 128, message = "Idempotency-Key must be 8-128 characters")
            String idempotencyKey,

            @Parameter(description = "Calling client identifier", required = true, example = "retail-app")
            @RequestHeader(CLIENT_ID_HEADER)
            @NotBlank(message = "X-Client-Id must not be blank")
            @Size(min = 3, max = 64, message = "X-Client-Id must be 3-64 characters")
            String clientId,

            @Valid @RequestBody DepositRequest request) {

        DepositOutcome outcome =
                depositService.createDeposit(new DepositCommand(clientId, idempotencyKey, request));

        DepositResponse body = outcome.response();

        ResponseEntity.BodyBuilder builder = ResponseEntity
                .status(resolveStatus(outcome))
                .header(TRANSACTION_REF_HEADER, body.transactionRef());

        if (body.status() == DepositStatus.SUCCESS && outcome.created()) {
            builder.location(URI.create("/v1/deposits/" + body.transactionRef()));
        }

        return builder.body(body);
    }

    @GetMapping("/{transactionRef}")
    @Operation(
            summary = "Look up a deposit",
            description = "Reads the authoritative result straight from the bank. "
                    + "The service keeps no copy of its own.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Deposit found"),
            @ApiResponse(responseCode = "404", description = "Unknown transaction reference",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Bank unavailable or circuit breaker open",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<DepositResponse> getDeposit(

            @Parameter(description = "Reference returned by POST /v1/deposits", example = "FD3f2a8c91b04e7d6a52")
            @PathVariable
            @Pattern(regexp = "^FD[0-9a-fA-F]{18}$",
                    message = "transactionRef must be 'FD' followed by 18 hexadecimal characters")
            String transactionRef) {

        DepositResponse body = depositService.getDeposit(transactionRef);

        return ResponseEntity.ok()
                .header(TRANSACTION_REF_HEADER, body.transactionRef())
                .body(body);
    }

    /**
     * 201 only when this very call created the deposit; a replay is 200 so the
     * caller can tell the two apart. PENDING is 202 because the request has been
     * accepted but has no verdict yet.
     */
    private HttpStatus resolveStatus(DepositOutcome outcome) {
        return switch (outcome.response().status()) {
            case PENDING -> HttpStatus.ACCEPTED;
            case SUCCESS -> outcome.created() ? HttpStatus.CREATED : HttpStatus.OK;
            case FAILED -> HttpStatus.OK;
        };
    }
}
