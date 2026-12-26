const fs = require("fs");
const path = require("path");
const assert = require("assert");
const vm = require("node:vm");
const { test } = require("node:test");

const docsDir = __dirname;
const repoRoot = path.resolve(__dirname, "..");
const html = fs.readFileSync(path.join(docsDir, "index.html"), "utf8");
const css = fs.readFileSync(path.join(docsDir, "styles.css"), "utf8");
const js = fs.readFileSync(path.join(docsDir, "script.js"), "utf8");
const apkVerification = fs.readFileSync(path.join(docsDir, "APK_VERIFICATION.md"), "utf8");
const readme = fs.readFileSync(path.join(repoRoot, "README.md"), "utf8");
const countOccurrences = (text, value) => text.split(value).length - 1;
const allFrontDoorText = html + "\n" + readme;

// Public distribution, attribution, release currency, and preview provenance.
assert.doesNotMatch(allFrontDoorText, /release\/1\.2-prep|NEW RELEASE PREP/i);
assert.doesNotMatch(html, /THYSTTV 1\.2|VERSION 1\.2|aria-label="\d+ (stars|forks|releases)"/i);
assert.match(html, /https:\/\/github\.com\/tzii\/ThystTV\/releases\/latest/);
assert.match(html, /<link rel="canonical" href="https:\/\/tzii\.github\.io\/ThystTV\/">/);
assert.match(html, /property="og:title"/);
assert.match(html, /name="twitter:card"/);
assert.match(html, /class="brand" href="#top"/);
assert.match(html, /Watch Twitch on Android with floating chat/i);
assert.match(html, /docs\/release-notes\/1\.9\.0\.md/);
assert.doesNotMatch(html, /docs\/release-notes\/1\.7\.1\.md|IN THYSTTV 1\.7/i);
assert.match(html, /rewind/i);
assert.match(html, /Drops/i);
assert.match(html, /https:\/\/tzii\.github\.io\/ThystTV-Desktop\//);
assert.match(html, /https:\/\/tzii\.github\.io\//);
assert.match(html, /Made by <a href="https:\/\/tzii\.github\.io\/">tzii<\/a>/);
assert.match(html, /credit goes to the Xtra project/i);
assert.match(html, /floating chat/i);
assert.match(html, /AGPL-3\.0/i);
assert.match(html, /Playback speed/i);
assert.match(html, /Video quality/i);
assert.match(html, /(?:recorded|recording) on a ThystTV 1\.7\.1 test build/i);
assert.doesNotMatch(allFrontDoorText, /images\/readme\/floating-chat|recorded before 1\.3[^.]*floating|floating[^.]*recorded before 1\.3/i);
assert.match(html, /Native 1\.3 layout preview with sample data/i);

// SHA-256 signing certificate fingerprint matches docs/APK_VERIFICATION.md.
const canonicalFingerprint = apkVerification.match(/([0-9A-F]{2}(?::[0-9A-F]{2}){31})/)?.[1];
assert.ok(canonicalFingerprint, "APK_VERIFICATION.md must contain the release signing fingerprint");
const htmlFingerprintRaw = html.match(/<code class="fingerprint">([\s\S]*?)<\/code>/)?.[1];
assert.ok(htmlFingerprintRaw, "index.html must include the release signing fingerprint");
assert.strictEqual(htmlFingerprintRaw.replace(/<wbr>/g, "").trim(), canonicalFingerprint);

// Retired marketing slogans, decorative hero chrome, and zero-padded tab prefixes stay out.
for (const retired of [
  "A TWITCH CLIENT WITH A TWIST",
  "Your stream. Your rules.",
  "Open source. Open possibilities.",
  "LESS FRICTION. MORE WATCHING.",
  "YOUR FRONT-ROW SEAT",
  "Chat floats. Video breathes.",
  "SMALL DETAILS. BIG DIFFERENCE.",
  "YOUR NEXT STREAM IS CALLING.",
  "Make yourself comfortable.",
  "Come on in.",
  "The good stuff",
]) {
  assert.doesNotMatch(html, new RegExp(retired.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"), "i"), "retired slogan must not appear: " + retired);
}
assert.doesNotMatch(html, /class="tab-number"|class="stage-grid"|class="chat-sticker"|class="speed-sticker"|data-tilt/);
assert.doesNotMatch(css, /@keyframes float-device|@keyframes float-sticker|@keyframes copy-enter/);

for (const phrase of ["Download", "Verify the APK", "GNU Affero General Public License", "Xtra", "not affiliated with Twitch or Amazon"]) {
  assert.match(allFrontDoorText, new RegExp(phrase, "i"));
}
assert.match(readme, /docs\/APK_VERIFICATION\.md/);
assert.match(readme, /SECURITY\.md/);
assert.match(html, /https:\/\/github\.com\/tzii\/ThystTV\/blob\/master\/docs\/APK_VERIFICATION\.md/);
assert.match(html, /https:\/\/github\.com\/tzii\/ThystTV\/issues/);
assert.match(html, /apps\.obtainium\.imranr\.dev\/redirect/);

// All navigation, tab/panel labels, and SVG references resolve.
const ids = [...html.matchAll(/\bid="([^"]+)"/g)].map((match) => match[1]);
assert.strictEqual(new Set(ids).size, ids.length, "document IDs must be unique");
for (const match of html.matchAll(/\b(?:href|aria-controls)="#?([^"]+)"/g)) {
  if (!match[0].includes('href="#') && !match[0].includes("aria-controls=")) continue;
  assert.ok(ids.includes(match[1]), "reference must resolve: " + match[1]);
}
for (const match of html.matchAll(/\b(?:aria-labelledby|aria-describedby)="([^"]+)"/g)) {
  for (const id of match[1].split(" ")) assert.ok(ids.includes(id), "accessible label must resolve: " + id);
}
const tabs = [...html.matchAll(/<button\b[^>]*role="tab"[^>]*>([^<]+)<\/button>/g)];
assert.strictEqual(tabs.length, 4, "all four feature groups must be selectable");
assert.strictEqual(tabs.filter((tab) => tab[0].includes('aria-selected="true"')).length, 1);
assert.strictEqual(tabs.filter((tab) => tab[0].includes('tabindex="0"')).length, 1);
for (const tab of tabs) {
  assert.doesNotMatch(tab[1], /^\s*0[1-4]\b/, "tab labels must not use zero-padded numbering");
  const target = tab[0].match(/aria-controls="([^"]+)"/)[1];
  assert.match(html, new RegExp('id="' + target + '" role="tabpanel"'));
}
assert.match(html, /class="skip-link" href="#main"/);
assert.match(css, /:focus-visible/);
assert.match(css, /prefers-reduced-motion/);
assert.match(html, /<video[^>]*controls playsinline preload="none"/);
assert.doesNotMatch(html, /<video[^>]*\bautoplay\b/);
assert.match(html, /images\/features-1\.7\/floating-chat\.mp4/);
assert.match(css, /html:not\(\.js-ready\) \.feature-panel\[hidden\]/);
assert.match(css, /@media \(max-width: 480px\)/);
assert.doesNotMatch(html, /class="icon-button theme-toggle"[^>]*aria-pressed=/);

const head = html.match(/<head>[\s\S]*?<\/head>/)[0];
assert.ok(head.indexOf("thysttv-theme") < head.indexOf("styles.css"), "theme must initialize before styles");
assert.match(head, /src="script\.js[^"]*" defer/);

// Referenced local resources exist, images reserve layout space, and fonts are self-hosted.
for (const match of html.matchAll(/\b(?:src|srcset|poster|href)="([^"]+)"/g)) {
  const url = match[1].split("?")[0];
  if (/^(https?:|#)/.test(url)) continue;
  assert.ok(fs.existsSync(path.join(docsDir, decodeURIComponent(url))), "missing website resource: " + url);
}
for (const image of html.matchAll(/<img\b[^>]*>/g)) {
  assert.match(image[0], /\bwidth="\d+"/);
  assert.match(image[0], /\bheight="\d+"/);
  assert.match(image[0], /\balt="/);
}
assert.match(html, /loading="lazy"/);
assert.doesNotMatch(html, /alt="[^"]*(popular tab clean|\.png|\.jpg|\.webp)[^"]*"/i);
assert.match(html, /<picture>[\s\S]*?discover-phone\.webp[\s\S]*?discover-phone\.png[\s\S]*?<\/picture>/);
assert.match(html, /<picture>[\s\S]*?watch-player\.webp[\s\S]*?watch-player\.png[\s\S]*?<\/picture>/);
for (const asset of ["discover-phone", "watch-player"]) {
  assert.ok(fs.statSync(path.join(docsDir, "cropped", asset + ".webp")).size < fs.statSync(path.join(docsDir, "cropped", asset + ".png")).size);
}
assert.match(css, /url\("fonts\/outfit-latin\.woff2"\)/);
assert.ok(fs.existsSync(path.join(docsDir, "fonts/OFL-Outfit.txt")));
assert.doesNotMatch(html + css, /fonts\.googleapis\.com|fonts\.gstatic\.com/);

// Exercise the actual pre-paint bootstrap, including denied storage and invalid preferences.
const bootstrap = head.match(/<script>([\s\S]*?)<\/script>/)[1];
function initializePreferences({ search = "", stored = {}, denied = false } = {}) {
  const root = { dataset: {} };
  vm.runInNewContext(bootstrap, {
    document: { documentElement: root },
    location: { search },
    URLSearchParams,
    localStorage: { getItem(key) { if (denied) throw new Error("Storage denied"); return stored[key] ?? null; } },
  });
  return { ...root.dataset };
}
test("brand defaults apply without stored preferences", () => {
  assert.deepStrictEqual(initializePreferences(), { theme: "dark" });
});
test("valid theme query wins over a saved choice; invalid query preserves it", () => {
  const stored = { "thysttv-theme": "light" };
  assert.equal(initializePreferences({ search: "?theme=dark", stored }).theme, "dark");
  assert.equal(initializePreferences({ search: "?theme=invalid", stored }).theme, "light");
  assert.equal(initializePreferences({ stored: { "thysttv-theme": "invalid" } }).theme, "dark");
});
test("storage denial leaves theme initialization usable", () => {
  assert.deepStrictEqual(initializePreferences({ denied: true, search: "?theme=light" }), { theme: "light" });
  assert.deepStrictEqual(initializePreferences({ denied: true }), { theme: "dark" });
});

// Exercise interactive behavior in script.js (tabs, keyboard navigation, URL sync, demo focus, theme toggle).
function mountScript({ url = "https://tzii.github.io/ThystTV/", compact = false, reduced = false, denyStorage = false } = {}) {
  const parsed = new URL(url);
  const docListeners = new Map();
  const makeEl = (props = {}) => {
    const attrs = new Map(Object.entries(props.attrs || {}));
    const listeners = new Map();
    return {
      ...props,
      dataset: { ...(props.dataset || {}) },
      hidden: props.hidden ?? false,
      tabIndex: props.tabIndex ?? 0,
      focused: false,
      scrolled: null,
      paused: false,
      setAttribute(k, v) { attrs.set(k, String(v)); },
      getAttribute(k) { return attrs.get(k) ?? null; },
      addEventListener(type, fn) { listeners.set(type, fn); },
      dispatch(type, event = {}) {
        let prevented = false;
        const ev = { preventDefault() { prevented = true; }, ...event };
        listeners.get(type)?.(ev);
        return prevented;
      },
      focus() { this.focused = true; },
      scrollIntoView(opts) { this.scrolled = opts; },
      pause() { this.paused = true; },
    };
  };

  const root = {
    dataset: { theme: "dark" },
    classes: new Set(),
    classList: { add(c) { root.classes.add(c); } },
  };
  const themeMeta = { content: "#121416" };
  const themeToggle = makeEl({ hidden: true });
  const tabList = makeEl({ hidden: true });
  const demoSection = makeEl({ id: "demo" });
  const demoVideo = makeEl({ id: "demo-video" });
  const demoLink = makeEl();
  const tabDefs = ["chat", "controls", "stats", "screens"];
  const tabEls = tabDefs.map((feature, i) =>
    makeEl({ id: `tab-${feature}`, dataset: { feature }, attrs: { "aria-controls": `panel-${feature}` }, tabIndex: i === 0 ? 0 : -1 })
  );
  const panelEls = tabDefs.map((feature, i) => makeEl({ id: `panel-${feature}`, hidden: i !== 0 }));

  const location = {
    get href() { return parsed.href; },
    get search() { return parsed.search; },
    get hash() { return parsed.hash; },
  };
  const history = {
    lastUrl: null,
    replaceState(_state, _title, nextUrl) {
      this.lastUrl = nextUrl;
      const updated = new URL(nextUrl, parsed.origin);
      parsed.pathname = updated.pathname;
      parsed.search = updated.search;
      parsed.hash = updated.hash;
    },
  };
  const stored = {};
  const document = {
    documentElement: root,
    hidden: false,
    querySelector(sel) {
      if (sel === ".theme-toggle") return themeToggle;
      if (sel === ".feature-tabs") return tabList;
      if (sel === "#demo") return demoSection;
      if (sel === "#demo-video") return demoVideo;
      if (sel === 'meta[name="theme-color"]') return themeMeta;
      return null;
    },
    querySelectorAll(sel) {
      if (sel === "[role='tab']") return tabEls;
      if (sel === "[role='tabpanel']") return panelEls;
      if (sel === "[data-scroll-demo]") return [demoLink];
      return [];
    },
    addEventListener(type, fn) { docListeners.set(type, fn); },
  };

  vm.runInNewContext(js, {
    document,
    location,
    history,
    URL,
    URLSearchParams,
    matchMedia(query) {
      const matches = query.includes("max-width") ? compact : query.includes("reduced-motion") ? reduced : false;
      return { matches, addEventListener() {} };
    },
    localStorage: {
      setItem(k, v) { if (denyStorage) throw new Error("Storage denied"); stored[k] = v; },
    },
  });

  return { root, themeMeta, themeToggle, tabList, demoSection, demoVideo, demoLink, tabEls, panelEls, history, stored, docListeners, document };
}

test("script.js handles keyboard tab navigation and URL persistence", () => {
  const env = mountScript({ url: "https://tzii.github.io/ThystTV/?feature=stats" });
  assert.equal(env.tabEls[2].getAttribute("aria-selected"), "true");
  assert.equal(env.panelEls[2].hidden, false);
  assert.equal(env.panelEls[0].hidden, true);

  assert.equal(env.tabEls[2].dispatch("keydown", { key: "ArrowDown" }), true);
  assert.equal(env.tabEls[3].getAttribute("aria-selected"), "true");
  assert.equal(env.tabEls[3].focused, true);
  assert.equal(env.history.lastUrl, "/ThystTV/?feature=screens");

  assert.equal(env.tabEls[3].dispatch("keydown", { key: "Home" }), true);
  assert.equal(env.tabEls[0].getAttribute("aria-selected"), "true");
  assert.equal(env.history.lastUrl, "/ThystTV/");
});

test("Watch demo link scrolls smoothly and moves focus to the video", () => {
  const env = mountScript({ reduced: true });
  const prevented = env.demoLink.dispatch("click");
  assert.equal(prevented, true);
  assert.equal(env.demoVideo.focused, true);
  assert.deepStrictEqual({ ...env.demoSection.scrolled }, { behavior: "auto", block: "start" });

  env.document.hidden = true;
  env.docListeners.get("visibilitychange")();
  assert.equal(env.demoVideo.paused, true);
});

test("theme toggle updates label and theme-color without aria-pressed, even when storage is denied", () => {
  const env = mountScript({ denyStorage: true });
  assert.equal(env.themeToggle.getAttribute("aria-pressed"), null);
  assert.equal(env.themeToggle.getAttribute("aria-label"), "Switch to light mode");
  env.themeToggle.dispatch("click");
  assert.equal(env.root.dataset.theme, "light");
  assert.equal(env.themeMeta.content, "#f4f6f3");
  assert.equal(env.themeToggle.getAttribute("aria-label"), "Switch to dark mode");
  assert.equal(env.themeToggle.getAttribute("aria-pressed"), null);
});

const floatingChatSectionMatch = readme.match(
  /^## Floating chat\r?\n[\s\S]*?(?=^## |(?![\s\S]))/m
);
assert.ok(floatingChatSectionMatch, "README should include a ## Floating chat section");

const floatingChatSection = floatingChatSectionMatch[0].replace(/\r\n/g, "\n");
const floatingChatVideo = "docs/images/features-1.7/floating-chat.mp4";
assert.ok(
  floatingChatSection.includes(
    `<a href="${floatingChatVideo}"><img src="docs/cropped/watch-player.webp" alt="Full-screen playback with the floating chat card on the right of the picture" width="760"></a>`
  ),
  "Floating chat preview should open the demo video"
);
assert.ok(
  floatingChatSection.includes(`<p align="center">
  <a href="${floatingChatVideo}">Watch the floating chat demo (MP4, silent)</a> · <a href="docs/images/features-1.7/README.md">Capture details</a>
</p>`),
  "Floating chat section should keep a centered link to the demo video"
);
assert.strictEqual(countOccurrences(floatingChatSection, floatingChatVideo), 2);
for (const look of ["clear", "appearance", "solid"]) {
  assert.ok(floatingChatSection.includes(`docs/images/features-1.7/floating-chat-${look}.webp`), "missing look: " + look);
}
// Every README image and link into docs/ resolves.
for (const match of readme.matchAll(/\b(?:src|href)="(docs\/[^"]+)"/g)) {
  assert.ok(fs.existsSync(path.join(repoRoot, match[1])), "missing README resource: " + match[1]);
}

console.log("Static site smoke checks passed.");
