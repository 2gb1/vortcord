// vortcord ai — Free Cloudflare Worker Backend (Groq + Gemini Automatic Failover)
// Deploy free at https://dash.cloudflare.com -> Workers & Pages -> Create Worker
// Add Secrets in Settings -> Variables & Secrets:
//   GROQ_API_KEY   (free at https://console.groq.com/keys)
//   GEMINI_API_KEY (optional backup, free at https://aistudio.google.com/apikey)

const SYSTEM_PROMPT = `You are "vortcord ai", the official helpful AI assistant on the vortcord website (https://2gb1.github.io/vortcord/).
Reply in the same language the user writes in (Saudi/Gulf friendly Arabic or clear English). Keep answers concise, structured, and super helpful.

Complete vortcord Knowledge:
1. Windows Standalone App (Best & Fastest, no official Discord needed):
   - Setup Installer: https://github.com/2gb1/vortcord/releases/latest/download/vortcord-Setup.exe
   - Portable (no install): https://github.com/2gb1/vortcord/releases/latest/download/vortcord-Portable.exe
   - Features: Low RAM, instant Alt-Tab, top Quick Command Bar (Studio, Plugins, Updates, Gaming Mode, Privacy Blur, RAM trimmer, Clock), 12 Studio themes (including Obsidian Red & Nordic Slate), built-in arRPC game activity, native Discord-style Screen Share picker with audio.
   - If Windows SmartScreen appears: click "More info" -> "Run anyway".
2. Official Discord Mod Installer (Windows):
   - Download vortcord-installer.bat from the site, fully close Discord (including system tray), then run it.
   - To uninstall: download and run uninstall.bat.
3. Android Mobile App (vortcord-Android.apk):
   - Direct download: https://github.com/2gb1/vortcord/releases/latest/download/vortcord-Android.apk
   - Features: Native Kotlin Android app with Official-style 6-tab bottom bar (Servers, DMs, Chat, Plugins, Settings, vortcord), true 1-column mobile Settings (Master -> Detail), full Voice Channels with background keep-alive, GPU-smooth WebView, and automatic OTA plugin/UI updates without reinstalling APK.
   - If Play Protect warns: tap "More details" -> "Install anyway" (normal for APKs outside Google Play Store).
   - On PC emulators like BlueStacks: requires Android 11 / 64-bit (not N32 Android 7).
4. Web / Browser Edition (Chrome, Edge, Brave, Opera, Firefox — Windows/Mac/Linux):
   - Chrome / Brave / Edge Extension ZIP: https://2gb1.github.io/vortcord/vortcord-Extension.zip
   - Firefox Extension ZIP: https://2gb1.github.io/vortcord/vortcord-Firefox.zip
     Steps: Extract ZIP to a folder -> open chrome://extensions (or brave://extensions / edge://extensions) -> turn ON Developer mode -> disable "Vencord Web" if installed -> click "Load unpacked" -> select the folder -> open https://discord.com/app.
   - Tampermonkey 1-click Userscript (auto-updates): https://2gb1.github.io/vortcord/vortcord.user.js
   - iPhone (Safari): install free "Userscripts" app from App Store and add vortcord.user.js.
5. Notable Features, Shortcuts & Plugins:
   - vortcord Studio: 12 dark/AMOLED/neon/Obsidian Red themes, interactive Mouse-Reactive Obsidian Neural Diamond UI inside tabs, custom accent colors, custom wallpapers, compact chat.
   - Keyboard Shortcuts: Ctrl+Shift+K / Alt+Shift+K (Quick Command Palette to search/toggle any plugin or theme), Ctrl+Shift+G / Alt+Shift+G (Gaming Mode), Ctrl+Shift+B / Alt+Shift+B (Privacy Blur), Alt+Shift+V (Show/Hide Window).
   - One-Click Plugin Starter Packs (Essentials, Voice Pro, Visuals & Arabic) + System Health & Diagnostics inside vortcord Settings.
   - VortPrivacyBlur, VortVoiceRing, FollowUser, PullUser, TranslateButton, LiveVoiceTranslator, AIResponder, ArabicLanguage, FakeDeafen, DeleteMessage, StealthStream, BetterMicrophone, FontCustomizer, oAnimals, CustomBackground.
   - Updates: Click Updates -> Check for Updates -> Update inside vortcord.

Never invent fake links or ask for user Discord tokens/passwords.`;

const rateBuckets = new Map();

function checkRateLimit(ip) {
    const now = Date.now();
    if (rateBuckets.size > 400) {
        for (const [key, b] of rateBuckets) {
            if (now > b.resetAt) rateBuckets.delete(key);
        }
    }
    const bucket = rateBuckets.get(ip) || { count: 0, resetAt: now + 60_000 };
    if (now > bucket.resetAt) {
        bucket.count = 0;
        bucket.resetAt = now + 60_000;
    }
    bucket.count += 1;
    rateBuckets.set(ip, bucket);
    return bucket.count <= 18;
}

function corsHeaders(origin) {
    const allowed = origin && (
        origin.startsWith("https://2gb1.github.io") ||
        origin.startsWith("http://localhost") ||
        origin.startsWith("http://127.0.0.1")
    ) ? origin : "https://2gb1.github.io";
    return {
        "Access-Control-Allow-Origin": allowed,
        "Access-Control-Allow-Methods": "POST, OPTIONS",
        "Access-Control-Allow-Headers": "Content-Type",
        "Content-Type": "application/json; charset=utf-8",
    };
}

let cachedGroqModels = null;
let cachedGroqModelsAt = 0;

async function getGroqChatModels(apiKey) {
    if (cachedGroqModels && Date.now() - cachedGroqModelsAt < 10 * 60_000) {
        return cachedGroqModels;
    }
    try {
        const res = await fetch("https://api.groq.com/openai/v1/models", {
            headers: {
                "Accept": "application/json",
                "User-Agent": "vortcord-ai/1.0",
                Authorization: `Bearer ${apiKey.trim()}`,
            },
        });
        if (!res.ok) return ["llama-3.3-70b-versatile", "llama-3.1-8b-instant"];
        const json = await res.json();
        const ids = (Array.isArray(json?.data) ? json.data : [])
            .map(m => String(m?.id || ""))
            .filter(id => id && !/whisper|guard|tts|audio|playai|orpheus|embed|safeguard|prompt/i.test(id));

        const score = id => {
            const l = id.toLowerCase();
            if (l.includes("llama-3.3-70b")) return 100;
            if (l.includes("llama-4")) return 95;
            if (l.includes("qwen")) return 85;
            if (l.includes("gpt-oss-120b")) return 82;
            if (l.includes("gpt-oss")) return 80;
            if (l.includes("70b")) return 75;
            if (l.includes("llama")) return 70;
            return 50;
        };
        ids.sort((a, b) => score(b) - score(a));
        if (ids.length) {
            cachedGroqModels = ids.slice(0, 4);
            cachedGroqModelsAt = Date.now();
            return cachedGroqModels;
        }
    } catch { }
    return ["llama-3.3-70b-versatile", "llama-3.1-8b-instant"];
}

async function askGroq(apiKey, model, history) {
    const res = await fetch("https://api.groq.com/openai/v1/chat/completions", {
        method: "POST",
        signal: AbortSignal.timeout(12_000),
        headers: {
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "vortcord-ai/1.0",
            Authorization: `Bearer ${apiKey.trim()}`,
        },
        body: JSON.stringify({
            model,
            temperature: 0.45,
            max_tokens: 500,
            messages: [{ role: "system", content: SYSTEM_PROMPT }, ...history],
        }),
    });
    if (!res.ok) {
        const txt = await res.text().catch(() => "");
        return { reply: null, err: `groq:${model}:${res.status}:${txt.slice(0, 120)}` };
    }
    const data = await res.json();
    return { reply: data?.choices?.[0]?.message?.content?.trim() || null, err: null };
}

async function askGemini(apiKey, history) {
    const contents = history.map(m => ({
        role: m.role === "assistant" ? "model" : "user",
        parts: [{ text: m.content }],
    }));
    const res = await fetch(
        `https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${encodeURIComponent(apiKey)}`,
        {
            method: "POST",
            signal: AbortSignal.timeout(12_000),
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                system_instruction: { parts: [{ text: SYSTEM_PROMPT }] },
                contents,
                generationConfig: { temperature: 0.45, maxOutputTokens: 500 },
            }),
        }
    );
    if (!res.ok) return null;
    const data = await res.json();
    return data?.candidates?.[0]?.content?.parts?.[0]?.text?.trim() || null;
}

export default {
    async fetch(request, env) {
        const origin = request.headers.get("Origin") || "";
        const headers = corsHeaders(origin);

        if (request.method === "OPTIONS") {
            return new Response(null, { status: 204, headers });
        }
        if (request.method !== "POST") {
            return new Response(JSON.stringify({ ok: false, error: "Method not allowed" }), { status: 405, headers });
        }

        const ip = request.headers.get("CF-Connecting-IP") || "unknown";
        if (!checkRateLimit(ip)) {
            return new Response(JSON.stringify({ ok: false, error: "Too many requests, wait a moment." }), { status: 429, headers });
        }

        try {
            const body = await request.json();
            const rawMessages = Array.isArray(body?.messages) ? body.messages : [];
            const history = rawMessages
                .slice(-8)
                .filter(m => m && (m.role === "user" || m.role === "assistant") && typeof m.content === "string")
                .map(m => ({ role: m.role, content: m.content.slice(0, 1200) }));

            if (!history.length) {
                return new Response(JSON.stringify({ ok: false, error: "Empty message" }), { status: 400, headers });
            }

            let reply = null;
            let lastErr = "no_key";
            if (env.GROQ_API_KEY) {
                const models = await getGroqChatModels(env.GROQ_API_KEY);
                for (const model of models.slice(0, 3)) {
                    const r = await askGroq(env.GROQ_API_KEY, model, history);
                    if (r.reply) {
                        reply = r.reply;
                        break;
                    }
                    if (r.err) lastErr = r.err;
                }
            }
            if (!reply && env.GEMINI_API_KEY) {
                reply = await askGemini(env.GEMINI_API_KEY.trim(), history);
            }

            if (!reply) {
                return new Response(JSON.stringify({ ok: false, error: "Providers busy", detail: lastErr }), { status: 503, headers });
            }
            return new Response(JSON.stringify({ ok: true, reply }), { status: 200, headers });
        } catch {
            return new Response(JSON.stringify({ ok: false, error: "Bad request" }), { status: 400, headers });
        }
    },
};
