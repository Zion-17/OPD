package opd.infrastructure.json;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Json {
    private Json() {
    }

    public static String stringify(Object value) {
        StringBuilder output = new StringBuilder();
        write(value, output);
        return output.toString();
    }

    public static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("JSON 不能为空");
        }
        return new Parser(text).parseDocument();
    }

    private static void write(Object value, StringBuilder output) {
        if (value == null) {
            output.append("null");
        } else if (value instanceof String text) {
            writeString(text, output);
        } else if (value instanceof Boolean) {
            output.append(value);
        } else if (value instanceof Number number) {
            if (number instanceof Double || number instanceof Float) {
                double numeric = number.doubleValue();
                if (!Double.isFinite(numeric)) {
                    throw new IllegalArgumentException("JSON 不支持非有限数字");
                }
            }
            output.append(number);
        } else if (value instanceof Map<?, ?> map) {
            output.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("JSON 对象键必须是字符串");
                }
                if (!first) {
                    output.append(',');
                }
                writeString(key, output);
                output.append(':');
                write(entry.getValue(), output);
                first = false;
            }
            output.append('}');
        } else if (value instanceof List<?> list) {
            output.append('[');
            for (int index = 0; index < list.size(); index++) {
                if (index > 0) {
                    output.append(',');
                }
                write(list.get(index), output);
            }
            output.append(']');
        } else {
            throw new IllegalArgumentException(
                    "不支持序列化为 JSON 的类型: " + value.getClass().getName());
        }
    }

    private static void writeString(String text, StringBuilder output) {
        output.append('"');
        for (int index = 0; index < text.length(); index++) {
            char value = text.charAt(index);
            switch (value) {
                case '"' -> output.append("\\\"");
                case '\\' -> output.append("\\\\");
                case '\b' -> output.append("\\b");
                case '\f' -> output.append("\\f");
                case '\n' -> output.append("\\n");
                case '\r' -> output.append("\\r");
                case '\t' -> output.append("\\t");
                default -> {
                    if (value < 0x20 || Character.isSurrogate(value)) {
                        output.append(String.format("\\u%04x", (int) value));
                    } else {
                        output.append(value);
                    }
                }
            }
        }
        output.append('"');
    }

    private static final class Parser {
        private static final int MAX_DEPTH = 256;

        private final String text;
        private int position;
        private int depth;

        private Parser(String text) {
            this.text = text;
        }

        private Object parseDocument() {
            Object value = readValue();
            skipWhitespace();
            if (position != text.length()) {
                throw error("JSON 末尾存在多余内容");
            }
            return value;
        }

        private Object readValue() {
            skipWhitespace();
            if (position >= text.length()) {
                throw error("JSON 意外结束");
            }
            char value = text.charAt(position);
            return switch (value) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> readLiteral("true", Boolean.TRUE);
                case 'f' -> readLiteral("false", Boolean.FALSE);
                case 'n' -> readLiteral("null", null);
                default -> {
                    if (value == '-' || (value >= '0' && value <= '9')) {
                        yield readNumber();
                    }
                    throw error("无法识别的 JSON 值");
                }
            };
        }

        private Map<String, Object> readObject() {
            enter();
            position++;
            Map<String, Object> result = new LinkedHashMap<>();
            skipWhitespace();
            if (consume('}')) {
                leave();
                return result;
            }
            while (true) {
                skipWhitespace();
                if (position >= text.length() || text.charAt(position) != '"') {
                    throw error("JSON 对象的键必须是字符串");
                }
                String key = readString();
                skipWhitespace();
                expect(':');
                Object value = readValue();
                if (result.containsKey(key)) {
                    throw error("JSON 对象存在重复键: " + key);
                }
                result.put(key, value);
                skipWhitespace();
                if (consume('}')) {
                    leave();
                    return result;
                }
                expect(',');
            }
        }

        private List<Object> readArray() {
            enter();
            position++;
            List<Object> result = new ArrayList<>();
            skipWhitespace();
            if (consume(']')) {
                leave();
                return result;
            }
            while (true) {
                result.add(readValue());
                skipWhitespace();
                if (consume(']')) {
                    leave();
                    return result;
                }
                expect(',');
            }
        }

        private String readString() {
            expect('"');
            StringBuilder result = new StringBuilder();
            while (position < text.length()) {
                char value = text.charAt(position++);
                if (value == '"') {
                    return result.toString();
                }
                if (value == '\\') {
                    if (position >= text.length()) {
                        throw error("JSON 转义序列不完整");
                    }
                    char escaped = text.charAt(position++);
                    switch (escaped) {
                        case '"' -> result.append('"');
                        case '\\' -> result.append('\\');
                        case '/' -> result.append('/');
                        case 'b' -> result.append('\b');
                        case 'f' -> result.append('\f');
                        case 'n' -> result.append('\n');
                        case 'r' -> result.append('\r');
                        case 't' -> result.append('\t');
                        case 'u' -> result.append(readUnicodeEscape());
                        default -> throw error("不支持的 JSON 转义字符: \\" + escaped);
                    }
                } else if (value < 0x20) {
                    throw error("JSON 字符串包含未转义的控制字符");
                } else {
                    result.append(value);
                }
            }
            throw error("JSON 字符串没有结束引号");
        }

        private char readUnicodeEscape() {
            if (position + 4 > text.length()) {
                throw error("JSON Unicode 转义不足 4 位");
            }
            int value = 0;
            for (int index = 0; index < 4; index++) {
                char digit = text.charAt(position++);
                int numeric = hexValue(digit);
                if (numeric < 0) {
                    throw error("JSON Unicode 转义包含非十六进制字符");
                }
                value = (value << 4) | numeric;
            }
            return (char) value;
        }

        private static int hexValue(char digit) {
            if (digit >= '0' && digit <= '9') {
                return digit - '0';
            }
            if (digit >= 'a' && digit <= 'f') {
                return digit - 'a' + 10;
            }
            if (digit >= 'A' && digit <= 'F') {
                return digit - 'A' + 10;
            }
            return -1;
        }

        private Object readLiteral(String literal, Object value) {
            if (!text.startsWith(literal, position)) {
                throw error("无法识别的 JSON 字面量");
            }
            position += literal.length();
            return value;
        }

        private Number readNumber() {
            int start = position;
            if (consume('-') && position >= text.length()) {
                throw error("JSON 数字不完整");
            }
            if (consume('0')) {
                if (position < text.length() && isDigit(text.charAt(position))) {
                    throw error("JSON 数字不能有前导零");
                }
            } else if (position < text.length() && text.charAt(position) >= '1'
                    && text.charAt(position) <= '9') {
                while (position < text.length() && isDigit(text.charAt(position))) {
                    position++;
                }
            } else {
                throw error("JSON 数字整数部分无效");
            }

            boolean decimal = false;
            if (consume('.')) {
                decimal = true;
                int digits = consumeDigits();
                if (digits == 0) {
                    throw error("JSON 数字小数部分为空");
                }
            }
            if (position < text.length()
                    && (text.charAt(position) == 'e' || text.charAt(position) == 'E')) {
                decimal = true;
                position++;
                if (position < text.length()
                        && (text.charAt(position) == '+' || text.charAt(position) == '-')) {
                    position++;
                }
                int digits = consumeDigits();
                if (digits == 0) {
                    throw error("JSON 数字指数部分为空");
                }
            }

            String token = text.substring(start, position);
            if (!decimal) {
                try {
                    return Long.parseLong(token);
                } catch (NumberFormatException ignored) {
                    // Fall through to a precise decimal for integers larger than long.
                }
            }
            try {
                return new BigDecimal(token);
            } catch (NumberFormatException error) {
                throw error("JSON 数字格式无效");
            }
        }

        private int consumeDigits() {
            int start = position;
            while (position < text.length() && isDigit(text.charAt(position))) {
                position++;
            }
            return position - start;
        }

        private void enter() {
            depth++;
            if (depth > MAX_DEPTH) {
                throw error("JSON 嵌套过深");
            }
        }

        private void leave() {
            depth--;
        }

        private void skipWhitespace() {
            while (position < text.length()) {
                char value = text.charAt(position);
                if (value == ' ' || value == '\t' || value == '\n' || value == '\r') {
                    position++;
                } else {
                    break;
                }
            }
        }

        private boolean consume(char expected) {
            if (position < text.length() && text.charAt(position) == expected) {
                position++;
                return true;
            }
            return false;
        }

        private void expect(char expected) {
            if (!consume(expected)) {
                throw error("期望字符 '" + expected + "'");
            }
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException("JSON 第 " + position + " 个字符: " + message);
        }

        private static boolean isDigit(char value) {
            return value >= '0' && value <= '9';
        }
    }
}
