/* Smoke test for the Meta VPN web UI (www/).
   Loads www/index.html in jsdom, evals www/app.js, and exercises:
   navigation, the simulated connect flow, server-list rendering/search,
   theme switching, the login/splash flow, the accent picker, and the
   Stitch-defect fixes. */
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const { JSDOM, VirtualConsole } = require('jsdom');

const vc = new VirtualConsole();
vc.on('jsdomError', (e) => console.log('JSDOM ERROR:', e.message, e.stack ? e.stack.split('\n')[1] : ''));
vc.on('error', (...a) => console.log('VC ERROR:', ...a));

const root = process.env.PROJECT_ROOT || path.resolve(__dirname, '..');
const html = fs.readFileSync(path.join(root, 'www', 'index.html'), 'utf-8');
const appJs = fs.readFileSync(path.join(root, 'www', 'app.js'), 'utf-8');
const css = fs.readFileSync(path.join(root, 'www', 'styles.css'), 'utf-8');

const dom = new JSDOM(html, {
  url: 'http://localhost/',
  pretendToBeVisual: true,
  virtualConsole: vc,
  runScripts: 'dangerously',
  // Round 4, item 22 — Tailwind is precompiled (no CDN script, no inline
  // config block). The stub stays as a harmless guard for any stray
  // window.tailwind reference.
  beforeParse(window) { window.tailwind = { config: {} }; },
});
const { window } = dom;
const { document } = window;

let failures = 0;
function check(name, cond, extra = '') {
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${name}${extra ? ' — ' + extra : ''}`);
  if (!cond) failures += 1;
}

// Run the app script inside jsdom's VM context (window.eval is an indirect
// eval and would run in Node scope, where `document` is undefined), then fire
// DOMContentLoaded to trigger init().
vm.runInContext(appJs, dom.getInternalVMContext());
// The app gates on login: seed a signed-in session so init lands on home.
window.localStorage.setItem('meta-vpn-logged-in', '1');
document.dispatchEvent(new window.Event('DOMContentLoaded'));

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  // 1. Initial state
  check('home screen active on load', document.getElementById('screen-home').classList.contains('active'));
  check('home title starts as disconnected', document.getElementById('home-title').textContent === 'غیرفعال');
  check('timer starts at zero', document.getElementById('home-timer').textContent === '۰۰:۰۰:۰۰');

  // 2. FIX — home header is Persian, not "Home"
  const homeH1 = document.querySelector('#screen-home h1').textContent;
  check('home header is Persian (fix #2)', homeH1 === 'صفحه اصلی', `got: ${homeH1}`);
  const strayEnglish = [...document.querySelectorAll('h1')].map((h) => h.textContent).filter((t) => t === 'Home');
  check('no "Home" heading remains', strayEnglish.length === 0);

  // 3. FIX — Meta wordmark SVG present, no "img" placeholder text in headers
  const logos = document.querySelectorAll('svg[aria-label="Meta logo"]');
  check('Meta wordmark SVG in all four sub-headers', logos.length === 4, `found ${logos.length}`);
  const imgPlaceholder = document.body.textContent.includes('img') && [...document.querySelectorAll('header')].some((h) => h.textContent.trim() === 'img');
  check('no "img" placeholder in headers (fix #3)', !imgPlaceholder);

  // 4. Server list rendered (fix #1: rebuilt, no overlap possible — static layout)
  const countryGroups = document.querySelectorAll('#country-list > div');
  check('6 country groups rendered', countryGroups.length === 6, `found ${countryGroups.length}`);
  const allRows = document.querySelectorAll('#pinned-list [data-server], #country-list [data-server]');
  check('server rows present (pinned + expanded Germany)', allRows.length >= 6, `found ${allRows.length}`);
  const rows = document.querySelectorAll('#country-list [data-server]');
  check('Germany group expanded by default shows 4 servers', rows.length === 4, `found ${rows.length}`);
  const pinned = document.querySelectorAll('#pinned-list [data-server]');
  check('2 pinned servers', pinned.length === 2, `found ${pinned.length}`);
  check('featured card mentions Frankfurt', document.getElementById('featured-card').textContent.includes('فرانکفورت'));

  // 5. Search filters
  const search = document.getElementById('server-search');
  search.value = 'ترکیه';
  search.dispatchEvent(new window.Event('input', { bubbles: true }));
  const afterSearch = document.querySelectorAll('#country-list > div');
  check('search "ترکیه" narrows to 1 country group', afterSearch.length === 1, `found ${afterSearch.length}`);
  search.value = 'zzzz-no-match';
  search.dispatchEvent(new window.Event('input', { bubbles: true }));
  check('no-match search shows empty state', document.getElementById('country-list').textContent.includes('سروری با این مشخصات یافت نشد'));
  search.value = '';
  search.dispatchEvent(new window.Event('input', { bubbles: true }));

  // 6. Navigation
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('nav to settings works', document.getElementById('screen-settings').classList.contains('active'));
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('nav to profile works', document.getElementById('screen-profile').classList.contains('active'));
  document.querySelector('[data-nav="home"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('nav back home works', document.getElementById('screen-home').classList.contains('active'));

  // 7. Simulated connect flow: disconnected -> connecting -> connected, timer runs
  document.getElementById('power-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('power tap enters connecting state', document.getElementById('home-title').textContent === 'در حال اتصال...');
  await sleep(2100);
  check('reaches connected state after handshake', document.getElementById('home-title').textContent === 'متصل');
  check('server ping badge shows connected', document.getElementById('home-server-ping').textContent === 'متصل');
  await sleep(2100);
  const t = document.getElementById('home-timer').textContent;
  check('connection timer counts up', t !== '۰۰:۰۰:۰۰', `timer: ${t}`);

  // 7b. WISH 30b — first open: the tour comes by itself. The harness
  // seeded a restored session (no login happened yet), so the tour must
  // already be open from init, once the splash is gone.
  check('tour auto-shows on first open for a restored session (wish #30b)',
    !document.getElementById('tour-overlay').classList.contains('hidden'));

  // 8. Disconnect returns to idle
  document.getElementById('power-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('power tap disconnects', document.getElementById('home-title').textContent === 'غیرفعال');
  check('timer resets after disconnect', document.getElementById('home-timer').textContent === '۰۰:۰۰:۰۰');

  // 9. Theme switching (settings segmented control)
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.querySelector('[data-theme-btn="dark"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('dark theme applies .dark to <html>', document.documentElement.classList.contains('dark'));
  document.querySelector('[data-theme-btn="light"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('light theme removes .dark', !document.documentElement.classList.contains('dark'));

  // 10. WISH 25 — tapping a server connects at once and goes to Home
  document.querySelector('[data-nav="servers"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  // Istanbul group is collapsed; expand Turkey first via its header
  document.querySelector('[data-country="tr"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  document.querySelector('[data-server="istanbul-01"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tapping Istanbul updates home server name', document.getElementById('home-server-name').textContent.includes('استانبول'));
  check('tapping a server switches to the Home screen (wish #25)', document.getElementById('screen-home').classList.contains('active'));
  check('tapping a server starts connecting at once (wish #25)', document.getElementById('home-title').textContent === 'در حال اتصال...');
  // let the handshake finish, then disconnect so later sections see the idle state
  await sleep(2100);
  check('server tap reaches connected state (wish #25)', document.getElementById('home-title').textContent === 'متصل');
  document.getElementById('power-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('power tap disconnects after server-tap connect', document.getElementById('home-title').textContent === 'غیرفعال');

  // 10b. BUG 28 — no hover:bg-on-primary-container anywhere: in light mode
  // --mv-on-primary-container is #ffffff, and sticky :hover on touch turns
  // a primary button white with invisible white text (invite button).
  check('no hover:bg-on-primary-container (bug #28)', !html.includes('hover:bg-on-primary-container'));
  check('invite button keeps its primary background (bug #28)',
    document.getElementById('invite-btn').className.includes('bg-primary')
    && !document.getElementById('invite-btn').className.includes('hover:bg-on-primary-container'));

  // 10c. WISH 29 — a place to enter (redeem) an invite code, on Profile
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('redeem invite code input exists (wish #29)', !!document.getElementById('redeem-code-input'));
  check('redeem invite code button exists (wish #29)', !!document.getElementById('redeem-code-btn'));
  const redeemInput = document.getElementById('redeem-code-input');
  redeemInput.value = 'META-9999';
  document.getElementById('redeem-code-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('submitting a code clears the input (wish #29)', redeemInput.value === '');

  // 11. BUG 11 — icons bundled locally, no icon CDN at runtime
  check('no Material Symbols CDN link in index.html (bug #11)',
    !html.includes('Material+Symbols') && !html.includes('family=Material'));
  const iconFont = fs.readFileSync(path.join(root, 'www', 'fonts', 'material-symbols-outlined.woff2'));
  check('bundled icon font exists and is a small woff2 subset',
    iconFont.length > 1000 && iconFont.length < 200000 && iconFont.slice(0, 4).toString() === 'wOF2',
    `${iconFont.length} bytes`);
  check('@font-face for Material Symbols with font-display: block',
    css.includes('@font-face') && css.includes('font-display: block') && css.includes('fonts/material-symbols-outlined.woff2'));
  check('.material-symbols-outlined class defined locally in styles.css',
    css.includes('.material-symbols-outlined {'));

  // 12. BUG 1 + BUG 3 — rings centered, horizontal scroll locked
  const rings = document.getElementById('power-rings');
  check('power rings are 3 centered ring divs', rings && rings.children.length === 3
    && [...rings.children].every((d, i) => d.classList.contains(`mv-ring-${i + 1}`)));
  check('overflow-x locked in styles.css (bug #16: document never scrolls)',
    css.includes('overflow: hidden; margin: 0; padding: 0;'));

  // 13. BUG 6 + BUG 7 — disconnected title is dark in light mode; version is 1.0
  const titleCls = document.getElementById('home-title').className;
  check('disconnected title is not white-on-light (bug #6)', titleCls.includes('text-[#131e1a]'), `class: ${titleCls}`);
  check('version reads ۱.۰ everywhere (bug #7)',
    [...document.querySelectorAll('.mv-app-version')].every((el) => el.textContent === 'نسخه ۱.۰'));

  // 14. WISH 4 — accent picker re-themes and persists
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.querySelector('[data-accent-btn="blue"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('accent picker sets data-accent=blue', document.documentElement.dataset.accent === 'blue');
  check('accent persists in localStorage', window.localStorage.getItem('meta-vpn-accent') === 'blue');
  document.querySelector('[data-accent-btn="mint"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('accent picker restores mint', document.documentElement.dataset.accent === 'mint');

  // REDO 18 — exactly one check mark is visible at a time (round 2 showed
  // checks on ALL dots; run #9's mechanism is preserved, this asserts it).
  const visibleChecks = () => [...document.querySelectorAll('.mv-accent-check')].filter((c) => !c.classList.contains('hidden'));
  document.querySelector('[data-accent-btn="violet"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('exactly one accent check visible (violet active)', visibleChecks().length === 1
    && visibleChecks()[0].closest('[data-accent-btn]').dataset.accentBtn === 'violet',
    `visible: ${visibleChecks().length}`);
  document.querySelector('[data-accent-btn="mint"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('exactly one accent check visible (mint active)', visibleChecks().length === 1
    && visibleChecks()[0].closest('[data-accent-btn]').dataset.accentBtn === 'mint');

  // 15. WISH 5 + WISH 23 — splash fades out; login is username + password only
  check('splash hides after launch', document.getElementById('splash').classList.contains('mv-splash-hide'));
  // REDO 15 — after the fade the splash leaves layout entirely (no ghosting).
  await sleep(400);
  check('splash is display:none after fade (bug #15)',
    document.getElementById('splash').style.display === 'none',
    `display: ${document.getElementById('splash').style.display || '(unset)'}`);
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.getElementById('logout-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('logout shows login screen and hides bottom nav',
    document.getElementById('screen-login').classList.contains('active')
    && document.getElementById('bottom-nav').classList.contains('hidden'));
  // WISH 23 — username + password only: fields exist, code flow + guest gone.
  check('login has username field with نام کاربری placeholder (bug #23)',
    document.getElementById('login-identity') !== null
    && document.getElementById('login-identity').placeholder === 'نام کاربری');
  check('login has password field + show/hide toggle (bug #23)',
    document.getElementById('login-password') !== null
    && document.getElementById('login-password').type === 'password'
    && document.getElementById('login-password-visibility') !== null);
  check('login has one ورود button (bug #23)',
    document.getElementById('login-password-submit') !== null
    && document.getElementById('login-password-submit').textContent.trim() === 'ورود');
  check('6-digit code flow gone from the login form (bug #23)',
    document.getElementById('login-step-2') === null
    && document.querySelectorAll('.login-code-digit').length === 0
    && document.getElementById('login-send-code') === null
    && document.getElementById('login-verify') === null
    && document.getElementById('login-resend') === null
    && document.getElementById('login-back') === null);
  check('guest entry gone (bug #23)', document.getElementById('login-guest') === null
    && !html.includes('login-guest') && !appJs.includes("savedLogin === 'guest'"));
  // Visibility toggle flips the input type (inline SVG eye, no font glyph).
  document.getElementById('login-password-visibility').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('password visibility toggle shows the password (bug #23)',
    document.getElementById('login-password').type === 'text');
  document.getElementById('login-password-visibility').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('password visibility toggle hides it again (bug #23)',
    document.getElementById('login-password').type === 'password');
  // Simulated validation: empty username / short password stay on login.
  document.getElementById('login-identity').value = '';
  document.getElementById('login-password').value = '';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('empty username is rejected (bug #23)',
    document.getElementById('screen-login').classList.contains('active'));
  document.getElementById('login-identity').value = 'arshia';
  document.getElementById('login-password').value = '123';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('password shorter than 4 chars is rejected (bug #23)',
    document.getElementById('screen-login').classList.contains('active'));
  document.getElementById('login-password').value = '1234';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('username + password signs in and shows home (bug #23)',
    document.getElementById('screen-home').classList.contains('active')
    && !document.getElementById('bottom-nav').classList.contains('hidden'));

  // 16. REDO round 2 (items 14–19) — one item at a time, run #9 look preserved
  // 14 — text fonts local, Tailwind Play CDN stays
  check('no Google Fonts text links in index.html (bug #14)',
    !html.includes('fonts.googleapis.com') && !html.includes('fonts.gstatic.com'));
  // ROUND 4, item 22 — Tailwind is precompiled; the Play CDN is gone.
  check('Tailwind Play CDN gone (bug #22)', !html.includes('cdn.tailwindcss.com'));
  check('no inline tailwind.config script remains (bug #22)', !html.includes('tailwind.config ='));
  check('precompiled tailwind.css is the only stylesheet (bug #22)',
    html.includes('<link rel="stylesheet" href="tailwind.css">') && !html.includes('href="styles.css"'));
  const builtCssPath = path.join(root, 'www', 'tailwind.css');
  const builtCssExists = fs.existsSync(builtCssPath);
  check('precompiled www/tailwind.css exists — run `npm run build:css` (bug #22)', builtCssExists);
  const builtCss = builtCssExists ? fs.readFileSync(builtCssPath, 'utf-8') : '';
  check('precompiled CSS has core utilities (bug #22)',
    builtCss.includes('.bg-surface') && builtCss.includes('.dark\\:bg-surface-dim')
    && builtCss.includes('.text-\\[20px\\]') && builtCss.includes('.bg-\\[var\\(--mv-surface-glass\\)\\]'));
  const tailwindConfig = fs.readFileSync(path.join(root, 'tailwind.config.js'), 'utf-8');
  check('tailwind.config.js keeps darkMode class + content scan (bug #22)',
    tailwindConfig.includes('darkMode: "class"') && tailwindConfig.includes("'./www/index.html'")
    && tailwindConfig.includes("'./www/app.js'"));
  const pkg = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf-8'));
  check('package.json has build:css script + tailwindcss devDependency (bug #22)',
    pkg.scripts && pkg.scripts['build:css'] === 'tailwindcss -i www/styles.css -o www/tailwind.css'
    && pkg.devDependencies && pkg.devDependencies.tailwindcss);
  const workflow = fs.readFileSync(path.join(root, '.github', 'workflows', 'android.yml'), 'utf-8');
  check('workflow builds Tailwind CSS before cap sync (bug #22)',
    workflow.includes('npm run build:css')
    && workflow.indexOf('npm run build:css') < workflow.indexOf('npx cap sync android'));
  const gitignore = fs.readFileSync(path.join(root, '.gitignore'), 'utf-8');
  check('www/tailwind.css is gitignored (bug #22)', gitignore.includes('www/tailwind.css'));
  for (const f of ['vazirmatn-arabic.woff2', 'vazirmatn-latin.woff2', 'plus-jakarta-sans-latin.woff2']) {
    const buf = fs.readFileSync(path.join(root, 'www', 'fonts', f));
    check(`bundled text font ${f} is a woff2`, buf.length > 1000 && buf.slice(0, 4).toString() === 'wOF2', `${buf.length} bytes`);
  }
  check('@font-face for Vazirmatn + Plus Jakarta Sans with font-display: swap',
    css.includes("font-family: 'Vazirmatn'") && css.includes("font-family: 'Plus Jakarta Sans'") && css.includes('font-display: swap'));
  check('splash lasts 3s (bug #14)', appJs.includes('}, 3000);'));
  // 15 — splash glow element present (layout + fade covered in section 15)
  check('splash has glow element (bug #15)', document.querySelector('.mv-splash-glow') !== null);
  // 17 — M mark everywhere, shield gone
  check('7 M-mark gradients (splash, login, home header, 4 sub-headers)',
    document.querySelectorAll('linearGradient[id^="mv-m-grad"]').length === 7,
    `found ${document.querySelectorAll('linearGradient[id^="mv-m-grad"]').length}`);
  check('no shield SVG path remains (item #17)', !html.includes('M12 2l8 3v6c0 5-3.5 9.4'));
  check('no shield ligature remains',
    [...document.querySelectorAll('.material-symbols-outlined')].every((el) => el.textContent.trim() !== 'shield'));
  check('bottom-nav home tab uses inline home SVG',
    document.querySelector('[data-nav="home"] svg') !== null);
  // 18 — accent specificity + paler palettes + leftover greens
  check('light accent selectors use :root[data-accent] (bug #18)',
    ['blue', 'violet', 'orange', 'rose', 'teal'].every((a) => css.includes(`:root[data-accent="${a}"]`)));
  check('no bare [data-accent] light selector remains',
    !/^\[data-accent="/m.test(css));
  check('paler light palettes (blue + violet)',
    css.includes('--mv-primary: #2563eb; --mv-primary-container: #3b82f6;')
    && css.includes('--mv-primary: #7c3aed; --mv-primary-container: #8b5cf6;'));
  check('no hardcoded green on accent surfaces (bug #18 ext)',
    !css.includes('rgba(0, 108, 76') && !css.includes('rgba(45, 190, 140'));
  check('accent surfaces use accent tokens',
    css.includes('color-mix(in srgb, var(--mv-primary-container) 8%, #ffffff)'));
  const barCalls = (appJs.match(/applySystemBars\(\)/g) || []).length;
  check('applySystemBars re-applied on accent change + splash hide (bugs #2/#18)',
    barCalls >= 5, `${barCalls} occurrences`);
  // 19 — rings modest bump only
  check('connected rippling rings modest 68% (bug #19)',
    css.includes('--mv-primary-container) 68%, transparent'));
  check('no round-2 88% ring opacity', !css.includes(') 88%, transparent'));
  // 16 — scroll hardening (layout verified separately in real Chromium)
  // ROUND 4: the document never scrolls; each screen is its own fixed-height
  // scroller (old WebView on the user's POCO X3 would not scroll the document).
  check('document never scrolls; screens are fixed-height scrollers (bug #16)',
    css.includes('html, body { width: 100%; max-width: 100%; overflow: hidden; margin: 0; padding: 0; }')
    && css.includes('.screen.active { display: flex; height: 100vh; height: 100dvh; overflow-y: auto; }'));
  check('no touch-action declaration that could break the chips row (bug #16)',
    !/touch-action\s*:/.test(css));
  // ROUND 4, item 21 — connected inner disc fades out in light mode.
  check('power disc span carries .power-disc class (bug #21)',
    document.querySelector('#power-btn .power-disc') !== null);
  check('connected disc is transparent (bug #21)',
    css.includes('#power-btn.mv-btn-connected .power-disc')
    && css.includes('background: transparent; border-color: transparent;'));
  // ROUND 4, item 24 — neutral surfaces take a pale tint of the accent.
  // The disconnected power disc keeps its pale bg (intentional — it fades
  // out only when connected, bug #21); the page surfaces below must not.
  check('no hardcoded mint page background in index.html (bug #24)',
    !html.includes('bg-[#f0fcf6] dark:bg-[#0b1512]') && !html.includes('bg-[#f0fcf6]/80')
    && !html.includes('bg-surface/85') && !html.includes('hover:bg-[#e4f1ea]')
    && !html.includes('bg-[#e4f1ea]') && !html.includes('from-[#e4f1ea]'));
  check('no hardcoded mint track in app.js (bug #24)', !appJs.includes('bg-[#e4f1ea]'));
  check('system-bars fallback is the only hardcoded mint left in app.js (bug #24)',
    (appJs.match(/#f0fcf6/g) || []).length === 1
    && appJs.includes("color = dark ? '#0b1512' : '#f0fcf6'"));
  check('surface-glass token defined; frosted headers use it (bug #24)',
    html.includes('--mv-surface-glass:') && html.includes('bg-[var(--mv-surface-glass)]'));
  check('body uses the surface token, not a hardcoded color (bug #24)',
    html.includes('bg-surface dark:bg-surface-dim'));
  const lightTint = (css.match(/--mv-surface: color-mix\(in srgb, var\(--mv-primary-container\) 6%, #ffffff\);/g) || []).length;
  check('all 5 light accents tint surfaces pale (bug #24)', lightTint === 5, `${lightTint}/5`);
  const darkTint = (css.match(/--mv-surface: color-mix\(in srgb, var\(--mv-primary\) 7%, #0f1715\);/g) || []).length;
  check('all 5 dark accents tint surfaces but stay dark (bug #24)', darkTint === 5, `${darkTint}/5`);
  check('mint has no surface override — its surfaces stay exactly as now (bug #24)',
    !css.includes('[data-accent="mint"]'));

  // 17. WISH 30 — first-run guided tour (shown once after the first login;
  // section 15's login happened with the flag absent, so it is open now)
  check('tour overlay exists (wish #30)', !!document.getElementById('tour-overlay'));
  check('tour shows after first login (wish #30)', !document.getElementById('tour-overlay').classList.contains('hidden'));
  check('tour step 1 on home, power button target (wish #30)',
    document.getElementById('screen-home').classList.contains('active')
    && document.getElementById('tour-ring').dataset.tourTarget === '#power-btn');
  check('tour card shows step 1 of 3 (wish #30)',
    document.getElementById('tour-step-label').textContent.includes('۱ از ۳')
    && document.getElementById('tour-text').textContent.includes('دکمه‌ی پاور'));
  document.getElementById('tour-next').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tour step 2 on servers, server-row target (wish #30)',
    document.getElementById('screen-servers').classList.contains('active')
    && document.getElementById('tour-ring').dataset.tourTarget.includes('[data-server]'));
  check('tour step 2 does not connect (wish #30)',
    document.getElementById('home-title').textContent === 'غیرفعال');
  document.getElementById('tour-next').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tour step 3 on settings, theme control target (wish #30)',
    document.getElementById('screen-settings').classList.contains('active')
    && document.getElementById('tour-ring').dataset.tourTarget === '#theme-segmented');
  check('last step button says تمام (wish #30)',
    document.getElementById('tour-next').textContent.trim() === 'تمام');
  document.getElementById('tour-next').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tour hidden after تمام (wish #30)', document.getElementById('tour-overlay').classList.contains('hidden'));
  check('tour flag set after completion (wish #30)', window.localStorage.getItem('meta-vpn-tour-done') === '1');
  // Replay row in Settings restarts the tour from step 1.
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.getElementById('tour-replay-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('replay row restarts tour at step 1 (wish #30)',
    !document.getElementById('tour-overlay').classList.contains('hidden')
    && document.getElementById('screen-home').classList.contains('active')
    && document.getElementById('tour-step-label').textContent.includes('۱ از ۳'));
  document.getElementById('tour-skip').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('skip hides the tour (wish #30)', document.getElementById('tour-overlay').classList.contains('hidden'));
  // With the flag set, a later login shows no tour.
  document.querySelector('[data-nav="profile"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  document.getElementById('logout-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  document.getElementById('login-identity').value = 'arshia';
  document.getElementById('login-password').value = '1234';
  document.getElementById('login-password-submit').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tour does NOT show when the flag is set (wish #30)',
    document.getElementById('tour-overlay').classList.contains('hidden')
    && document.getElementById('screen-home').classList.contains('active'));

  // 18. WISH 31 — پیام‌های روز inbox
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  check('messages row exists in settings (wish #31)', !!document.getElementById('messages-row-btn'));
  check('unread badge hidden while 0 (wish #31)', document.getElementById('messages-unread-badge').classList.contains('hidden'));
  document.getElementById('messages-row-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('messages row opens messages screen (wish #31)', document.getElementById('screen-messages').classList.contains('active'));
  check('empty state shows (wish #31)',
    !document.getElementById('messages-empty').classList.contains('hidden')
    && document.getElementById('messages-empty').textContent.includes('هنوز پیامی نرسیده است'));
  document.getElementById('messages-back-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('back returns to settings (wish #31)', document.getElementById('screen-settings').classList.contains('active'));
  // A stored server message renders; the unread badge shows its count.
  window.localStorage.setItem('meta-vpn-server-messages', JSON.stringify([{ title: 'سلام متا', body: 'به‌زودی سرور جدید اضافه می‌شود', date: '۱۸ آذر', read: false }]));
  window.renderMessages();
  check('unread badge shows ۱ for one unread message (wish #31)',
    !document.getElementById('messages-unread-badge').classList.contains('hidden')
    && document.getElementById('messages-unread-badge').textContent.trim() === '۱');
  document.getElementById('messages-row-btn').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('stored message renders in the list (wish #31)',
    document.getElementById('messages-list').textContent.includes('سلام متا')
    && document.getElementById('messages-empty').classList.contains('hidden'));
  check('opening the inbox clears the badge (wish #31)',
    document.getElementById('messages-unread-badge').classList.contains('hidden'));
  document.getElementById('messages-back-btn').dispatchEvent(new window.Event('click', { bubbles: true }));

  // 19. WISH 32 — adblock + direct routing for Iranian sites
  check('adblock toggle exists (wish #32)', !!document.getElementById('setting-adblock'));
  check('direct-ir toggle exists (wish #32)', !!document.getElementById('setting-direct-ir'));
  const adToggle = document.getElementById('setting-adblock');
  check('adblock defaults to off (wish #32)', adToggle.checked === false);
  adToggle.checked = true;
  adToggle.dispatchEvent(new window.Event('change', { bubbles: true }));
  check('adblock state persists in localStorage (wish #32)', window.localStorage.getItem('meta-vpn-adblock') === '1');
  const irToggle = document.getElementById('setting-direct-ir');
  check('direct-ir defaults to off (wish #32)', irToggle.checked === false);
  irToggle.checked = true;
  irToggle.dispatchEvent(new window.Event('change', { bubbles: true }));
  check('direct-ir state persists in localStorage (wish #32)', window.localStorage.getItem('meta-vpn-direct-ir') === '1');

  // 20. WISH 20 v2 — in-app color palette ("مداد رنگی"): a bottom sheet
  // (SV square + hue strip + live preview + shades), NOT the native OS
  // color sheet (v1 was rejected as ugly). The draft lives only in the
  // sheet until «تأیید»; «لغو» discards it. jsdom cannot resolve
  // stylesheet custom properties in getComputedStyle (proven: switching
  // to blue leaves --mv-primary at the mint value), so jsdom checks
  // assert the generated palette + wiring here; REAL computed
  // --mv-primary in light AND dark is asserted in the Chromium harness
  // (color-palette-verification/harness.mjs, palette mode).
  const swatch = document.getElementById('accent-custom-swatch');
  const sheet = document.getElementById('palette-sheet');
  check('custom pencil entry exists (wish #20 v2)', !!swatch);
  check('palette sheet exists, hidden by default (wish #20 v2)', !!sheet && sheet.classList.contains('hidden'));
  check('no native color input anywhere (wish #20 v2)', !document.querySelector('input[type="color"]'));
  check('pencil icon shown on the entry while a preset is active (wish #20 v2)',
    !!swatch.querySelector('.mv-custom-pencil') && !swatch.querySelector('.mv-custom-pencil').classList.contains('hidden'));
  document.querySelector('[data-nav="settings"]').dispatchEvent(new window.Event('click', { bubbles: true, cancelable: true }));
  swatch.dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tapping the pencil opens the palette sheet (wish #20 v2)', !sheet.classList.contains('hidden'));
  const hexLabel = document.getElementById('palette-preview-hex');
  const preview = document.getElementById('palette-preview');
  check('live preview shows the current accent hex (wish #20 v2)',
    hexLabel && hexLabel.textContent.trim() === '#2DBE8C'
    && (preview.style.background === '#2dbe8c' || preview.style.background.includes('45, 190, 140')));
  check('five suggested shades rendered (wish #20 v2)',
    document.querySelectorAll('#palette-shades .palette-shade').length === 5);
  // Drag the SV square: stub the rect (jsdom has no layout) and dispatch
  // the pointer event the sheet listens for.
  const sv = document.getElementById('palette-sv');
  sv.getBoundingClientRect = () => ({ left: 0, top: 0, width: 200, height: 200, right: 200, bottom: 200, x: 0, y: 0 });
  const downType = typeof window.PointerEvent !== 'undefined' ? 'pointerdown' : 'mousedown';
  sv.dispatchEvent(new window.MouseEvent(downType, { clientX: 200, clientY: 0, bubbles: true }));
  // Top-right corner = full saturation + full brightness at the mint hue.
  check('dragging the SV square updates the live preview + hex (wish #20 v2)',
    hexLabel.textContent.trim() !== '#2DBE8C'
    && hexLabel.textContent.trim().startsWith('#00FF')
    && document.getElementById('palette-sv-thumb').style.left === '100%'
    && document.getElementById('palette-sv-thumb').style.top === '0%');
  // Drag the hue strip to blue.
  const hue = document.getElementById('palette-hue');
  hue.getBoundingClientRect = () => ({ left: 0, top: 0, width: 360, height: 16, right: 360, bottom: 16, x: 0, y: 0 });
  hue.dispatchEvent(new window.MouseEvent(downType, { clientX: 240, clientY: 8, bubbles: true }));
  check('dragging the hue strip changes the hue (wish #20 v2)',
    hexLabel.textContent.trim() === '#0000FF');
  // A suggested shade sets the draft.
  document.querySelector('#palette-shades .palette-shade').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('tapping a suggested shade updates the draft (wish #20 v2)',
    hexLabel.textContent.trim() !== '#0000FF' && hexLabel.textContent.trim().startsWith('#'));
  // Cancel discards: sheet closes, accent + storage untouched.
  document.getElementById('palette-cancel').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('cancel closes the sheet without applying (wish #20 v2)',
    sheet.classList.contains('hidden')
    && document.documentElement.dataset.accent === 'mint'
    && window.localStorage.getItem('meta-vpn-accent') !== 'custom');
  // Reopen, pick violet, confirm: applies + persists.
  swatch.dispatchEvent(new window.Event('click', { bubbles: true }));
  sv.dispatchEvent(new window.MouseEvent(downType, { clientX: 170, clientY: 50, bubbles: true }));
  hue.dispatchEvent(new window.MouseEvent(downType, { clientX: 280, clientY: 8, bubbles: true }));
  const pickedHex = hexLabel.textContent.trim().toLowerCase();
  document.getElementById('palette-confirm').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('confirm closes the sheet and applies the custom accent (wish #20 v2)',
    sheet.classList.contains('hidden') && document.documentElement.dataset.accent === 'custom');
  const customStyle = document.getElementById('mv-custom-accent');
  check('generated custom palette style exists (wish #20 v2)', !!customStyle);
  check('custom palette carries the picked color as container (wish #20 v2)',
    customStyle && customStyle.textContent.includes(`--mv-primary-container:${pickedHex}`));
  check('custom palette has light + dark rules with item-24 surfaces (wish #20 v2)',
    customStyle && customStyle.textContent.includes(':root[data-accent="custom"]')
    && customStyle.textContent.includes('.dark[data-accent="custom"]')
    && customStyle.textContent.includes('color-mix(in srgb, var(--mv-primary-container) 6%, #ffffff)')
    && customStyle.textContent.includes('color-mix(in srgb, var(--mv-primary) 7%, #0f1715)'));
  check('custom accent persists in localStorage (wish #20 v2)',
    window.localStorage.getItem('meta-vpn-accent') === 'custom'
    && window.localStorage.getItem('meta-vpn-custom-color') === pickedHex);
  check('entry shows the picked color while custom is active (wish #20 v2)',
    swatch.style.background === pickedHex
    || swatch.style.background.includes(`${parseInt(pickedHex.slice(1, 3), 16)}, ${parseInt(pickedHex.slice(3, 5), 16)}, ${parseInt(pickedHex.slice(5, 7), 16)}`));
  check('pencil hidden, check shown on the entry while custom is active (wish #20 v2)',
    swatch.querySelector('.mv-custom-pencil').classList.contains('hidden')
    && !swatch.querySelector('.mv-accent-check').classList.contains('hidden'));
  check('exactly one accent check visible, on the custom entry (wish #20 v2)',
    visibleChecks().length === 1
    && visibleChecks()[0].closest('[data-accent-btn]').dataset.accentBtn === 'custom');
  // Dark mode: the same pick also re-themes dark (dark rule present).
  document.querySelector('[data-theme-btn="dark"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  swatch.dispatchEvent(new window.Event('click', { bubbles: true }));
  hue.getBoundingClientRect = () => ({ left: 0, top: 0, width: 360, height: 16, right: 360, bottom: 16, x: 0, y: 0 });
  hue.dispatchEvent(new window.MouseEvent(downType, { clientX: 10, clientY: 8, bubbles: true }));
  const darkHex = hexLabel.textContent.trim().toLowerCase();
  document.getElementById('palette-confirm').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('custom palette re-derives in dark mode (wish #20 v2)',
    document.documentElement.classList.contains('dark')
    && customStyle.textContent.includes(`--mv-primary-container:${darkHex}`)
    && customStyle.textContent.includes('.dark[data-accent="custom"]'));
  document.querySelector('[data-theme-btn="light"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  // Persistence across a reload: fresh JSDOM seeded with the stored keys.
  const dom2 = new JSDOM(html, {
    url: 'http://localhost/', pretendToBeVisual: true, virtualConsole: vc,
    runScripts: 'dangerously', beforeParse(window2) { window2.tailwind = { config: {} }; },
  });
  const win2 = dom2.window; const doc2 = win2.document;
  vm.runInContext(appJs, dom2.getInternalVMContext());
  win2.localStorage.setItem('meta-vpn-logged-in', '1');
  win2.localStorage.setItem('meta-vpn-accent', 'custom');
  win2.localStorage.setItem('meta-vpn-custom-color', '#7c3aed');
  doc2.dispatchEvent(new win2.Event('DOMContentLoaded'));
  check('custom color restores across reload (wish #20 v2)',
    doc2.documentElement.dataset.accent === 'custom'
    && !!doc2.getElementById('mv-custom-accent')
    && doc2.getElementById('mv-custom-accent').textContent.includes('--mv-primary-container:#7c3aed'));
  // Switching to a preset clears the custom state.
  document.querySelector('[data-accent-btn="mint"]').dispatchEvent(new window.Event('click', { bubbles: true }));
  check('switching to a preset clears the custom state (wish #20 v2)',
    document.documentElement.dataset.accent === 'mint'
    && customStyle.textContent === ''
    && window.localStorage.getItem('meta-vpn-accent') === 'mint');
  check('mint default unchanged (wish #20 v2)',
    !css.includes('[data-accent="custom"]')
    && html.includes('--mv-primary-container: #2dbe8c'));

  console.log(failures === 0 ? '\nALL SMOKE TESTS PASSED' : `\n${failures} SMOKE TEST(S) FAILED`);
  process.exit(failures === 0 ? 0 : 1);
})().catch((e) => { console.error('HARNESS ERROR', e); process.exit(2); });
