package ua.obs.cards.domain;

public final class CardProblem extends RuntimeException {
    private final int httpStatus;
    private final String code;
    public CardProblem(int httpStatus, String code) {
        super(code);
        this.httpStatus = httpStatus;
        this.code = code;
    }
    public int httpStatus() { return httpStatus; }
    public String code() { return code; }
}
