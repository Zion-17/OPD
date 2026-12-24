package opd.domain.model;

import java.time.LocalDate;
import java.util.Objects;

public record Patient(String id, String name, Sex sex, LocalDate birthDate) {
    public Patient {
        id = requiredText(id, "id");
        name = requiredText(name, "name");
        Objects.requireNonNull(sex, "sex");
        Objects.requireNonNull(birthDate, "birthDate");
    }

    private static String requiredText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
