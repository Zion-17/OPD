package opd.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import opd.application.OpdService;
import opd.domain.model.AppState;
import opd.domain.model.Sex;
import opd.domain.rules.OpdError;
import opd.domain.rules.OpdException;
import opd.infrastructure.json.Json;
import opd.infrastructure.json.StateCodec;

public final class ApiHandler implements HttpHandler {
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final List<String> VISIT_SUFFIXES = List.of(
            "/priority/restore-auto",
            "/call-again",
            "/check-in",
            "/no-show",
            "/hold",
            "/recall",
            "/priority",
            "/complete",
            "/requeue",
            "/cancel",
            "/start",
            "/call");

    private final OpdService service;
    private final Set<String> allowedOrigins;

    public ApiHandler(OpdService service, int port) {
        this.service = Objects.requireNonNull(service, "service");
        this.allowedOrigins = port == 80
                ? Set.of(
                        "http://127.0.0.1",
                        "http://localhost",
                        "http://127.0.0.1:80",
                        "http://localhost:80")
                : Set.of(
                        "http://127.0.0.1:" + port,
                        "http://localhost:" + port);
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            ApiReply reply;
            try {
                checkOrigin(exchange);
                reply = route(exchange);
            } catch (HttpProblem problem) {
                reply = error(problem.status, problem.code, problem.getMessage(), problem.field);
            } catch (OpdException exception) {
                reply = error(
                        statusFor(exception.code()),
                        exception.code().name(),
                        exception.getMessage(),
                        exception.field());
            } catch (IOException exception) {
                reply = error(500, "INTERNAL_ERROR", "读取请求失败", null);
            } catch (RuntimeException exception) {
                System.err.println("API internal error: " + exception);
                reply = error(500, "INTERNAL_ERROR", "服务器内部错误", null);
            }
            if (reply.status == 405) {
                String allowed = allowedMethodFor(exchange.getRequestURI().getPath());
                if (allowed != null) {
                    exchange.getResponseHeaders().set("Allow", allowed);
                }
            }
            write(exchange, reply.status, reply.body);
        } finally {
            exchange.close();
        }
    }

    private ApiReply route(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();

        if ("/api/health".equals(path)) {
            requireMethod(method, "GET");
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            body.put("data", Map.of("status", "UP"));
            return new ApiReply(200, body);
        }
        if ("/api/state".equals(path)) {
            requireMethod(method, "GET");
            return okState(service.state());
        }
        if ("/api/registrations".equals(path)) {
            requireMethod(method, "POST");
            return register(readJsonObject(exchange));
        }
        if ("/api/clock".equals(path)) {
            requireMethod(method, "PUT");
            return setClock(readJsonObject(exchange));
        }
        if ("/api/clock/advance".equals(path)) {
            requireMethod(method, "POST");
            return advanceClock(readJsonObject(exchange));
        }
        if ("/api/clock/restore".equals(path)) {
            requireMethod(method, "POST");
            return restoreClock(readJsonObject(exchange));
        }
        if ("/api/operator".equals(path)) {
            requireMethod(method, "PUT");
            return setOperator(readJsonObject(exchange));
        }
        if ("/api/demo/example".equals(path)) {
            requireMethod(method, "POST");
            return loadExample(readJsonObject(exchange));
        }
        if ("/api/demo/reset".equals(path)) {
            requireMethod(method, "POST");
            return reset(readJsonObject(exchange));
        }
        if (path.startsWith("/api/visits/")) {
            return visitAction(exchange, path, method);
        }
        throw problem(404, "NOT_FOUND", "接口不存在", null);
    }

    private ApiReply register(Map<String, Object> body) {
        int revision = expectedRevision(body);
        service.assertRevision(revision);

        String patientId = null;
        if (body.get("patientId") != null) {
            patientId = text(body.get("patientId"), "patientId");
        }
        OpdService.NewPatient newPatient = null;
        if (body.get("newPatient") != null) {
            Map<String, Object> value = object(body.get("newPatient"), "newPatient");
            String name = value.get("name") == null ? null : text(value.get("name"), "name");
            Sex sex = null;
            if (value.get("sex") != null) {
                String rawSex = text(value.get("sex"), "sex");
                try {
                    sex = Sex.valueOf(rawSex);
                } catch (IllegalArgumentException error) {
                    throw validation("sex", "不支持的性别");
                }
            }
            LocalDate birthDate = null;
            if (value.get("birthDate") != null) {
                String rawDate = text(value.get("birthDate"), "birthDate");
                if (!rawDate.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                    throw validation("birthDate", "出生日期必须为 YYYY-MM-DD");
                }
                try {
                    birthDate = LocalDate.parse(rawDate);
                } catch (DateTimeParseException error) {
                    throw validation("birthDate", "出生日期必须为 YYYY-MM-DD");
                }
            }
            newPatient = new OpdService.NewPatient(name, sex, birthDate);
        }
        ZonedDateTime plannedAt = optionalTime(body.get("plannedAt"), "plannedAt");
        return okState(service.register(patientId, newPatient, plannedAt, revision));
    }

    private ApiReply visitAction(
            HttpExchange exchange,
            String path,
            String method
    ) throws IOException {
        String tail = path.substring("/api/visits/".length());
        String action = null;
        String visitId = null;
        for (String suffix : VISIT_SUFFIXES) {
            if (tail.endsWith(suffix) && tail.length() > suffix.length()) {
                String candidateId = tail.substring(0, tail.length() - suffix.length());
                if (!candidateId.contains("/")) {
                    visitId = candidateId;
                    action = suffix.substring(1);
                    break;
                }
            }
        }
        if (action == null) {
            throw problem(404, "NOT_FOUND", "接口不存在", null);
        }
        requireMethod(method, "POST");
        Map<String, Object> body = readJsonObject(exchange);
        int revision = expectedRevision(body);
        service.assertRevision(revision);

        return switch (action) {
            case "check-in" -> okState(service.checkIn(visitId, revision));
            case "hold" -> okState(service.hold(visitId, revision));
            case "recall" -> okState(service.recall(visitId, revision));
            case "call" -> okState(service.call(visitId, revision));
            case "call-again" -> okState(service.reCall(visitId, revision));
            case "start" -> okState(service.startConsultation(visitId, revision));
            case "no-show" -> okState(service.noShow(visitId, revision));
            case "requeue" -> okState(service.requeue(visitId, revision));
            case "cancel" -> {
                String reason = nullableText(body.get("reason"), "reason");
                yield okState(service.cancel(visitId, reason, revision));
            }
            case "complete" -> okState(service.complete(visitId, revision));
            case "priority" -> {
                boolean priority = requiredBoolean(body, "priority");
                String reason = nullableText(body.get("reason"), "reason");
                yield okState(service.changePriority(visitId, priority, reason, revision));
            }
            case "priority/restore-auto" -> {
                String reason = nullableText(body.get("reason"), "reason");
                yield okState(service.restoreAuto(visitId, reason, revision));
            }
            default -> throw problem(404, "NOT_FOUND", "接口不存在", null);
        };
    }

    private ApiReply setClock(Map<String, Object> body) {
        int revision = expectedRevision(body);
        service.assertRevision(revision);
        ZonedDateTime now = requiredTime(body.get("now"), "now");
        return okState(service.setClock(now, revision));
    }

    private ApiReply advanceClock(Map<String, Object> body) {
        int revision = expectedRevision(body);
        service.assertRevision(revision);
        long seconds = requiredLong(body.get("seconds"), "seconds");
        return okState(service.advanceClock(seconds, revision));
    }

    private ApiReply restoreClock(Map<String, Object> body) {
        int revision = expectedRevision(body);
        service.assertRevision(revision);
        return okState(service.restoreClock(revision));
    }

    private ApiReply setOperator(Map<String, Object> body) {
        int revision = expectedRevision(body);
        service.assertRevision(revision);
        String name = nullableText(body.get("name"), "name");
        return okState(service.setOperator(name, revision));
    }

    private ApiReply loadExample(Map<String, Object> body) {
        int revision = expectedRevision(body);
        service.assertRevision(revision);
        return okState(service.loadExample(revision));
    }

    private ApiReply reset(Map<String, Object> body) {
        int revision = expectedRevision(body);
        service.assertRevision(revision);
        boolean confirm = Boolean.TRUE.equals(body.get("confirm"));
        return okState(service.reset(confirm, revision));
    }

    private ApiReply okState(AppState state) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("state", StateCodec.toSnapshot(state));
        return new ApiReply(200, body);
    }

    private static ApiReply error(int status, String code, String message, String field) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("message", message);
        if (field != null) {
            payload.put("field", field);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error", payload);
        return new ApiReply(status, body);
    }

    private void checkOrigin(HttpExchange exchange) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !allowedOrigins.contains(origin)) {
            throw problem(400, "VALIDATION_ERROR", "仅允许同源本机请求", "origin");
        }
    }

    private Map<String, Object> readJsonObject(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null
                || !"application/json".equals(contentType.split(";", 2)[0]
                        .trim().toLowerCase(Locale.ROOT))) {
            throw problem(415, "UNSUPPORTED_MEDIA_TYPE", "写请求必须使用 application/json", null);
        }
        String declared = exchange.getRequestHeaders().getFirst("Content-Length");
        if (declared != null) {
            try {
                if (Long.parseLong(declared) > MAX_BODY_BYTES) {
                    throw tooLarge();
                }
            } catch (NumberFormatException ignored) {
                // A malformed length is left to the bounded read below.
            }
        }
        byte[] raw;
        try (InputStream input = exchange.getRequestBody()) {
            raw = input.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (raw.length > MAX_BODY_BYTES) {
            throw tooLarge();
        }
        if (raw.length == 0) {
            throw problem(400, "INVALID_JSON", "请求体不能为空", null);
        }
        String decoded;
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            decoded = decoder.decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException error) {
            throw problem(400, "INVALID_JSON", "请求体必须使用合法的 UTF-8 编码", null);
        }
        Object parsed;
        try {
            parsed = Json.parse(decoded);
        } catch (IllegalArgumentException error) {
            throw problem(400, "INVALID_JSON", "请求体不是合法 JSON", null);
        }
        if (!(parsed instanceof Map<?, ?>)) {
            throw problem(400, "INVALID_JSON", "请求体必须是 JSON 对象", null);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> object = (Map<String, Object>) parsed;
        return object;
    }

    private static int expectedRevision(Map<String, Object> body) {
        Object value = body.get("expectedRevision");
        if (value instanceof Long number
                && number >= Integer.MIN_VALUE
                && number <= Integer.MAX_VALUE) {
            return number.intValue();
        }
        if (value instanceof Integer number) {
            return number;
        }
        throw new OpdException(
                OpdError.REVISION_CONFLICT,
                "expectedRevision 缺失或不是整数");
    }

    private static String nullableText(Object value, String field) {
        if (value == null) {
            return null;
        }
        return text(value, field);
    }

    private static String text(Object value, String field) {
        if (value instanceof String result) {
            return result;
        }
        throw validation(field, field + " 必须是字符串");
    }

    private static boolean requiredBoolean(Map<String, Object> body, String field) {
        Object value = body.get(field);
        if (value instanceof Boolean result) {
            return result;
        }
        throw validation(field, field + " 必须是布尔值");
    }

    private static long requiredLong(Object value, String field) {
        if (value instanceof Long number) {
            return number;
        }
        if (value instanceof Integer number) {
            return number;
        }
        throw validation(field, field + " 必须是整数");
    }

    private static Map<String, Object> object(Object value, String field) {
        if (value instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) map;
            return result;
        }
        throw validation(field, field + " 必须是对象");
    }

    private static ZonedDateTime requiredTime(Object value, String field) {
        return parseTime(value, field);
    }

    private static ZonedDateTime optionalTime(Object value, String field) {
        return value == null ? null : parseTime(value, field);
    }

    private static ZonedDateTime parseTime(Object value, String field) {
        String raw = text(value, field);
        try {
            return ZonedDateTime.parse(raw, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        } catch (DateTimeParseException error) {
            throw validation(field, field + " 必须是带偏移的 ISO-8601 时刻");
        }
    }

    private static OpdException validation(String field, String message) {
        return new OpdException(OpdError.VALIDATION_ERROR, message, field);
    }

    private static void requireMethod(String actual, String expected) {
        if (!expected.equals(actual)) {
            throw problem(405, "METHOD_NOT_ALLOWED", "仅支持 " + expected, null);
        }
    }

    private static String allowedMethodFor(String path) {
        if ("/api/health".equals(path) || "/api/state".equals(path)) {
            return "GET";
        }
        if ("/api/clock".equals(path) || "/api/operator".equals(path)) {
            return "PUT";
        }
        if ("/api/registrations".equals(path)
                || "/api/clock/advance".equals(path)
                || "/api/demo/example".equals(path)
                || "/api/demo/reset".equals(path)
                || path.startsWith("/api/visits/")) {
            return "POST";
        }
        return null;
    }

    private static HttpProblem tooLarge() {
        return problem(413, "PAYLOAD_TOO_LARGE", "请求体不能超过 256 KiB", null);
    }

    private static HttpProblem problem(int status, String code, String message, String field) {
        return new HttpProblem(status, code, message, field);
    }

    private static int statusFor(OpdError code) {
        return switch (code) {
            case VALIDATION_ERROR, REASON_REQUIRED, RESET_CONFIRM_REQUIRED -> 400;
            case VISIT_NOT_FOUND -> 404;
            case REVISION_CONFLICT, DUPLICATE_ACTIVE_VISIT, ACTION_NOT_ALLOWED,
                    PRIORITY_UNCHANGED, NO_MANUAL_OVERRIDE -> 409;
        };
    }

    private static void write(
            HttpExchange exchange,
            int status,
            Map<String, Object> body
    ) throws IOException {
        byte[] bytes = Json.stringify(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private record ApiReply(int status, Map<String, Object> body) {
    }

    private static final class HttpProblem extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;
        private final String code;
        private final String field;

        private HttpProblem(int status, String code, String message, String field) {
            super(message);
            this.status = status;
            this.code = code;
            this.field = field;
        }
    }
}
