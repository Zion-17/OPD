export class ApiError extends Error {
    constructor(code, message, field = null, status = 0) {
        super(message);
        this.name = "ApiError";
        this.code = code;
        this.field = field;
        this.status = status;
    }
}

async function parse(response) {
    let payload;
    try {
        payload = await response.json();
    } catch {
        throw new ApiError("INVALID_RESPONSE", "服务器返回了无法解析的响应", null, response.status);
    }
    if (!response.ok || payload?.ok !== true) {
        const error = payload?.error ?? {};
        throw new ApiError(
            error.code ?? "REQUEST_FAILED",
            error.message ?? "请求失败",
            error.field ?? null,
            response.status,
        );
    }
    return payload;
}

async function send(url, options) {
    let response;
    try {
        response = await fetch(url, { cache: "no-store", ...options });
    } catch {
        throw new ApiError("NETWORK_ERROR", "无法连接本机服务，请确认程序仍在运行", null, 0);
    }
    return parse(response);
}

async function state() {
    const payload = await send("/api/state", {
        method: "GET",
        headers: { Accept: "application/json" },
    });
    return payload.state;
}

async function write(path, method, expectedRevision, body = {}) {
    const payload = await send(path, {
        method,
        headers: {
            Accept: "application/json",
            "Content-Type": "application/json",
        },
        body: JSON.stringify({ ...body, expectedRevision }),
    });
    return payload.state;
}

function visitAction(id, action, expectedRevision, body = {}) {
    return write(
        `/api/visits/${encodeURIComponent(id)}/${action}`,
        "POST",
        expectedRevision,
        body,
    );
}

export const api = {
    state,
    register(payload, expectedRevision) {
        return write("/api/registrations", "POST", expectedRevision, payload);
    },
    checkIn(id, expectedRevision) {
        return visitAction(id, "check-in", expectedRevision);
    },
    hold(id, expectedRevision) {
        return visitAction(id, "hold", expectedRevision);
    },
    recall(id, expectedRevision) {
        return visitAction(id, "recall", expectedRevision);
    },
    call(id, expectedRevision) {
        return visitAction(id, "call", expectedRevision);
    },
    reCall(id, expectedRevision) {
        return visitAction(id, "call-again", expectedRevision);
    },
    startConsultation(id, expectedRevision) {
        return visitAction(id, "start", expectedRevision);
    },
    noShow(id, expectedRevision) {
        return visitAction(id, "no-show", expectedRevision);
    },
    requeue(id, expectedRevision) {
        return visitAction(id, "requeue", expectedRevision);
    },
    cancel(id, reason, expectedRevision) {
        return visitAction(id, "cancel", expectedRevision, { reason });
    },
    complete(id, expectedRevision) {
        return visitAction(id, "complete", expectedRevision);
    },
    changePriority(id, priority, reason, expectedRevision) {
        return visitAction(id, "priority", expectedRevision, { priority, reason });
    },
    restoreAuto(id, reason, expectedRevision) {
        return visitAction(id, "priority/restore-auto", expectedRevision, { reason });
    },
    setClock(now, expectedRevision) {
        return write("/api/clock", "PUT", expectedRevision, { now });
    },
    advanceClock(seconds, expectedRevision) {
        return write("/api/clock/advance", "POST", expectedRevision, { seconds });
    },
    restoreClock(expectedRevision) {
        return write("/api/clock/restore", "POST", expectedRevision);
    },
    setOperator(name, expectedRevision) {
        return write("/api/operator", "PUT", expectedRevision, { name });
    },
    loadExample(expectedRevision) {
        return write("/api/demo/example", "POST", expectedRevision);
    },
    reset(expectedRevision) {
        return write("/api/demo/reset", "POST", expectedRevision, { confirm: true });
    },
};
