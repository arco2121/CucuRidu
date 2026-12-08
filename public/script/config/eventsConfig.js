const unloadScreen = new Event("loadScreenEnd");
const loadScreen = new Event("loadScreenStart");
const stateConnected = new Event("doConnected");
const stateDisconnected = new Event("doDisconnected");

const showPanel = new Event("showPanel", {
    bubbles: true
});
const hidePanel = new Event("hidePanel", {
    bubbles: true
});
const showOpacity = new Event("showOpacity", {
    bubbles: true
});
const hideOpacity = new Event("hideOpacity", {
    bubbles: true
});
const showInOpacity = new Event("showInOpacity", {
    bubbles: true
});
const hideOutOpacity = new Event("hideOutOpacity", {
    bubbles: true
});
const showPanelCond = new Event("showPanelCond", {
    bubbles: true
});
const hidePanelCond = new Event("hidePanelCond", {
    bubbles: true
});

const appendIdToken = (targetUrl) => {
    if (typeof targetUrl !== "string") return targetUrl;
    let resolved = window.CucuRiduLan?.normalizeLanRoute
        ? window.CucuRiduLan.normalizeLanRoute(targetUrl)
        : targetUrl;
    try {
        const idToken = localStorage.getItem("cucuRiduToken")
            || new URLSearchParams(window.location.search).get("idToken");
        if (!idToken) return resolved;
        const parsed = new URL(resolved, window.location.origin);
        if (parsed.origin === window.location.origin && !parsed.searchParams.has("idToken")) {
            parsed.searchParams.set("idToken", idToken);
            return parsed.pathname + parsed.search + parsed.hash;
        }
    } catch {}
    return resolved;
};
const navigateWithLoading = (url, forget = false) => {
    window.__cucuInternalNav = true;
    document.dispatchEvent(loadScreen);

    setTimeout(() => {
        if(typeof url === "function")
            return url();
        else {
            const resolvedUrl = appendIdToken(url);
            if(!forget)
                window.location.href = resolvedUrl;
            else
                window.location.replace(resolvedUrl)
        }
    }, timing + 1000);
};

const fragmentRendered = new Event("fragmentRendered");
const timeOut = 150;

(() => {
    document.addEventListener('hidePanel', (e) => {
        const section = e.target;
        section.classList.replace('visible', 'hidden');
    });
    document.addEventListener("showPanel", (e) => {
        const panel = e.target;
        setTimeout(() => {
            // "instant" va tolta nello STESSO istante in cui "hidden" diventa
            // "visible": se la togliessimo prima, per il tempo che passa fino
            // a qui il pannello avrebbe solo "hidden" (senza instant) e
            // l'animazione popdown ripartirebbe da capo, lampeggiando visibile
            // proprio mentre si sta cercando di aprirlo davvero.
            panel.classList.remove('instant');
            panel.classList.replace('hidden', 'visible');
        }, timeOut);
    });
    document.addEventListener('hidePanelCond', (e) => {
        const section = e.target;
        section.classList.add('hidden');
    });
    document.addEventListener("showPanelCond", (e) => {
        const panel = e.target;
        setTimeout(() => {
            if(panel.classList.contains("visible")) panel.classList.remove('hidden')
        }, timeOut);
    });
    document.addEventListener('hideOpacity', (e) => {
        const section = e.target;
        section.classList.replace('appear', 'disappear');
    });
    document.addEventListener("showOpacity", (e) => {
        const panel = e.target;
        panel.classList.replace('disappear', 'appear');
    });
    document.addEventListener('hideOutOpacity', (e) => {
        const section = e.target;
        section.classList.replace('in', 'out');
        setTimeout(() => {
            section.classList.add('instant');
            section.classList.add('hidden');
        }, timeOut);
    });
    document.addEventListener("showInOpacity", (e) => {
        const panel = e.target;
        panel.classList.remove('hidden');
        panel.classList.remove('instant');
        panel.classList.replace('out', 'in');
    });
})();