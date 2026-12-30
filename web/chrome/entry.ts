/*
 * Vencord, a Discord client mod
 * Copyright (c) 2026 Vendicated and contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

import "./nativeStub";

export * from "../../src/Vencord";

function injectWebCss() {
    if (typeof document === "undefined") return;
    const css = (window as any).__VORTCORD_MOBILE_CSS__;
    if (!css || document.getElementById("vortcord-web-core-css")) return;
    const style = document.createElement("style");
    style.id = "vortcord-web-core-css";
    style.textContent = String(css);
    (document.head || document.documentElement).appendChild(style);
}

if (typeof document !== "undefined") {
    if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", injectWebCss, { once: true });
    } else {
        injectWebCss();
    }
}
