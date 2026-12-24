package opd.domain.model;

public enum QueueCategory {
    // Declaration order is retained for stable iteration; final-order grouping is explicit in QueueEngine.
    PRIORITY_FIRST(1),
    STANDARD_FIRST(3),
    PRIORITY_RETURN(2),
    STANDARD_RETURN(4);

    private final int prefix;

    QueueCategory(int prefix) {
        this.prefix = prefix;
    }

    public int prefix() {
        return prefix;
    }

    public static QueueCategory of(boolean priority, boolean returning) {
        if (priority) {
            return returning ? PRIORITY_RETURN : PRIORITY_FIRST;
        }
        return returning ? STANDARD_RETURN : STANDARD_FIRST;
    }
}
