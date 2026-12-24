package opd.domain.rules;

import java.util.Objects;

public final class OpdException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final OpdError code;
    private final String field;

    public OpdException(OpdError code, String message) {
        this(code, message, null);
    }

    public OpdException(OpdError code, String message, String field) {
        super(message);
        this.code = Objects.requireNonNull(code, "code");
        this.field = field;
    }

    public OpdError code() {
        return code;
    }

    public String field() {
        return field;
    }
}
