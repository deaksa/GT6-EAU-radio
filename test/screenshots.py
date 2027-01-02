"""Takes the README's screenshots: python3 test/screenshots.py docs/screenshots
The stations, frequencies and logos are invented, because real logos are copyrighted and real frequencies give away a place."""
import asyncio, json, pathlib, re, sys
from playwright.async_api import async_playwright
ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = pathlib.Path(sys.argv[1]); OUT.mkdir(exist_ok=True, parents=True)
TYPES = {'html': 'text/html', 'js': 'text/javascript', 'css': 'text/css', 'woff2': 'font/woff2'}
# name, RDS name, frequency in 10 kHz, logo background and shape (none: the app shows its own placeholder)
STATIONS = [
    ('Harbour FM', 'HARBOUR', 8840, '#0f5c7a', '<path d="M20 62q15-16 30 0t30 0" fill="none" stroke="#fff" stroke-width="8"/><circle cx="50" cy="34" r="12" fill="#ffd166"/>'),
    ('Radio Meridian', 'MERIDIAN', 9020, '#b3323f', '<g fill="none" stroke="#fff" stroke-width="6"><circle cx="50" cy="50" r="28"/><path d="M50 22v56M22 50h56"/></g>'),
    ('Night Owl', 'NIGHTOWL', 9170, '#2d2a55', '<g fill="#ffd166"><circle cx="35" cy="48" r="13"/><circle cx="65" cy="48" r="13"/></g><path d="M44 66h12l-6 12z" fill="#fff"/>'),
    ('Classic Wave', 'CL WAVE', 9360, '#e9e2d0', '<g fill="#3b2f2f"><path d="M26 30h8v40h-8zM42 20h8v60h-8zM58 34h8v32h-8zM74 42h8v16h-8z"/></g>'),
    ('Green Valley', 'GREENVAL', 9550, '#1f7a4d', '<path d="M12 74l24-40 16 24 12-16 24 32z" fill="#fff"/>'),
    ('Pulse 97', 'PULSE 97', 9700, '#f26b21', '<path d="M12 52h20l10-26 16 50 10-24h20" fill="none" stroke="#fff" stroke-width="8"/>'),
    ('Talk Six', 'TALK SIX', 9890, '#3c4a5a', '<path d="M22 26h56v36H50L36 76V62H22z" fill="#fff"/>'),
    ('Velvet Jazz', 'VELVET', 10060, '#6b2d6b', '<path d="M42 66V26l30-6v38" fill="none" stroke="#fff" stroke-width="7"/><circle cx="34" cy="67" r="10" fill="#fff"/><circle cx="64" cy="59" r="10" fill="#fff"/>'),
    ('Campus Radio', 'CAMPUS', 10280, '', ''),
    ('Daybreak', 'DAYBREAK', 10470, '#f4b41a', '<path d="M22 64a28 28 0 0 1 56 0z" fill="#fff"/><path d="M12 72h76" stroke="#fff" stroke-width="6"/>'),
    ('Metro Beat', 'METROBT', 10610, '#111', '<path d="M22 74V28l28 30 28-30v46" fill="none" stroke="#35d0ba" stroke-width="10"/>'),
    ('Old Town', 'OLD TOWN', 10750, '', ''),
]
PRESETS = [dict(id=f's{i}', name=n, freq=f, band='FM', logo=f'l{i}.svg' if c else '', rds=r) for i, (n, r, f, c, _) in enumerate(STATIONS)]
MOCK, n = re.subn(r'const FM = \{.*?\};', lambda _: 'const FM = ' + json.dumps({f: r for _, r, f, _, _ in STATIONS}) + ';',
                  (ROOT/'test/mock.js').read_text('utf-8'))
assert n == 1, 'the station list in mock.js has moved'

async def serve(route):
    p = route.request.url.split('radio.local/')[1]
    if p.startswith('logos/'):
        *_, colour, shape = STATIONS[int(re.search(r'l(\d+)', p)[1])]
        return await route.fulfill(content_type='image/svg+xml', body=f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100"><rect width="100" height="100" fill="{colour}"/>{shape}</svg>')
    body = (ROOT/'assets'/p).read_bytes()
    if p == 'app.js': body = MOCK.encode() + b'\n' + body.replace(b'settle: 900, name: 2600', b'settle: 90, name: 200')
    await route.fulfill(body=body, content_type=TYPES[p.split('.')[-1]] + '; charset=utf-8')

async def main():
    async with async_playwright() as pw:
        b = await pw.chromium.launch()
        async def page(data):
            c = await b.new_context(viewport=dict(width=1280, height=480), device_scale_factor=1.5, has_touch=True)  # 1920x720 on the unit
            await c.route('**/*', serve); await c.add_init_script(f'localStorage.p={json.dumps(json.dumps(data))}')
            p = await c.new_page(); await p.goto('https://radio.local/index.html')
            await p.evaluate("Native.tune(9700, true)"); await p.wait_for_timeout(300)
            return p
        p = await page(PRESETS); await p.screenshot(path=OUT/'main.png')
        await p.click('#editBtn'); await p.click('.tile[data-id=s5]'); await p.wait_for_timeout(200); await p.screenshot(path=OUT/'editor.png')
        p = await page([]); await p.click('text=Scan for stations')
        await p.wait_for_selector('text=Tap a station to leave', timeout=20000); await p.screenshot(path=OUT/'scan.png')
        await b.close()
asyncio.run(main())
