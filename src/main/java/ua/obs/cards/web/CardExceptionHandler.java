package ua.obs.cards.web;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import ua.obs.cards.domain.CardProblem;

@RestControllerAdvice
public final class CardExceptionHandler {
    public record Error(String code) { }
    @ExceptionHandler(CardProblem.class)
    public ResponseEntity<Error> problem(CardProblem problem) { return response(problem.httpStatus(), problem.code()); }
    @ExceptionHandler({HttpMessageNotReadableException.class, ServletRequestBindingException.class,
            MethodArgumentTypeMismatchException.class, org.springframework.web.bind.MethodArgumentNotValidException.class})
    public ResponseEntity<Error> invalid(Exception exception) { return response(400, "INVALID_REQUEST"); }
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Error> conflict(Exception exception) { return response(409, "CARD_DATA_CONFLICT"); }
    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<Error> lock(Exception exception) { return response(503, "CARD_BUSY"); }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Error> unexpected(Exception exception) { return response(500, "CARD_SERVICE_FAILURE"); }
    private static ResponseEntity<Error> response(int status, String code) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(new Error(code));
    }
}
