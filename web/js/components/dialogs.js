import { el, renderInto } from "../dom.js";

export function createDialogs(dialog) {
    dialog.addEventListener("close", () => dialog.replaceChildren());
    dialog.addEventListener("keydown", (event) => {
        if (event.key !== "Tab" || !dialog.open) {
            return;
        }
        const focusable = [...dialog.querySelectorAll(
            "button:not(:disabled), textarea:not(:disabled), input:not(:disabled), select:not(:disabled), a[href]",
        )];
        if (focusable.length === 0) {
            event.preventDefault();
            return;
        }
        const first = focusable[0];
        const last = focusable[focusable.length - 1];
        if (event.shiftKey && document.activeElement === first) {
            event.preventDefault();
            last.focus();
        } else if (!event.shiftKey && document.activeElement === last) {
            event.preventDefault();
            first.focus();
        }
    });

    function show(title, description, confirmLabel, danger, onConfirm, withReason) {
        if (dialog.open) {
            dialog.close();
        }
        dialog.classList.remove("dialog-wide");
        const error = el("p", { class: "dialog-error", role: "alert", hidden: true });
        let reason = "";
        const input = withReason
            ? el("textarea", {
                name: "reason",
                rows: "3",
                maxlength: "500",
                required: true,
                placeholder: "请输入非空原因",
                "aria-label": "操作原因",
            })
            : null;
        const cancel = el("button", {
            class: "btn btn-secondary",
            type: "button",
            on: { click: () => dialog.close() },
        }, "取消");
        const confirm = el("button", {
            class: danger ? "btn btn-danger" : "btn btn-primary",
            type: "button",
            on: { click: async () => {
                if (input) {
                    const value = input.value.trim();
                    if (!value) {
                        error.textContent = "请填写非空原因。";
                        error.hidden = false;
                        input.focus();
                        return;
                    }
                    reason = value;
                }
                error.hidden = true;
                const result = await onConfirm(withReason ? reason : undefined);
                if (result?.ok) {
                    dialog.close();
                } else {
                    error.textContent = result?.message ?? "操作未成功，请检查当前状态。";
                    error.hidden = false;
                    if (dialog.open) {
                        confirm.disabled = false;
                    }
                }
            } },
        }, confirmLabel);

        renderInto(dialog,
            el("h2", {}, title),
            el("p", { class: "dialog-description" }, description),
            input ? el("label", { class: "field" }, el("span", {}, "原因（必填）"), input) : null,
            error,
            el("div", { class: "dialog-actions" }, cancel, confirm));
        dialog.setAttribute("aria-label", title);
        dialog.showModal();
        if (input) {
            input.focus();
        } else {
            cancel.focus();
        }
    }

    return {
        openDetails({ title, content }) {
            if (dialog.open) {
                dialog.close();
            }
            dialog.classList.add("dialog-wide");
            const close = el("button", {
                class: "btn btn-secondary",
                type: "button",
                on: { click: () => dialog.close() },
            }, "关闭");
            renderInto(dialog,
                el("h2", {}, title),
                content,
                el("div", { class: "dialog-actions" }, close));
            dialog.setAttribute("aria-label", title);
            dialog.showModal();
            close.focus();
        },
        openReason({ title, description, confirmLabel, onConfirm }) {
            show(title, description, confirmLabel, false, onConfirm, true);
        },
        openConfirm({ title, description, confirmLabel, danger = false, onConfirm }) {
            show(title, description, confirmLabel, danger, onConfirm, false);
        },
    };
}
