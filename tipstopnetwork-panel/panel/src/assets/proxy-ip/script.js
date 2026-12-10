const TTN_ICON_PATHS = {"add_circle": "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 8v8M8 12h8\"/>", "autorenew": "<path d=\"M20 12a8 8 0 1 1-2.3-5.6\"/><path d=\"M20 3v5h-5\"/>", "cancel": "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"m9 9 6 6M15 9l-6 6\"/>", "check_circle": "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"m8.5 12.5 2.5 2.5 5-6\"/>", "clock_loader_40": "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 7v5l3 2\"/>", "close": "<path d=\"M6 6l12 12M18 6 6 18\"/>", "cloud_download": "<path d=\"M7 18a4.5 4.5 0 1 1 .6-8.96A6 6 0 0 1 19 11a3.5 3.5 0 0 1-1 6.9\"/><path d=\"M12 12v7M8.5 16 12 19.5 15.5 16\"/>", "cloud_upload": "<path d=\"M7 18a4.5 4.5 0 1 1 .6-8.96A6 6 0 0 1 19 11a3.5 3.5 0 0 1-1 6.9\"/><path d=\"M12 19v-7M8.5 15.5 12 12l3.5 3.5\"/>", "code_xml": "<path d=\"m8 8-4 4 4 4M16 8l4 4-4 4M13.5 5l-3 14\"/>", "content_copy": "<rect x=\"9\" y=\"9\" width=\"11\" height=\"11\" rx=\"2\"/><path d=\"M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1\"/>", "dashboard": "<rect x=\"3\" y=\"3\" width=\"8\" height=\"8\" rx=\"2\"/><rect x=\"13\" y=\"3\" width=\"8\" height=\"5\" rx=\"2\"/><rect x=\"13\" y=\"10\" width=\"8\" height=\"11\" rx=\"2\"/><rect x=\"3\" y=\"13\" width=\"8\" height=\"8\" rx=\"2\"/>", "data_usage": "<path d=\"M4 20V10M10 20V4M16 20v-8M22 20H2\"/>", "delete": "<path d=\"M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v6M14 11v6\"/>", "dns": "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M3 12h18M12 3a15 15 0 0 1 0 18M12 3a15 15 0 0 0 0 18\"/>", "download": "<path d=\"M12 4v11M7 11l5 5 5-5M4 20h16\"/>", "draft": "<path d=\"M6 3h8l4 4v14H6z\"/><path d=\"M14 3v4h4M9 12h6M9 16h6\"/>", "error": "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 8v5M12 16.5v.1\"/>", "fingerprint": "<path d=\"M5.5 10a7 7 0 0 1 13 0c0 3-.5 5-1.5 7M8.5 10a3.5 3.5 0 0 1 7 0c0 4-.8 6.5-2 9M12 10v5c0 2-.3 3.5-1 5\"/>", "help": "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M9.5 9.5A2.5 2.5 0 1 1 12 14v1M12 18.5v.1\"/>", "info": "<circle cx=\"12\" cy=\"12\" r=\"9\"/><path d=\"M12 11v6M12 7.5v.1\"/>", "key_vertical": "<circle cx=\"12\" cy=\"8\" r=\"4\"/><path d=\"M12 12v9M12 17h4M12 21h3\"/>", "keyboard_arrow_down": "<path d=\"m6 9 6 6 6-6\"/>", "link": "<path d=\"M10 14a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-1.7 1.7\"/><path d=\"M14 10a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7l1.7-1.7\"/>", "logout": "<path d=\"M15 4h3a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-3\"/><path d=\"M10 8l-4 4 4 4M6 12h11\"/>", "open_in_new": "<path d=\"M14 4h6v6M20 4 11 13\"/><path d=\"M19 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1h5\"/>", "qr_code": "<rect x=\"3\" y=\"3\" width=\"7\" height=\"7\" rx=\"1\"/><rect x=\"14\" y=\"3\" width=\"7\" height=\"7\" rx=\"1\"/><rect x=\"3\" y=\"14\" width=\"7\" height=\"7\" rx=\"1\"/><path d=\"M14 14h3v3h-3zM21 14v.1M14 21v.1M18 18h3v3h-3z\"/>", "refresh": "<path d=\"M20 12a8 8 0 1 1-2.3-5.6\"/><path d=\"M20 3v5h-5\"/>", "save": "<path d=\"M5 3h11l3 3v15H5z\"/><path d=\"M8 3v5h7V3M8 21v-7h8v7\"/>", "settings": "<circle cx=\"12\" cy=\"12\" r=\"3.2\"/><path d=\"M12 2.8v3M12 18.2v3M2.8 12h3M18.2 12h3M5.5 5.5l2.1 2.1M16.4 16.4l2.1 2.1M18.5 5.5l-2.1 2.1M7.6 16.4l-2.1 2.1\"/>", "settings_backup_restore": "<path d=\"M4 12a8 8 0 1 1 2.3 5.6\"/><path d=\"M4 21v-5h5\"/><circle cx=\"12\" cy=\"12\" r=\"2.5\"/>", "share": "<circle cx=\"6\" cy=\"12\" r=\"2.5\"/><circle cx=\"18\" cy=\"5\" r=\"2.5\"/><circle cx=\"18\" cy=\"19\" r=\"2.5\"/><path d=\"m8.2 10.8 7.6-4.6M8.2 13.2l7.6 4.6\"/>", "smart_toy": "<rect x=\"4\" y=\"8\" width=\"16\" height=\"11\" rx=\"3\"/><path d=\"M12 8V4M8 4h8\"/><circle cx=\"9\" cy=\"13\" r=\".6\" fill=\"currentColor\"/><circle cx=\"15\" cy=\"13\" r=\".6\" fill=\"currentColor\"/><path d=\"M9 17h6\"/>", "terminal": "<rect x=\"3\" y=\"4\" width=\"18\" height=\"16\" rx=\"2\"/><path d=\"m7 9 3 3-3 3M13 15h4\"/>", "tune": "<path d=\"M5 7h9M18 7h1M5 12h3M12 12h7M5 17h11M20 17h-1\"/><circle cx=\"16\" cy=\"7\" r=\"2\"/><circle cx=\"10\" cy=\"12\" r=\"2\"/><circle cx=\"18\" cy=\"17\" r=\"2\"/>", "upgrade": "<path d=\"M12 19V5M6 11l6-6 6 6M5 21h14\"/>", "upload": "<path d=\"M12 15V4M7 9l5-5 5 5M4 20h16\"/>", "verified": "<path d=\"M12 3l2.2 2 2.9-.4 1 2.8 2.7 1.2-1.1 2.7 1.1 2.7-2.7 1.2-1 2.8-2.9-.4L12 20l-2.2-2-2.9.4-1-2.8L3.2 14l1.1-2.7L3.2 8.6 5.9 7.4l1-2.8 2.9.4z\"/><path d=\"m9 12 2 2 4-4\"/>", "visibility": "<path d=\"M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/>", "visibility_off": "<path d=\"M4 4l16 16\"/><path d=\"M10.6 6.1A9.8 9.8 0 0 1 12 6c6 0 9.5 6 9.5 6a17 17 0 0 1-3 3.7M6.6 7.3A16.4 16.4 0 0 0 2.5 12S6 18 12 18c1.5 0 2.9-.4 4.1-1\"/><path d=\"M9.9 9.9a3 3 0 0 0 4.2 4.2\"/>", "login": "<path d=\"M14 4h3a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-3\"/><path d=\"m10 8 4 4-4 4M14 12H3\"/>", "flash_on": "<path d=\"M13 2 4.5 13.5H11L9.5 22 19 10h-6.5z\"/>"};
function ttnIconSvg(name) {
    return '<svg class="ttn-icon" data-icon="' + name + '" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false">' + (TTN_ICON_PATHS[name] || TTN_ICON_PATHS.info) + '</svg>';
}
function setTtnIcon(el, name) {
    if (!el) return;
    if (el.tagName && el.tagName.toLowerCase() === 'svg') {
        el.dataset.icon = name;
        el.innerHTML = TTN_ICON_PATHS[name] || TTN_ICON_PATHS.info;
    } else {
        el.innerHTML = ttnIconSvg(name);
    }
}
loadGeoData();

async function loadGeoData() {
    const tableBody = document.querySelector("#geo-table tbody");

    try {
        const res = await fetch("./proxy-ip/get");
        const { success, body, message } = await res.json();

        if (!success) {
            throw new Error(`Fetching Proxy IPs failed at ${res.url} - ${message}`);
        }

        if (!body.length) {
            const cell = elm('td', {
                textContent: 'Failed to get Proxy IPs',
                colSpan: '5'
            });
            const row = elm('tr', {}, [cell]);

            tableBody.innerHTML = '';
            tableBody.appendChild(row);
            return;
        }

        tableBody.innerHTML = '';

        body.forEach((item, index) => {
            const indexCell = elm('td', { textContent: String(index + 1) });

            const copyIcon = createIcon('content_copy', 'Copy to clipboard');
            const ipText = document.createTextNode(` ${item.ip || '-'}`);
            const testIcon = createIcon('flash_on', 'Test IP');
            const ipCell = elm('td', {}, [copyIcon, ipText, testIcon]);

            const healthRateCell = elm('td', { textContent: '-' });
            const avgLatencyCell = elm('td', { textContent: '-' });
            const flag = item.countryCode
                ? String.fromCodePoint(...[...item.countryCode].map(c => 0x1F1E6 + c.charCodeAt(0) - 65))
                : '';

            const countryCell = elm('td', { textContent: `${flag} ${item.country || '-'}` });
            const cityCell = elm('td', { textContent: item.city || '-' });
            const ispCell = elm('td', { textContent: item.isp || '-' });

            copyIcon.addEventListener('click', () => copyToClipboard(item.ip));
            testIcon.addEventListener('click', () => testIp(item.ip, healthRateCell, avgLatencyCell));
            const row = elm('tr', {}, [indexCell, ipCell, healthRateCell, avgLatencyCell, countryCell, cityCell, ispCell]);
            tableBody.appendChild(row);
        });

    } catch (err) {
        const cell = elm('td', { colSpan: '5', textContent: `Error: ${err.message}` });
        const row = elm('tr', {}, [cell]);
        tableBody.innerHTML = '';
        tableBody.appendChild(row);
        console.error(err);
    }
}

function copyToClipboard(text) {
    navigator.clipboard.writeText(text)
        .then(() => alert('✅ Copied to clipboard:\n\n' + text))
        .catch(error => console.error('Failed to copy:', error));
}

function testIp(ip, healthyCell, avgLatencyCell) {
    document.body.classList.add('is-loading');
    fetch(`./proxy-ip/test?target=${ip}`)
        .then(res => res.json())
        .then(({ success, status, message, body }) => {
            if (!success) {
                throw new Error(`Failed with status ${status} - ${message}`);
            }

            const { successRate, avgLatencyMs } = body;
            healthyCell.textContent = successRate;
            avgLatencyCell.textContent = avgLatencyMs;
            document.body.classList.remove('is-loading');
        })
        .catch((error) => console.error(`Failed to test IP: ${error}`));
}

function elm(tag, props = {}, children = []) {
    const node = document.createElement(tag);
    Object.assign(node, props);
    node.append(...[].concat(children));
    return node;
}

const createIcon = (name, title) => {
    const wrap = elm('span', { className: 'ttn-icon-wrap', title });
    wrap.innerHTML = ttnIconSvg(name);
    const icon = wrap.firstElementChild;
    icon.setAttribute('role', 'button');
    return icon;
};