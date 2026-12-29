(function () {
    const manifest = typeof chrome !== "undefined" && chrome.runtime && chrome.runtime.getManifest
        ? chrome.runtime.getManifest()
        : { version: "1.15.16" };
    const verEl = document.getElementById("verTag");
    if (verEl) verEl.textContent = "v" + manifest.version;

    const statusEl = document.getElementById("syncText");
    const setTip = msg => { if (statusEl) statusEl.textContent = msg; };

    document.getElementById("btnGaming")?.addEventListener("click", () => {
        setTip("Use Alt+G inside Discord tab");
    });

    document.getElementById("btnPrivacy")?.addEventListener("click", () => {
        setTip("Use Alt+P inside Discord tab");
    });
})();
