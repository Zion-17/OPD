package opd.infrastructure.json;

/** 状态文件使用当前程序不支持的 schemaVersion（例如显式状态机之前的 v1）。 */
public final class UnsupportedSchemaVersionException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;
    private final int version;

    public UnsupportedSchemaVersionException(int version) {
        super("不支持的 schemaVersion: " + version + "（当前为 2）");
        this.version = version;
    }

    public int version() {
        return version;
    }
}
