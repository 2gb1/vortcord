/*
 * Vencord, a Discord client mod
 * Copyright (c) 2026 Vendicated and contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

import * as DataStore from "@api/DataStore";
import type { Settings } from "@api/Settings";
import { localStorage } from "@utils/localStorage";

declare global {
    interface Window {
        __VORTCORD_MOBILE_CSS__?: string;
        VortcordMobile?: {
            getVersion(): string;
            openExternal(url: string): void;
            vibrate(ms: number): void;
            notifyReady(): void;
            reportError?(msg: string): void;
            checkOtaUpdate(): string;
            applyOtaUpdate(): boolean;
            reloadApp(): void;
            getRamMb(): number;
            setVoiceActive(active: boolean): void;
        };
    }
}

const cssListeners = new Set<(css: string) => void>();
const NOOP = () => { };
const NOOP_ASYNC = async () => { };
const themeStore = DataStore.createStore("VencordThemes", "VencordThemeData");

// On Android WebView, route vortcord's own allowlisted HTTPS fetches through MainActivity's same-origin proxy
// so VIP Access, Broadcast, and Translate work even under Discord's native Content-Security-Policy.
if (typeof window !== "undefined" && typeof window.VortcordMobile?.reportError === "function" && typeof window.fetch === "function") {
    const nativeFetch = window.fetch.bind(window);
    window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => {
        try {
            const rawUrl = typeof input === "string" ? input : input instanceof URL ? input.toString() : input?.url;
            if (
                rawUrl &&
                (!init?.method || init.method.toUpperCase() === "GET") &&
                /^https:\/\/(raw\.githubusercontent\.com|2gb1\.github\.io|translate\.googleapis\.com)\//i.test(rawUrl)
            ) {
                return nativeFetch(`/__vortcord_proxy__?url=${encodeURIComponent(rawUrl)}`, { ...init, mode: "same-origin" });
            }
        } catch { }
        return nativeFetch(input, init);
    }) as typeof window.fetch;
}

function base64ToBytes(b64: string): Uint8Array {
    const bin = atob(b64);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) {
        bytes[i] = bin.charCodeAt(i);
    }
    return bytes;
}

async function mobileGoogleTranslate(text: string, from: string, to: string): Promise<{ ok: true; text: string; } | { ok: false; error: string; }> {
    try {
        const url = "https://translate.googleapis.com/translate_a/single?" + new URLSearchParams({
            client: "gtx",
            sl: from || "auto",
            tl: to || "ar",
            dt: "t",
            q: text,
        });
        const res = await fetch(url);
        if (!res.ok) return { ok: false, error: `HTTP ${res.status}` };
        const data = await res.json();
        if (!Array.isArray(data?.[0])) return { ok: false, error: "Unexpected response" };
        const out = (data[0] as any[]).map(p => p?.[0] ?? "").join("");
        return { ok: true, text: out };
    } catch (err: any) {
        return { ok: false, error: err?.message || String(err) };
    }
}

async function mobileTranscribeGroq(base64Audio: string, apiKey: string, srcLang: string) {
    try {
        if (!apiKey) return { ok: false, error: "Missing Groq API key" };
        const bytes = base64ToBytes(base64Audio);
        if (bytes.length < 800) return { ok: true, skipped: true, text: "" };

        const form = new FormData();
        form.append("file", new Blob([bytes.buffer as ArrayBuffer], { type: "audio/webm" }), "audio.webm");
        form.append("model", "whisper-large-v3-turbo");
        form.append("response_format", "verbose_json");
        form.append("temperature", "0");
        if (srcLang && srcLang !== "auto") form.append("language", srcLang);

        const res = await fetch("https://api.groq.com/openai/v1/audio/transcriptions", {
            method: "POST",
            headers: { Authorization: `Bearer ${apiKey.trim()}` },
            body: form,
        });
        if (!res.ok) return { ok: false, error: `HTTP ${res.status}` };
        const json: any = await res.json();
        const text = String(json?.text ?? "").trim();
        return { ok: true, text, skipped: !text, language: json?.language, model: "whisper-large-v3-turbo" };
    } catch (err: any) {
        return { ok: false, error: err?.message || String(err) };
    }
}

async function mobileGroqSmartTranslate(
    text: string,
    srcName: string,
    targetName: string,
    apiKey: string,
    _context: string[] = [],
    _mode = "incoming",
    style = "natural",
    model = "llama-3.3-70b-versatile"
) {
    try {
        if (!apiKey) return { ok: false, error: "Missing Groq API key" };
        const res = await fetch("https://api.groq.com/openai/v1/chat/completions", {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                Authorization: `Bearer ${apiKey.trim()}`,
            },
            body: JSON.stringify({
                model,
                temperature: style === "literal" ? 0 : 0.1,
                max_tokens: 280,
                messages: [
                    {
                        role: "system",
                        content: `Translate from ${srcName} to ${targetName}. Output ONLY the translation without quotes or notes.`,
                    },
                    { role: "user", content: text },
                ],
            }),
        });
        if (!res.ok) return { ok: false, error: `Groq ${res.status}` };
        const json: any = await res.json();
        const translated = String(json?.choices?.[0]?.message?.content ?? "").trim();
        return translated ? { ok: true, translated } : { ok: false, error: "Empty translation" };
    } catch (err: any) {
        return { ok: false, error: err?.message || String(err) };
    }
}

window.VencordNative = {
    themes: {
        uploadTheme: (fileName: string, fileData: string) => DataStore.set(fileName, fileData, themeStore),
        deleteTheme: (fileName: string) => DataStore.del(fileName, themeStore),
        getThemesList: () => DataStore.entries(themeStore).then(entries =>
            entries.map(([name]) => ({
                fileName: name.toString(),
                name: name.toString().replace(/\.theme\.css$|\.css$/i, ""),
                description: "vortcord Mobile Theme",
                version: "1.0.0",
                author: "vortcord",
            }))
        ),
        getThemeData: (fileName: string) => DataStore.get(fileName, themeStore),
        getSystemValues: async () => ({}),
        openFolder: async () => Promise.reject("Not supported on Android"),
    },

    native: {
        getVersions: () => ({}),
        supportsWindowsMaterial: () => false,
        openExternal: async (url: string) => {
            if (window.VortcordMobile?.openExternal) {
                window.VortcordMobile.openExternal(url);
            } else {
                window.open(url, "_blank", "noopener");
            }
        },
        getRendererCss: async () => window.__VORTCORD_MOBILE_CSS__ || "",
        onRendererCssUpdate: NOOP,
    },

    updater: {
        getRepo: async () => ({ ok: true, value: "https://github.com/2gb1/vortcord" }),
        getUpdates: async () => ({ ok: true, value: [] }),
        update: async () => ({ ok: true, value: false }),
        rebuild: async () => ({ ok: true, value: true }),
    },

    quickCss: {
        get: () => DataStore.get<string>("VencordQuickCss").then(s => s ?? ""),
        set: async (css: string) => {
            await DataStore.set("VencordQuickCss", css);
            cssListeners.forEach(l => l(css));
        },
        addChangeListener(cb) {
            cssListeners.add(cb);
        },
        addThemeChangeListener: NOOP,
        openFile: NOOP_ASYNC,
        openEditor: NOOP_ASYNC,
        getEditorTheme: () => "vs-dark",
    },

    settings: {
        get: () => {
            try {
                return JSON.parse(localStorage.getItem("VencordSettings") || "{}");
            } catch {
                return {};
            }
        },
        set: async (s: Settings) => {
            try {
                localStorage.setItem("VencordSettings", JSON.stringify(s));
            } catch { }
        },
        openFolder: async () => Promise.reject("Not supported on Android"),
    },

    pluginHelpers: {
        TranslateButton: {
            translate: (text: string, from: string, to: string) => mobileGoogleTranslate(text, from, to),
        },
        LiveVoiceTranslator: {
            nativePing: async () => ({ ok: true, version: "3.0.0-android" }),
            warmupGroqNative: async () => ({ ok: true, ms: 0 }),
            transcribeGroqNative: (b64: string, key: string, src: string) => mobileTranscribeGroq(b64, key, src),
            translateGoogleNative: async (text: string, src: string, tgt: string) => {
                const res = await mobileGoogleTranslate(text, src, tgt);
                return res.ok ? { ok: true, translated: res.text } : { ok: false, error: res.error };
            },
            translateGroqSmartNative: mobileGroqSmartTranslate,
        },
        CustomBackground: {
            transcribeGroqNative: (b64: string, key: string, src: string) => mobileTranscribeGroq(b64, key, src),
        },
    } as any,

    csp: {} as any,
};
