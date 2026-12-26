(() => {
  "use strict";

  const root = document.documentElement;
  const themeToggle = document.querySelector(".theme-toggle");
  const tabs = [...document.querySelectorAll("[role='tab']")];
  const panels = [...document.querySelectorAll("[role='tabpanel']")];
  const tabList = document.querySelector(".feature-tabs");
  const compactTabs = matchMedia("(max-width: 960px)");
  const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)");
  const demoSection = document.querySelector("#demo");
  const demoVideo = document.querySelector("#demo-video");
  const validFeatures = new Set(tabs.map((tab) => tab.dataset.feature));

  function persist(key, value) {
    try { localStorage.setItem(key, value); } catch (_) { /* Preferences still work without storage. */ }
  }

  function setTheme(theme) {
    root.dataset.theme = theme;
    const dark = theme === "dark";
    const label = dark ? "Switch to light mode" : "Switch to dark mode";
    themeToggle.setAttribute("aria-label", label);
    themeToggle.title = label;
    document.querySelector('meta[name="theme-color"]').content = dark ? "#121416" : "#f4f6f3";
  }

  function syncUrlFeature(feature) {
    try {
      const url = new URL(location.href);
      if (feature === "chat") url.searchParams.delete("feature");
      else url.searchParams.set("feature", feature);
      history.replaceState(null, "", url.pathname + url.search + url.hash);
    } catch (_) { /* URL updates are optional in restricted contexts. */ }
  }

  function setFeature(feature, { focus = false, updateUrl = false } = {}) {
    const selected = tabs.find((tab) => tab.dataset.feature === feature);
    if (!selected) return;
    tabs.forEach((tab) => {
      const active = tab === selected;
      tab.setAttribute("aria-selected", String(active));
      tab.tabIndex = active ? 0 : -1;
    });
    panels.forEach((panel) => {
      panel.hidden = panel.id !== selected.getAttribute("aria-controls");
    });
    if (updateUrl) syncUrlFeature(feature);
    if (focus) selected.focus({ preventScroll: true });
  }

  function syncTabOrientation() {
    tabList.setAttribute("aria-orientation", compactTabs.matches ? "horizontal" : "vertical");
  }

  tabs.forEach((tab, index) => {
    tab.addEventListener("click", () => setFeature(tab.dataset.feature, { updateUrl: true }));
    tab.addEventListener("keydown", (event) => {
      const horizontal = compactTabs.matches;
      let next;
      if (event.key === (horizontal ? "ArrowRight" : "ArrowDown")) next = (index + 1) % tabs.length;
      if (event.key === (horizontal ? "ArrowLeft" : "ArrowUp")) next = (index - 1 + tabs.length) % tabs.length;
      if (event.key === "Home") next = 0;
      if (event.key === "End") next = tabs.length - 1;
      if (next === undefined) return;
      event.preventDefault();
      setFeature(tabs[next].dataset.feature, { focus: true, updateUrl: true });
    });
  });

  document.querySelectorAll("[data-scroll-demo]").forEach((link) => {
    link.addEventListener("click", (event) => {
      if (!demoVideo) return;
      event.preventDefault();
      const target = demoSection || demoVideo;
      if (typeof target.scrollIntoView === "function") {
        target.scrollIntoView({ behavior: reducedMotion.matches ? "auto" : "smooth", block: "start" });
      }
      demoVideo.focus({ preventScroll: true });
    });
  });

  themeToggle.addEventListener("click", () => {
    const theme = root.dataset.theme === "dark" ? "light" : "dark";
    setTheme(theme);
    persist("thysttv-theme", theme);
  });

  compactTabs.addEventListener("change", syncTabOrientation);

  setTheme(root.dataset.theme);
  syncTabOrientation();

  const queryFeature = new URLSearchParams(location.search).get("feature");
  const hashFeature = location.hash.slice(1);
  const initialFeature = validFeatures.has(queryFeature)
    ? queryFeature
    : validFeatures.has(hashFeature)
      ? hashFeature
      : "chat";
  setFeature(initialFeature);

  root.classList.add("js-ready");
  themeToggle.hidden = false;
  tabList.hidden = false;

  document.addEventListener("visibilitychange", () => {
    if (document.hidden && demoVideo) demoVideo.pause();
  });
})();
