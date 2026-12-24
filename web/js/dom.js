export function el(tag, properties = {}, ...children) {
    const node = document.createElement(tag);
    for (const [name, value] of Object.entries(properties)) {
        if (value === null || value === undefined || value === false) {
            continue;
        }
        if (name === "text") {
            node.textContent = String(value);
        } else if (name === "class") {
            node.className = value;
        } else if (name === "data") {
            Object.assign(node.dataset, value);
        } else if (name === "on") {
            for (const [event, handler] of Object.entries(value)) {
                node.addEventListener(event, handler);
            }
        } else if (name in node) {
            node[name] = value;
        } else {
            node.setAttribute(name, value === true ? "" : String(value));
        }
    }
    for (const child of children.flat(Infinity)) {
        if (child === null || child === undefined || child === false) {
            continue;
        }
        node.append(child instanceof Node ? child : document.createTextNode(String(child)));
    }
    return node;
}

export function renderInto(container, ...children) {
    container.replaceChildren(...children.flat(Infinity).filter(Boolean));
}

export function empty(message, detail = "") {
    return el("div", { class: "empty-state" },
        el("p", { class: "empty-title" }, message),
        detail ? el("p", { class: "empty-detail" }, detail) : null);
}

export function localInputToIso(value) {
    if (value.length === 16) {
        return `${value}:00+08:00`;
    }
    if (value.length === 19) {
        return `${value}+08:00`;
    }
    return value;
}
