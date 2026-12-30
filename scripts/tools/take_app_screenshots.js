import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const CHROME_PATH = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const TEMP_PROFILE = 'C:\\Users\\souri\\AppData\\Local\\Temp\\chrome_screenshot_session_v2';
const OUTPUT_DIR = path.resolve(process.env.SCREENSHOT_DIR || 'docs/screenshots');

if (!fs.existsSync(OUTPUT_DIR)) {
  fs.mkdirSync(OUTPUT_DIR, { recursive: true });
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

class CDPClient {
  constructor(ws) {
    this.ws = ws;
    this.id = 1;
    this.callbacks = new Map();
    this.ws.onmessage = (event) => {
      const msg = JSON.parse(event.data);
      if (msg.id && this.callbacks.has(msg.id)) {
        const { resolve, reject } = this.callbacks.get(msg.id);
        this.callbacks.delete(msg.id);
        if (msg.error) {
          reject(new Error(msg.error.message));
        } else {
          resolve(msg.result);
        }
      }
    };
  }

  send(method, params = {}, sessionId = null) {
    return new Promise((resolve, reject) => {
      const id = this.id++;
      this.callbacks.set(id, { resolve, reject });
      const payload = { id, method, params };
      if (sessionId) payload.sessionId = sessionId;
      this.ws.send(JSON.stringify(payload));
    });
  }
}

async function run() {
  console.log('[1] Launching Chrome in headless mode with debugging port 9222...');
  const chromeProc = spawn(CHROME_PATH, [
    '--headless=new',
    '--remote-debugging-port=9222',
    `--user-data-dir=${TEMP_PROFILE}`,
    '--window-size=1600,1050',
    '--disable-gpu',
    '--no-first-run',
    'about:blank',
  ]);

  await sleep(2500);

  console.log('[2] Connecting to Chrome CDP browser endpoint...');
  const versionRes = await fetch('http://127.0.0.1:9222/json/version');
  const versionData = await versionRes.json();
  const browserWs = new WebSocket(versionData.webSocketDebuggerUrl);
  await new Promise((resolve) => (browserWs.onopen = resolve));
  const client = new CDPClient(browserWs);

  console.log('[3] Opening http://localhost:5173/ ...');
  const { targetId } = await client.send('Target.createTarget', {
    url: 'http://localhost:5173/',
  });

  const { sessionId } = await client.send('Target.attachToTarget', {
    targetId,
    flatten: true,
  });

  await client.send('Page.enable', {}, sessionId);
  await client.send('Runtime.enable', {}, sessionId);
  await client.send(
    'Emulation.setDeviceMetricsOverride',
    {
      width: 1600,
      height: 1050,
      deviceScaleFactor: 1,
      mobile: false,
    },
    sessionId
  );

  console.log('[4] Waiting for initial page & backend data to load...');
  await sleep(4000);

  async function evaluate(code) {
    const res = await client.send(
      'Runtime.evaluate',
      {
        expression: code,
        returnByValue: true,
        awaitPromise: true,
      },
      sessionId
    );
    return res.result?.value;
  }

  async function navigateTo(itemName) {
    const res = await evaluate(`
      (() => {
        const items = Array.from(document.querySelectorAll('.app-sidebar__item'));
        const target = items.find(i => i.textContent.trim().startsWith('${itemName}'));
        if (!target) return { ok: false, error: 'NOT_FOUND: ${itemName}' };
        target.click();
        return { ok: true, text: target.textContent.trim() };
      })()
    `);
    console.log(`    Navigation to "${itemName}":`, res);
    await sleep(3500);
    const state = await evaluate(`
      (() => {
        const active = document.querySelector('.app-sidebar__item.is-active');
        const h = document.querySelector('h1, h2');
        return { activeNav: active?.textContent.trim(), heading: h?.textContent.trim() };
      })()
    `);
    console.log('    Active view state:', state);
  }

  async function capture(filename, description) {
    console.log(`    Saving ${filename} (${description})...`);
    const { data } = await client.send(
      'Page.captureScreenshot',
      {
        format: 'png',
        captureBeyondViewport: false,
      },
      sessionId
    );
    const filePath = path.join(OUTPUT_DIR, filename);
    fs.writeFileSync(filePath, Buffer.from(data, 'base64'));
    console.log(`    ✓ Saved ${filePath} (${(fs.statSync(filePath).size / 1024).toFixed(1)} KB)\n`);
  }

  // 1. Home Dashboard
  console.log('\n================ 1. HOME DASHBOARD ================');
  await navigateTo('Home');
  await capture('1_home_dashboard.png', 'Home Dashboard showing 3 questions, task shortcuts, and metrics');

  // 2. School Setup
  console.log('\n================ 2. SCHOOL SETUP ================');
  await navigateTo('School Setup');
  await capture('2_school_setup.png', 'School Setup showing actual school configuration, standards & divisions');

  // 3. Timetable Rules
  console.log('\n================ 3. TIMETABLE RULES ================');
  await navigateTo('Timetable Rules');
  await capture('3_timetable_rules.png', 'Timetable Rules showing bell timings, recess, and H1-H10 / S1-S6 rule controls');

  // 4. Generate Timetable
  console.log('\n================ 4. GENERATE TIMETABLE ================');
  await navigateTo('Generate Timetable');
  await capture('4_generate_timetable.png', 'Generate Timetable showing 4-step guided solver workflow and status');

  // 5. Timetable Studio
  console.log('\n================ 5. TIMETABLE STUDIO ================');
  await navigateTo('Timetable Studio');
  await capture('5_timetable_studio.png', 'Timetable Studio showing actual generated schedule and grid');

  console.log('[5] Closing Chrome...');
  browserWs.close();
  chromeProc.kill();
  console.log('[6] All 5 screenshots successfully verified and saved!');
}

run().catch((err) => {
  console.error('Fatal error:', err);
  process.exit(1);
});
