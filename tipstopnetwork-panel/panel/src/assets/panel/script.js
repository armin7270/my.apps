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
const defaultHttpsPorts = [443, 8443, 2053, 2083, 2087, 2096];
const defaultHttpPorts = [80, 8080, 8880, 2052, 2082, 2086, 2095];
const proxyForm = document.getElementById('configForm');
const [
    selectElements,
    numInputElements,
    inputElements,
    textareaElements,
    checkboxElements
] = [
    'select',
    'input[type=number]',
    'input:not([type=file])',
    'textarea',
    'input[type=checkbox]'
].map(query => proxyForm.querySelectorAll(query));

/* v1.1.1: every password/secret field is masked by default; the eye
   reveals it only on tap, and fields re-mask on page show (bfcache). */
function maskSecretInput(input) {
    if (!input) return;
    input.type = 'password';
    const eye = input.parentElement?.querySelector?.('.secret-eye, .show-hide');
    if (eye) setTtnIcon(eye, 'visibility_off');
}
function maskAllSecrets() {
    document.querySelectorAll('input[data-secret], #newPassword, #confirmPassword')
        .forEach(maskSecretInput);
}
function initSecretToggles() {
    document.querySelectorAll('input[data-secret]').forEach(input => {
        maskSecretInput(input);
        if (input.closest('.secret-wrapper')) return;
        const wrap = document.createElement('span');
        wrap.className = 'secret-wrapper';
        input.parentNode.insertBefore(wrap, input);
        wrap.appendChild(input);
        const eye = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
        eye.setAttribute('class', 'ttn-icon secret-eye');
        eye.setAttribute('viewBox', '0 0 24 24');
        eye.setAttribute('fill', 'none');
        eye.setAttribute('stroke', 'currentColor');
        eye.setAttribute('stroke-width', '1.9');
        eye.setAttribute('stroke-linecap', 'round');
        eye.setAttribute('stroke-linejoin', 'round');
        eye.setAttribute('aria-hidden', 'true');
        setTtnIcon(eye, 'visibility_off');
        eye.onclick = () => {
            const show = input.type === 'password';
            input.type = show ? 'text' : 'password';
            setTtnIcon(eye, show ? 'visibility' : 'visibility_off');
        };
        wrap.appendChild(eye);
    });
}
/* v1.1.1: modals live inside .form-container cards whose
   backdrop-filter makes them the containing block for position:fixed,
   so the Set Password modal rendered in-flow far down the page
   (gray frame, error below the fold). Hoist modals to <body>. */
document.querySelectorAll('.modal').forEach(m => document.body.appendChild(m));
initSecretToggles();
window.addEventListener('pageshow', maskAllSecrets);

getUsage();
initPanel();
fetchIPInfo();

async function initPanel(settings, tgSettings, subscriptions, clients) {
    try {
        if (!settings) {
            const nocache = Date.now();
            const res = await fetch(`./panel/settings?nocache=${nocache}`, { cache: 'no-store' });
            const { success, status, message, body } = await res.json();

            if (status === 401 && !body.isPassSet) {
                const closeBtn = document.querySelector('.modal-close');
                openResetPass();
                closeBtn.style.visibility = 'hidden';
            }

            if (!success) {
                throw new Error(`status ${status} - ${message}`);
            }

            applyPanelRole(body.role);
            settings = body.proxySettings;
            tgSettings = body.telegramSettings;
            subscriptions = body.subscriptions;
            clients = body.clients;
            checkVersion(settings.panelVersion);
        }

        renderPanel(settings, tgSettings, subscriptions, clients);
    } catch (error) {
        console.error('Panel initiation error:', error);
    }
}

async function getUsage() {
    try {
        const nocache = Date.now();
        const res = await fetch(`./panel/usage?nocache=${nocache}`, { cache: 'no-store' });
        const { success, status, message, body } = await res.json();

        if (!success) {
            throw new Error(`status ${status} - ${message}`);
        }

        const { total, worker } = body;
        const totalReq = document.getElementById('total-usage');
        totalReq.textContent = total.toLocaleString('en-US');
        totalReq.style.fontSize = 'larger';
        const totalPct = document.getElementById('total-pct');
        const totalPctVal = Math.ceil(Number(total) / 100000 * 100);
        totalPct.textContent = totalPctVal;
        if (totalPctVal > 80) totalPct.style.color = 'var(--red)';

        const panelReq = document.getElementById('panel-usage');
        panelReq.textContent = worker.toLocaleString('en-US');
        panelReq.style.fontSize = 'larger';
        const panelPct = document.getElementById('panel-pct');
        const panelPctVal = Math.ceil(Number(worker) / 100000 * 100);
        panelPct.textContent = panelPctVal;
        if (panelPctVal > 80) panelPct.style.color = 'var(--red)';

        /* v0.5 dashboard hero: same real usage data, no extra request. */
        const heroUsage = document.getElementById('hero-usage');
        const heroPct = document.getElementById('hero-usage-pct');
        const heroBar = document.getElementById('hero-usage-bar');
        if (heroUsage) heroUsage.textContent = Number(worker).toLocaleString('en-US');
        if (heroPct) heroPct.textContent = `${panelPctVal}% `;
        if (heroBar) {
            heroBar.style.width = `${Math.min(100, Math.max(0, Number(worker) / 100000 * 100))}%`;
            if (panelPctVal > 80) heroBar.classList.add('usage-high');
        }
    } catch (error) {
        console.error('Failed to get usage from API:', error);
    }
}

async function checkVersion(panelVersion) {
    // TipsTopNetwork: upstream (BPB) version check / auto-update is
    // disabled. The Update button stays disabled; new panel versions
    // are installed through the TipsTopNetwork Installer Wizard.
    return;
}

function isNewerVersion(latest, current) {
    const lv = latest.split('.').map(Number);
    const cv = current.split('.').map(Number);

    for (let i = 0; i < Math.max(lv.length, cv.length); i++) {
        const l = lv[i] ?? 0;
        const c = cv[i] ?? 0;
        if (l > c) return true;
        if (l < c) return false;
    }

    return false;
}

function renderPanel(proxySettings, tgSettings, subscriptions, clients) {
    const {
        securePath,
        ports,
        xrayUdpNoises,
        remoteSettings
    } = proxySettings;

    const path = encodeURIComponent(securePath);
    const currentPath = window.location.pathname;
    const isPanelRoute = /\/panel\/?$/.test(currentPath);
    if (isPanelRoute && path !== currentPath.split('/')[1]) {
        setTimeout(() => {
            window.location.href = `../${path}/panel`;
        }, 1000);
    }

    const dohUrl = new URL(`./dns-query`, window.location.href);
    document.getElementById('doh').textContent = dohUrl.href;
    document.getElementById('fetchSettingsBtn').disabled = !remoteSettings;

    selectElements.forEach(elm => elm.value = proxySettings[elm.id]);
    checkboxElements.forEach(elm => elm.checked = proxySettings[elm.id]);
    inputElements.forEach(elm => elm.value = proxySettings[elm.id] || '');
    textareaElements.forEach(elm => {
        const key = elm.id;
        const element = document.getElementById(key);
        const settingValue = Array.isArray(proxySettings[key]) ? proxySettings[key] : [];
        const value = settingValue.join('\r\n');
        const rowsCount = settingValue.length;
        element.style.height = 'auto';
        if (rowsCount) element.rows = rowsCount;
        element.value = value;
        elm.addEventListener('input', () => {
            elm.style.height = 'auto';
            elm.style.height = `${elm.scrollHeight}px`;
        });
    });

    initCleanScan(proxySettings);
    renderPorts(ports.map(Number));
    renderNoises(xrayUdpNoises);
    renderSubscriptions(subscriptions);
    renderClients(clients);

    globalThis.initialFormData = new FormData(proxyForm);
    handleProxyFormChanges();
    proxyForm.addEventListener('input', handleProxyFormChanges);
    proxyForm.addEventListener('change', handleProxyFormChanges);
    handleFragmentMode();

    if (tgSettings) {
        const tgForm = document.getElementById('telegramForm');
        handleTgFormChanges(tgSettings);
        tgForm.addEventListener('input', () => handleTgFormChanges());

        for (const key in tgSettings) {
            tgForm.elements[key].value = tgSettings[key];
        }
    }
}

function hasFormDataChanged() {
    const formDataToObject = (formData) => Object.fromEntries(formData.entries());
    const configForm = document.getElementById('configForm');
    const currentFormData = new FormData(configForm);

    const initialFormDataObj = formDataToObject(globalThis.initialFormData);
    const currentFormDataObj = formDataToObject(currentFormData);

    return JSON.stringify(initialFormDataObj) !== JSON.stringify(currentFormDataObj);
}

function handleProxyFormChanges(force = false) {
    const applyButton = document.getElementById('applyButton');
    const isChanged = hasFormDataChanged();
    applyButton.disabled = force ? false : !isChanged;
}

function handleTgFormChanges(settings) {
    const userId = document.getElementById('telegramUserId');
    const token = document.getElementById('telegramBotToken');
    const setupBtn = document.getElementById('setup-telegram');
    const removeBtn = document.getElementById('remove-telegram');

    if (settings) {
        const { telegramUserId, telegramBotToken } = settings;
        removeBtn.disabled = !telegramUserId && !telegramBotToken;
        setupBtn.disabled = true;

        userId.value = telegramUserId;
        token.value = telegramBotToken;

        return;
    }

    setupBtn.disabled = !userId.value.trim() || !token.value.trim();
}

async function getIpDetails(ip) {
    try {
        const response = await fetch('./panel/my-ip', { method: 'POST', body: ip });
        const { success, status, message, body } = await response.json();

        if (!success) {
            throw new Error(`status ${status} - ${message}`);
        }

        return body || {};
    } catch (error) {
        console.error('Fetching IP error:', error)
        return {};
    }
}

async function fetchIPInfo() {
    const icons = startWaiting(null, 'refresh-geo-location', '');

    const updateUI = (ip = '-', country = '-', countryCode = '-', city = '-', isp = '-', cfIP) => {
        const flag = countryCode !== '-' ? String.fromCodePoint(...[...countryCode].map(c => 0x1F1E6 + c.charCodeAt(0) - 65)) : '';
        const updateContent = (id, content) => document.getElementById(id).textContent = content;
        updateContent(cfIP ? 'cf-ip' : 'ip', ip);
        updateContent(cfIP ? 'cf-country' : 'country', `${flag} ${country}`);
        updateContent(cfIP ? 'cf-city' : 'city', city);
        updateContent(cfIP ? 'cf-isp' : 'isp', isp);
    };

    const nocache = Date.now();
    const othersPromise = fetch(`https://ipv4.geojs.io/v1/ip.json?nocache=${nocache}`, { cache: 'no-store' })
        .then(async res => {
            if (!res.ok) throw new Error(`Fetch Other targets IP failed.`);
            const { ip } = await res.json();
            const { country, countryCode, city, isp } = await getIpDetails(ip) || {};
            updateUI(ip, country || '-', countryCode || '-', city || '-', isp || '-');
        });

    const cfPromise = fetch(`https://ipv4.icanhazip.com/?nocache=${nocache}`, { cache: 'no-store' })
        .then(async res => {
            if (!res.ok) throw new Error(`Fetch Cloudflare targets IP failed.`);
            const ip = await res.text();
            const { country, countryCode, city, isp } = await getIpDetails(ip.trim()) || {};
            updateUI(ip.trim(), country || '-', countryCode || '-', city || '-', isp || '-', true);
        });

    const results = await Promise.allSettled([othersPromise, cfPromise]);
    results.forEach(result => {
        if (result.status === 'rejected') console.error(result.reason);
    });

    stopWaiting(icons);
}

function generateSubUrl(type, core, tag) {
    const url = new URL(`./sub/${type}`, window.location.href);
    url.searchParams.append('app', core);
    url.hash = `💦 TipsTopNetwork ${tag}`;

    if (core === 'sing-box' && type !== 'raw') {
        return `sing-box://import-remote-profile?url=${url.href}`;
    }

    return url.href;
}

async function generateQRCode(data) {
    const url = new URL('./qrcode', window.location.href);
    url.searchParams.set('data', data);
    url.searchParams.set('nocache', Date.now().toString());

    const res = await fetch(url, { method: 'POST' });
    if (!res.ok) {
        throw new Error(`status ${res.status}`);
    }

    const blob = await res.blob();

    return elm('img', {
        id: 'qr',
        className: 'qrcode',
        src: URL.createObjectURL(blob)
    });
}

function showQRCode(subUrl) {
    const url = new URL(subUrl);
    const modal = document.getElementById('qrModal');
    const close = modal.querySelector('.modal-close');
    const container = document.getElementById('qrcode-container');

    let qrcodeTitle = document.getElementById('qrcodeTitle');
    qrcodeTitle.textContent = decodeURIComponent(url.hash).replace('#', '');

    const closeQr = () => {
        modal.hidden = true;
        container.replaceChildren();
        window.onclick = null;
    };
    close.onclick = closeQr;

    window.onclick = (event) => {
        if (event.target == modal) closeQr();
    }

    container.replaceChildren();
    generateQRCode(subUrl).then(qr => {
        container.appendChild(qr);
        modal.hidden = false;
    }).catch(error => {
        console.error('QR code error:', error);
        notify('error', 'QR Code', ['Failed to generate QR code. Please try again.']);
    });
}

async function copyToClipboard(url) {
    const text = String(url);
    try {
        if (navigator.clipboard?.writeText) {
            await navigator.clipboard.writeText(text);
        } else {
            const textarea = document.createElement('textarea');
            textarea.value = text;
            textarea.setAttribute('readonly', '');
            textarea.style.position = 'fixed';
            textarea.style.opacity = '0';
            document.body.appendChild(textarea);
            textarea.select();
            const copied = document.execCommand('copy');
            textarea.remove();
            if (!copied) throw new Error('Copy command was rejected.');
        }
        notify('info', 'Copied to clipboard', [text]);
    } catch (error) {
        console.error('Failed to copy:', error);
        notify('error', 'Copy to clipboard', ['Failed to copy. Please copy it manually.', text]);
    }
}

function copyDoh() {
    const url = document.getElementById('doh').textContent;
    copyToClipboard(url);
}

async function dlUrl(subUrl) {
    const url = new URL(subUrl);
    window.location.href = url.protocol === 'sing-box:' ? url.searchParams.get('url') : subUrl;
}

async function exportFileSettings(event) {
    if (hasFormDataChanged()) {
        notify('error', 'Export settings', ['Please apply unsaved changes first.']);
        return;
    }

    const icons = startWaiting(event.target, '', 'refresh');
    const url = new URL('./sub/share-settings', window.location.href);
    window.location.href = url.href;
    stopWaiting(icons);
}

function importFile() {
    const input = document.getElementById('fileInput');
    input.value = '';
    input.click();
}

async function importFileSettings(event) {
    const file = event.target.files[0];
    if (!file) return;

    try {
        const text = await file.text();
        const data = atob(text);
        const newSettings = JSON.parse(data);
        const currentSettings = validateSettings();
        const settings = { ...currentSettings, ...newSettings };

        renderPanel(settings);
        handleProxyFormChanges(true);

        notify('success', 'Import settings', [
            'Settings imported successfully!',
            'Please first REVIEW new settings and then apply, specially ROUTING settings.'
        ]);
    } catch (error) {
        console.error('Import settings error:', error);
        notify('error', 'Import settings', ['Failed to get settings from file.']);
    }
}

async function importRemoteSettings(event) {
    if (hasFormDataChanged()) {
        notify('error', 'Import settings', ['Please apply unsaved changes first.']);
        return;
    }

    const icons = startWaiting(event.target, '', 'refresh');
    const remote = document.getElementById('remoteSettings').value.trim();
    const currentSettings = validateSettings();

    try {
        const newSettings = await fetchSettings(remote);
        const settings = { ...currentSettings, ...newSettings };

        renderPanel(settings);
        handleProxyFormChanges(true);

        notify('success', 'Import settings', [
            'Settings imported successfully!',
            'Please first REVIEW new settings and then apply, specially ROUTING settings.'
        ]);
    } catch (error) {
        console.error('Import settings error:', error);
        notify('error', 'Import settings', ['Failed to get settings from remote.']);
    } finally {
        stopWaiting(icons);
    }
}

function shareSettings() {
    const url = new URL('./sub/share-settings', window.location.href);
    copyToClipboard(url);
}

async function fetchSettings(remoteUrl) {
    const url = new URL(remoteUrl);
    const remote = `${url.origin + url.pathname}?nocache=${Date.now()}`;

    const res = await fetch(remote, { cache: 'no-store' });
    if (!res.ok) {
        throw new Error(`status ${res.status}`);
    }

    const data = await res.text();
    return JSON.parse(atob(data));
}

async function renewWarpAccounts(btn) {
    const confirm = await notify('confirm', 'Renew Warp Accounts', ['Are you sure?'])
    if (!confirm) return;
    const icons = startWaiting(btn, '', '');

    try {
        const response = await fetch('./panel/update-warp', { method: 'POST', credentials: 'include' });
        const { success, status, message } = await response.json();

        if (!success) {
            notify('error', 'Renew Warp Accounts', ['An error occured, Please try again later.']);
            throw new Error(`status ${status} - ${message}`);
        }

        notify('success', 'Renew Warp Accounts', ['Warp accounts updated successfully!']);
    } catch (error) {
        console.error('Updating Warp configs error:', error)
        notify('error', 'Renew Warp Accounts', ['Failed to renew Warp accounts.']);
    } finally {
        stopWaiting(icons);
    }
}

async function handleRiskyRules(event) {
    if (event.target.checked) {
        const proceed = await notify('confirm', 'Geo asset files', [
            "v2ray users should set Geo Assets to Chocolate4U and download assets, otherwise configs won't connect.",
            'Proceed anyway?'
        ]);

        if (!proceed) {
            event.target.checked = false;
            return;
        }
    }
}

function handleFragmentMode() {
    const fragmentMode = document.getElementById('fragmentMode').value;
    const formDataObj = Object.fromEntries(globalThis.initialFormData.entries());
    const inputs = [
        'fragmentLengthMin',
        'fragmentLengthMax',
        'fragmentDelayMin',
        'fragmentDelayMax'
    ];

    const configs = {
        low: [100, 200, 1, 1],
        medium: [50, 100, 1, 5],
        high: [10, 20, 10, 20],
        severe: [1, 5, 1, 5],
        custom: inputs.map(id => formDataObj[id])
    };

    inputs.forEach((id, index) => {
        const elm = document.getElementById(id);
        elm.value = configs[fragmentMode][index];
        fragmentMode !== 'custom'
            ? elm.setAttribute('readonly', 'true')
            : elm.removeAttribute('readonly');
    });
}

async function resetSettings(btn) {
    const confirm = await notify(
        'confirm',
        'Reset panel settings',
        [
            'This will reset all settings except:',
            '+ VLESS UUID',
            '+ Trojan password',
            '+ Panel - Subscriptions path\n',
            'Are you sure?'
        ]
    );

    if (!confirm) return;
    const icons = startWaiting(btn, '', '', false);

    try {
        const res = await fetch('./panel/reset-settings', {
            method: 'POST',
            credentials: 'include',
            headers: { 'Content-Type': 'application/json' }
        });

        const { success, status, message, body } = await res.json();
        if (!success) {
            throw new Error(`status ${status} - ${message}`);
        }

        notify(
            'success',
            'Reset panel settings',
            ['Please update your subscriptions.']
        );

        renderPanel(body);
    } catch (error) {
        console.error('Reseting settings error:', error);
    } finally {
        stopWaiting(icons);
    }
}

function updateSettings(event, data) {
    event.preventDefault();
    event.stopPropagation();

    const validatedForm = validateSettings();
    if (!validatedForm) return Promise.resolve(false);
    const form = data ?? validatedForm;

    const icons = startWaiting(null, 'applyButton', 'refresh');

    return fetch('./panel/update-settings', {
        method: 'PUT',
        body: JSON.stringify(form),
        credentials: 'include',
        headers: { 'Content-Type': 'application/json' }
    })
        .then(res => res.json())
        .then(({ success, status, message, body: errors }) => {
            if (status === 401) {
                notify(
                    'error',
                    'Apply settings',
                    ['Session expired! Please login and try again.']
                );
                window.location.href = './login';
                return false;
            }

            if (!success) {
                const validationErrors = Array.isArray(errors) ? errors : [];
                if (!validationErrors.length) {
                    notify('error', 'Apply settings', [message || 'Failed to apply settings.']);
                }
                validationErrors.forEach(error => {
                    notify('error', error.field, error.message);
                });
                throw new Error(`status ${status} - ${message}`);
            }

            notify(
                'success',
                'Apply settings',
                ['Please update your subscriptions.']
            );

            renderPanel(form);
            return true;
        })
        .catch(error => { console.error('Update settings error:', error); return false; })
        .finally(() => stopWaiting(icons));
}

function setupTelegramBot() {
    event.preventDefault();
    event.stopPropagation();

    const formData = new FormData(event.target);
    const form = Object.fromEntries(formData.entries());

    const setupBtn = document.getElementById('setup-telegram');
    const icons = startWaiting(setupBtn, '', 'refresh');

    fetch('./telegram/setup', {
        method: 'PUT',
        body: JSON.stringify(form),
        credentials: 'include',
        headers: { 'Content-Type': 'application/json' }
    })
        .then(res => res.json())
        .then(({ success, status, message, body }) => {
            if (status === 401) {
                notify(
                    'error',
                    'Setup Telegram bot',
                    ['Session expired! Please login and try again.']
                );
                window.location.href = './login';
                return;
            }

            if (!success) {
                throw new Error(`status ${status} - ${message}`);
            }

            handleTgFormChanges(body || { telegramUserId: '', telegramBotToken: '' });
            notify(
                'success',
                'Setup Telegram bot',
                ['Telegram bot is ready to use.']
            );
        })
        .catch(error => console.error('Setup Telegram bot error:', error))
        .finally(() => {
            stopWaiting(icons);
            setupBtn.disabled = true;
        });
}

function removeTelegramBot(btn) {
    const icons = startWaiting(btn, '', 'refresh');

    fetch('./telegram/remove', { method: 'POST', credentials: 'include' })
        .then(res => res.json())
        .then(({ success, status, message, body }) => {
            if (status === 401) {
                notify(
                    'error',
                    'Remove Telegram bot',
                    ['Session expired! Please login and try again.']
                );
                window.location.href = './login';
                return;
            }

            if (!success) {
                throw new Error(`status ${status} - ${message}`);
            }

            handleTgFormChanges(body || { telegramUserId: '', telegramBotToken: '' });
            notify(
                'success',
                'Remove Telegram bot',
                ['Telegram bot removed successfully!']
            );
        })
        .catch(error => console.error('Remove Telegram bot error:', error))
        .finally(() => stopWaiting(icons));
}

function validateSettings() {
    const configForm = document.getElementById('configForm');
    const formData = new FormData(configForm);

    const fields = [
        'udpXrayNoiseMode',
        'udpXrayNoisePacket',
        'udpXrayNoiseDelayMin',
        'udpXrayNoiseDelayMax',
        'udpXrayNoiseCount'
    ].map(field => formData.getAll(field));

    const form = Object.fromEntries(formData.entries());
    const [modes, packets, delaysMin, delaysMax, counts] = fields;

    form.xrayUdpNoises = modes.map((mode, index) => ({
        type: mode,
        packet: packets[index],
        delay: `${delaysMin[index]}-${delaysMax[index]}`,
        count: counts[index]
    }));

    form.ports = [
        ...defaultHttpPorts,
        ...defaultHttpsPorts
    ].filter(port => formData.has(port.toString()));

    checkboxElements.forEach(elm => {
        form[elm.id] = formData.has(elm.id);
    });

    selectElements.forEach(elm => {
        let value = form[elm.id];
        if (value === 'true') value = true;
        if (value === 'false') value = false;
        form[elm.id] = value;
    });

    inputElements.forEach(elm => {
        if (typeof form[elm.id] === 'string') {
            form[elm.id] = form[elm.id].trim();
        }
    });

    numInputElements.forEach(elm => {
        form[elm.id] = Number(form[elm.id].trim());
    });

    textareaElements.forEach(elm => {
        const key = elm.id;
        const value = form[key];
        form[key] = value?.split('\n').map(val => val.trim()).filter(Boolean) || [];
    });

    return form;
}

function logout(event) {
    event.preventDefault();
    fetch('./panel/logout', { method: 'GET', credentials: 'same-origin' })
        .then(response => response.json())
        .then(({ success, status, message }) => {
            if (!success) {
                throw new Error(`status ${status} - ${message}`);
            }

            window.location.href = './login';
        })
        .catch(error => console.error('Logout error:', error));
}

function setPasswordFeedback(text, ok) {
    const box = document.getElementById('passwordError');
    box.textContent = text || '';
    box.classList.toggle('is-error', Boolean(text) && !ok);
    box.classList.toggle('is-success', Boolean(text) && Boolean(ok));
}
function openResetPass(event) {
    const modal = document.getElementById('resetPassModal');
    const close = modal.querySelector('.modal-close');
    const showHides = modal.querySelectorAll('.show-hide');
    const title = modal.querySelector('.modal-title');
    const form = modal.querySelector('.config-form');
    const username = document.getElementById('usernameContainer');
    const hint = document.getElementById('setPasswordHint');
    const firstRun = !event;
    title.textContent = firstRun ? 'Set Password' : 'Reset Password';
    username.style.display = firstRun ? 'flex' : 'none';
    if (hint) hint.hidden = !firstRun;
    // Always start masked and empty: no prefilled or leftover password,
    // eye state reset on every open and close.
    ['newPassword', 'confirmPassword'].forEach(id => {
        const input = document.getElementById(id);
        input.value = '';
        maskSecretInput(input);
    });
    setPasswordFeedback('', false);
    const saveBtn = document.getElementById('changePasswordBtn');
    if (saveBtn) saveBtn.disabled = false;

    close.onclick = () => {
        ['newPassword', 'confirmPassword'].forEach(id => {
            const input = document.getElementById(id);
            input.value = '';
            maskSecretInput(input);
        });
        setPasswordFeedback('', false);
        modal.hidden = true;
    };
    form.onsubmit = resetPassword;
    showHides.forEach(elm => {
        elm.onclick = () => {
            const input = elm.previousElementSibling;
            const show = input.type === 'password';
            input.type = show ? 'text' : 'password';
            setTtnIcon(elm, show ? 'visibility' : 'visibility_off');
        };
    });

    modal.hidden = false;
}

async function resetPassword(event) {
    event.preventDefault();
    const usernameBox = document.getElementById('usernameContainer');
    const firstRun = usernameBox.style.display !== 'none';
    const username = document.getElementById('username').value.trim().toLowerCase();
    const password = document.getElementById('newPassword').value;
    const confirmPassword = document.getElementById('confirmPassword').value;
    const saveBtn = document.getElementById('changePasswordBtn');

    if (firstRun && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(username)) {
        setPasswordFeedback('Enter a valid email address.', false);
        return false;
    }
    if (password !== confirmPassword) {
        setPasswordFeedback('Passwords do not match.', false);
        return false;
    }
    if (!/^(?=.*[A-Z])(?=.*\d).{8,}$/.test(password)) {
        setPasswordFeedback('Password must be at least 8 characters and contain a capital letter and a number.', false);
        return false;
    }

    if (saveBtn) saveBtn.disabled = true;
    setPasswordFeedback('Saving…', true);
    try {
        // v1.1.2: retry once on transient 5xx/network, show safe code.
        let response, success, message, body;
        for (let attempt = 0; attempt < 2; attempt++) {
            try {
                response = await fetch('./panel/reset-password', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    credentials: 'same-origin',
                    body: JSON.stringify(firstRun ? { username, password } : { password })
                });
                ({ success, message, body } = await response.json().catch(() => ({})));
            } catch (networkError) {
                if (attempt === 0) { await new Promise(r => setTimeout(r, 2000)); continue; }
                throw networkError;
            }
            if (success || response.status < 500 || attempt === 1) break;
            await new Promise(r => setTimeout(r, 2000));
        }
        if (!success) {
            const code = body && body.code ? ` (${body.code})` : (response ? ` (HTTP ${response.status})` : '');
            setPasswordFeedback((message || 'Could not save. Please try again.') + code, false);
            if (saveBtn) saveBtn.disabled = false;
            return false;
        }
        setPasswordFeedback(message || 'Password changed successfully. Please log in again.', true);
        ['newPassword', 'confirmPassword'].forEach(id => {
            const input = document.getElementById(id);
            input.value = '';
            maskSecretInput(input);
        });
        setTimeout(() => { window.location.href = './login'; }, 900);
    } catch (error) {
        setPasswordFeedback('Could not save. Please try again.', false);
        if (saveBtn) saveBtn.disabled = false;
    }
    return false;
}

function genNoisePacket(mode, packet) {
    switch (mode.value) {
        case 'base64':
            packet.value = randBase64(32, 64);
            break;
        case 'rand':
            packet.value = '50-100';
            break;
        case 'hex':
            packet.value = randHex(32, 64);
            break;
        case 'array':
            packet.value = randArray(32, 64);
            break;
        case 'str': {
            const charset = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789';
            packet.value = randString(charset, 32, 64);
        }
    }

    handleProxyFormChanges();
}

function randUUID() {
    const uuid = document.getElementById('vlUUID');
    uuid.value = crypto.randomUUID();
    handleProxyFormChanges();
}

function randString(charset, minLen, maxLen) {
    return [...randBytes(minLen, maxLen)]
        .map(byte => charset[byte % charset.length])
        .join('');
}

function randArray(minLen, maxLen) {
    const length = Math.floor(Math.random() * (maxLen - minLen + 1)) + minLen;
    const array = Array.from({ length }, () => Math.floor(Math.random() * 256));
    const field = array.map(String).join(',');

    return field;
}

function randBytes(minBytes, maxBytes) {
    const bytes = Math.floor(Math.random() * (maxBytes - minBytes + 1)) + minBytes;
    const array = new Uint8Array(bytes);
    crypto.getRandomValues(array);

    return array;
}

function randHex(minBytes, maxBytes) {
    return [...randBytes(minBytes, maxBytes)]
        .map(b => b.toString(16).padStart(2, '0'))
        .join('');
}

function randBase64(minBytes, maxBytes) {
    return btoa(String.fromCharCode(...randBytes(minBytes, maxBytes)));
}

function randPassword() {
    const charset = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789!@$&*_-+;:,.';
    const trPass = document.getElementById('trPass');
    trPass.value = randString(charset, 16, 32);
    handleProxyFormChanges();
}

function randPath() {
    const charset = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
    const securePath = document.getElementById('securePath');
    securePath.value = randString(charset, 16, 32);
    handleProxyFormChanges();
}

async function updatePanel(btn) {
    const confirm = await notify('confirm', 'Update TipsTopNetwork Panel', [
        `TipsTopNetwork Panel version ${globalThis.latestVersion} is now available!`,
        'Panel updates are installed through the TipsTopNetwork Installer Wizard.',
        'Are you sure?'
    ]);

    if (!confirm) return;
    const icons = startWaiting(btn, '', 'refresh');

    fetch('./panel/update-panel', { method: 'POST' })
        .then(res => res.json())
        .then(({ success, status, message }) => {
            if (!success) throw new Error(`status ${status} - ${message}`);
            notify('success', 'Update panel', ['Your panel upgraded successfully!']);
            setTimeout(() => {
                location.reload();
            }, 3000);
        })
        .catch(error => {
            notify('error', 'Update panel', ['Failed to update your TipsTopNetwork Panel, please try again.']);
            console.error('Update panel error:', error)
        })
        .finally(() => stopWaiting(icons));
}

async function deletePanel(btn) {
    const confirm = await notify('confirm', 'Delete TipsTopNetwork Panel', [
        'This will permanently delete your panel from your Cloudflare account',
        'Are you sure?'
    ]);

    if (!confirm) return;
    const icons = startWaiting(btn, '', 'refresh');

    fetch('./panel/delete-panel', { method: 'POST' })
        .then(res => res.json())
        .then(({ success, status, message }) => {
            if (!success) throw new Error(`status ${status} - ${message}`);
            notify('success', 'Delete panel', ['Your panel deleted successfully!']);
        })
        .catch(error => {
            notify('error', 'Delete panel', ['Failed to delete your TipsTopNetwork Panel, please try again.']);
            console.error('Delete panel error:', error)
        })
        .finally(() => stopWaiting(icons));
}

function notify(type, title, text) {
    return new Promise(resolve => {
        const fragment = document.getElementById('message-template').content.cloneNode(true);
        const modal = fragment.querySelector('.modal');
        modal.hidden = false;

        modal.querySelector('.message-title').textContent = title;
        modal.querySelector('.message-text').innerHTML = text.join('\n');

        const icon = modal.querySelector('.message-icon');
        const isOk = type === 'success' || type === 'info';
        const isConfirm = type === 'confirm';

        setTtnIcon(icon, isOk ? 'check_circle' : isConfirm ? 'help' : 'error');
        icon.style.color = isOk ? 'var(--green)' : 'var(--red)';

        const okBtn = modal.querySelector('.message-ok-btn');
        const cancelBtn = modal.querySelector('.message-cancel-btn');
        const closeBtn = modal.querySelector('.modal-close');

        const handle = (value) => {
            modal.remove();
            resolve(value);
        };

        if (type === 'confirm') {
            cancelBtn.onclick = () => handle(false);
        } else {
            cancelBtn.style.display = 'none';
        }

        if (type === 'info') {
            okBtn.style.display = 'none';
        } else {
            okBtn.onclick = () => handle(true);
        }

        closeBtn.onclick = () => handle(false)
        document.body.appendChild(fragment);

        if (type === 'info') {
            setTimeout(() => {
                modal.remove();
                resolve(null);
            }, 1000);

            return;
        }
    });
}

function startWaiting(button, id, customIcon, cw = true) {
    document.body.classList.add('is-loading');
    const btn = button ?? document.getElementById(id);
    const icon = btn ? btn.querySelector('.ttn-icon') : null;
    const initIcon = icon ? icon.dataset.icon : '';
    if (icon && customIcon) setTtnIcon(icon, customIcon);
    if (icon) icon.classList.add(`${cw ? 'cw' : 'ccw'}-spinning`);
    return { icon, initIcon };
}

function stopWaiting(icons) {
    document.body.classList.remove('is-loading');
    const { icon, initIcon } = icons || {};
    if (!icon) return;
    icon.classList.remove('cw-spinning');
    icon.classList.remove('ccw-spinning');
    if (initIcon && initIcon !== icon.dataset.icon) setTtnIcon(icon, initIcon);
}

function elm(tag, props = {}, children = []) {
    const node = document.createElement(tag);
    Object.assign(node, props);
    node.append(...[].concat(children));
    return node;
}

const createIcon = (name) => {
    const wrap = elm('span', { className: 'ttn-icon-wrap' });
    wrap.innerHTML = ttnIconSvg(name);
    return wrap.firstElementChild;
};

function createFormControl(labelText, action) {
    const label = elm('span', { textContent: labelText }, action ? createIcon('refresh') : []);
    const control = elm('div', { className: 'form-control' }, [label, elm('div')]);

    return control;
}

async function deleteNoise(event) {
    const confirm = await notify('confirm', 'Delete UDP noise', ['Are you sure?']);
    if (!confirm) return;

    event.target.closest('.inner-container').remove();
    handleProxyFormChanges();
}

function addNoise(isManual, noiseIndex, udpNoise) {
    const index = noiseIndex
        ? noiseIndex
        : document.getElementById('noises').childElementCount;

    const noise = udpNoise || {
        type: 'rand',
        packet: '50-100',
        delay: '1-5',
        count: 5
    };

    const heading = elm('h4', { textContent: `Noise ${index + 1}` });
    const headerDiv = elm('div', { className: 'header-container' }, heading);

    if (index !== 0) {
        const deleteBtn = elm('button', {
            type: 'button',
            className: 'delete-noise',
            onclick: deleteNoise
        }, createIcon('delete'));
        headerDiv.appendChild(deleteBtn);
    }

    const modeOptions = [
        ['base64', 'Base64'],
        ['rand', 'Random'],
        ['str', 'String'],
        ['hex', 'Hex'],
        ['array', 'Array']
    ].map(([value, label]) => elm('option', { value, textContent: label, selected: noise.type === value }));

    const modeSelect = elm('select', { name: 'udpXrayNoiseMode' }, modeOptions);
    const modeControl = createFormControl('Mode');

    const selectWrapper = modeControl.querySelector('div');
    selectWrapper.className = 'select-wrapper';
    selectWrapper.append(modeSelect, createIcon('keyboard_arrow_down'))

    const packetInput = elm('input', { type: 'text', name: 'udpXrayNoisePacket', value: noise.packet });
    const packetControl = createFormControl('Packet', true);
    packetControl.querySelector('div').appendChild(packetInput);
    const generateBtn = packetControl.querySelector('.ttn-icon');

    modeSelect.onchange = generateBtn.onclick = () => genNoisePacket(modeSelect, packetInput);

    const countInput = elm('input', {
        type: 'number', name: 'udpXrayNoiseCount', value: String(noise.count), min: '1', required: true
    });
    const countControl = createFormControl('Count');
    countControl.querySelector('div').appendChild(countInput);

    const [delayMin, delayMax] = noise.delay.split('-');
    const delayMinInput = elm('input', { type: 'number', name: 'udpXrayNoiseDelayMin', value: delayMin, min: '1', required: true });
    const delayMaxInput = elm('input', { type: 'number', name: 'udpXrayNoiseDelayMax', value: delayMax, min: '1', required: true });
    const minMaxDiv = elm('div', { className: 'min-max' }, [delayMinInput, elm('span', { textContent: ' - ' }), delayMaxInput]);
    const delayControl = createFormControl('Delay');
    delayControl.querySelector('div').appendChild(minMaxDiv);

    const section = elm('div', { className: 'section' }, [modeControl, packetControl, countControl, delayControl]);
    const container = elm('div', { className: 'inner-container' }, [headerDiv, section]);

    document.getElementById('noises').append(container);
    if (isManual) handleProxyFormChanges(true);
}

function renderPorts(ports) {
    let noneTlsPortsBlock = document.createDocumentFragment();
    let tlsPortsBlock = document.createDocumentFragment();

    const totalPorts = [
        ...(window.origin.includes('workers.dev') ? defaultHttpPorts : []),
        ...defaultHttpsPorts
    ];

    totalPorts.forEach(port => {
        const isChecked = ports.includes(port);
        const isHttpsPort = defaultHttpsPorts.includes(port);

        const checkbox = elm('input', {
            type: 'checkbox',
            name: String(port),
            value: 'true',
            checked: isChecked
        });

        const label = elm('span', { textContent: String(port) });
        const wrapper = elm('div', { className: 'checkbox-wrapper' }, [checkbox, label]);

        if (isHttpsPort) {
            tlsPortsBlock.appendChild(wrapper);
        } else {
            noneTlsPortsBlock.appendChild(wrapper);
        }
    });

    const tlsContainer = document.getElementById('tls-ports');
    tlsContainer.innerHTML = '';
    tlsContainer.appendChild(tlsPortsBlock);

    const nonTlsContainer = document.getElementById('non-tls-ports');
    if (noneTlsPortsBlock.childElementCount > 0) {
        nonTlsContainer.innerHTML = '';
        nonTlsContainer.appendChild(noneTlsPortsBlock);
        document.getElementById('none-tls').style.display = 'flex';
    }
}

function renderNoises(xrayUdpNoises) {
    document.getElementById('noises').innerHTML = '';
    xrayUdpNoises.forEach((noise, index) => {
        addNoise(false, index, noise);
    });
}

function renderSubscriptions(subscriptions) {
    const subscriptionsContainer = document.getElementById('subscriptions');
    subscriptionsContainer.querySelectorAll(':scope > .accordion-item').forEach(item => item.remove());
    if (!subscriptions) return;
    for (const [type, { label, categories }] of Object.entries(subscriptions)) {
        const help = elm('a', {
            className: 'help-icon',
            href: `https://bia-pain-bache.github.io/BPB-Worker-Panel/usage/${type}/`,
            target: '_blank',
            title: 'Help'
        }, createIcon('info'));

        const header = elm('h3', { textContent: label });
        const summary = elm('summary', {}, header);
        const section = elm('details', {}, summary);
        const table = elm('table', {}, categories.map(({ core, clients }) => {
            const clientSection = elm('td', {}, clients.map(client => {
                const icon = createIcon('verified');
                const title = elm('span', { textContent: client });
                const wrapper = elm('div', {}, [icon, title]);
                return wrapper;
            }));

            const url = generateSubUrl(type, core, label);
            const ctaSection = elm('td');

            const wgCore = ['wireguard', 'amnezia'].includes(core);
            if (!wgCore) {
                const qrBtn = elm('button', { title: 'Display QR code', onclick: () => showQRCode(url) }, createIcon('qr_code'));
                const copyBtn = elm('button', { title: 'Copy subscription URL', onclick: () => copyToClipboard(url) }, createIcon('content_copy'));
                ctaSection.append(qrBtn, copyBtn);
            }

            if (type !== 'raw') {
                const dlBtn = elm('button', { title: 'Download config', onclick: () => dlUrl(url) }, createIcon('download'));
                ctaSection.appendChild(dlBtn);
            }

            return elm('tr', {}, [clientSection, ctaSection]);
        }));

        const container = elm('div', { className: 'table-container' }, table);
        section.appendChild(container);
        const item = elm('div', { className: 'accordion-item' }, [section, help]);
        subscriptionsContainer.appendChild(item);
    };
}

function renderClients(clients) {
    const clientsContainer = document.getElementById('supported-clients');
    clientsContainer.replaceChildren();
    if (!clients) return;
    clients.forEach(client => {
        const name = elm('td', { scope: 'col', textContent: client.name });
        const minVer = elm('td', { scope: 'col', textContent: client.minVer });

        const source = elm('span', { textContent: client.source });
        const dlBtn = elm('a', {
            href: atob(client.b64Url),
            target: '_blank',
            rel: 'noopener noreferrer'
        }, createIcon('download'));
        const download = elm('td', {}, [source, dlBtn]);

        const row = elm('tr', {}, [name, minVer, download])

        clientsContainer.appendChild(row);
    });
}
/* --- Users + Managers (v0.6-v0.8) --- */
let ttnRole = 'owner';
async function ttnApi(path, method, data) {
    const res = await fetch(`./panel/${path}`, {
        method: method || 'GET',
        credentials: 'include',
        cache: 'no-store',
        headers: data ? { 'Content-Type': 'application/json' } : undefined,
        body: data ? JSON.stringify(data) : undefined
    });
    const json = await res.json().catch(() => ({}));
    if (!json.success) throw new Error(json.message || `status ${res.status}`);
    return json.body;
}
function fmtGB(bytes) {
    if (!bytes) return '0 GB';
    const gb = bytes / (1024 * 1024 * 1024);
    return (gb >= 0.1 ? gb.toFixed(2) : (bytes / (1024 * 1024)).toFixed(1) + ' MB').replace(/\.?0+ GB$/, ' GB');
}
function userSubUrl(user, type, core) {
    const url = new URL(`./sub/${type || 'raw'}`, window.location.href);
    url.searchParams.set('app', core || 'xray');
    url.searchParams.set('u', user.subToken);
    url.hash = `💦 TipsTopNetwork ${user.name}`;
    return url.href;
}
async function loadPanelUsers() {
    const list = document.getElementById('users-list');
    if (!list) return;
    try {
        const { users } = await ttnApi('users');
        renderPanelUsers(users || []);
    } catch (error) {
        console.error('Users load error:', error);
        list.innerHTML = '';
        list.appendChild(elm('div', { className: 'ttn-empty', textContent: 'No users yet' }));
    }
}
function renderPanelUsers(users) {
    const list = document.getElementById('users-list');
    list.innerHTML = '';
    if (!users.length) {
        list.appendChild(elm('div', { className: 'ttn-empty', textContent: 'No users yet' }));
        return;
    }
    const now = Date.now();
    users.forEach(user => {
        const expired = user.expiresAt && user.expiresAt <= now;
        const quotaDone = user.quotaBytes && user.usedBytes >= user.quotaBytes;
        const badge = !user.enabled ? ['Disabled', 'warn']
            : expired ? ['Expired', 'bad']
            : quotaDone ? ['Quota finished', 'bad'] : ['Active', 'ok'];
        const daysLeft = user.expiresAt ? Math.ceil((user.expiresAt - now) / 86400000) : null;
        const card = elm('div', { className: 'ttn-card' });
        const head = elm('div', { className: 'ttn-card-head' }, [
            elm('span', { className: 'ttn-card-name', textContent: user.name }),
            elm('span', { className: `ttn-badge ${badge[1]}`, textContent: badge[0] })
        ]);
        const meta = elm('div', { className: 'ttn-meta' });
        meta.appendChild(elm('span', {
            textContent: user.expiresAt
                ? `${new Date(user.expiresAt).toLocaleDateString()} · ${Math.max(0, daysLeft)} days left`
                : 'Unlimited'
        }));
        meta.appendChild(elm('span', {
            textContent: user.quotaBytes
                ? `${fmtGB(user.usedBytes)} / ${fmtGB(user.quotaBytes)}`
                : `${fmtGB(user.usedBytes)} · Unlimited`
        }));
        if (user.note) meta.appendChild(elm('span', { textContent: user.note }));
        card.append(head, meta);
        if (user.quotaBytes) {
            const pct = Math.min(100, user.usedBytes / user.quotaBytes * 100);
            const fill = elm('div', { className: 'ttn-fill' + (pct > 80 ? ' high' : '') });
            fill.style.width = pct + '%';
            card.appendChild(elm('div', { className: 'ttn-track' }, fill));
        }
        const actions = elm('div', { className: 'ttn-actions' });
        const mkBtn = (label, fn) => elm('button', { type: 'button', className: 'button', textContent: label, onclick: fn });
        actions.append(
            mkBtn('Copy link', () => copyToClipboard(userSubUrl(user))),
            mkBtn('QR', () => showQRCode(userSubUrl(user))),
            mkBtn('Renew +30 days', async () => { await ttnApi(`users/${user.id}`, 'PUT', { renewDays: 30 }); loadPanelUsers(); }),
            mkBtn(user.enabled ? 'Disable' : 'Enable', async () => { await ttnApi(`users/${user.id}`, 'PUT', { enabled: !user.enabled }); loadPanelUsers(); }),
            mkBtn('Reset usage', async () => { await ttnApi(`users/${user.id}`, 'PUT', { resetUsage: true }); loadPanelUsers(); }),
            mkBtn('Delete', async () => {
                const ok = await notify('confirm', 'Delete', [`${user.name}?`]);
                if (!ok) return;
                await ttnApi(`users/${user.id}`, 'DELETE');
                loadPanelUsers();
            })
        );
        card.appendChild(actions);
        list.appendChild(card);
    });
}
async function createPanelUser(btn) {
    const name = document.getElementById('new-user-name').value.trim();
    if (!name) { notify('error', 'Users', ['User name is required.']); return; }
    const days = Number(document.getElementById('new-user-days').value) || null;
    const quotaGB = Number(document.getElementById('new-user-quota').value) || null;
    const note = document.getElementById('new-user-note').value.trim();
    try {
        const { user } = await ttnApi('users', 'POST', { name, days, quotaGB, note });
        document.getElementById('new-user-name').value = '';
        document.getElementById('new-user-note').value = '';
        await loadPanelUsers();
        notify('success', 'Users', [`${user.name}`, userSubUrl(user)]);
    } catch (error) {
        notify('error', 'Users', [String(error.message || error)]);
    }
}
async function loadPanelAdmins() {
    const list = document.getElementById('admins-list');
    if (!list || ttnRole !== 'owner') return;
    try {
        const { admins } = await ttnApi('admins');
        list.innerHTML = '';
        if (!admins || !admins.length) {
            list.appendChild(elm('div', { className: 'ttn-empty', textContent: 'No managers yet' }));
            return;
        }
        admins.forEach(admin => {
            const card = elm('div', { className: 'ttn-card' });
            card.appendChild(elm('div', { className: 'ttn-card-head' }, [
                elm('span', { className: 'ttn-card-name', textContent: admin.username }),
                elm('span', { className: 'ttn-badge blue', textContent: admin.role === 'owner' ? 'Owner' : 'Manager' })
            ]));
            const actions = elm('div', { className: 'ttn-actions' });
            actions.appendChild(elm('button', {
                type: 'button', className: 'button', textContent: 'Delete',
                onclick: async () => {
                    const ok = await notify('confirm', 'Delete', [`${admin.username}?`]);
                    if (!ok) return;
                    try {
                        await ttnApi(`admins/${encodeURIComponent(admin.username)}`, 'DELETE');
                        loadPanelAdmins();
                    } catch (error) { notify('error', 'Managers', [String(error.message || error)]); }
                }
            }));
            card.appendChild(actions);
            list.appendChild(card);
        });
    } catch (error) {
        console.error('Admins load error:', error);
    }
}
async function createPanelAdmin(btn) {
    const username = document.getElementById('new-admin-username').value.trim();
    const password = document.getElementById('new-admin-password').value;
    const role = document.getElementById('new-admin-role').value;
    try {
        await ttnApi('admins', 'POST', { username, password, role });
        document.getElementById('new-admin-username').value = '';
        const adminPass = document.getElementById('new-admin-password');
        adminPass.value = ''; maskSecretInput(adminPass);
        await loadPanelAdmins();
        notify('success', 'Managers', [username]);
    } catch (error) {
        notify('error', 'Managers', [String(error.message || error)]);
    }
}
function applyPanelRole(role) {
    ttnRole = role || 'owner';
    const isOwner = ttnRole === 'owner';
    const adminsSec = document.getElementById('sec-admins');
    const adminsNav = document.getElementById('nav-admins');
    if (adminsSec) { adminsSec.dataset.tcAllowed = isOwner ? '1' : '0'; adminsSec.hidden = !isOwner; }
    if (adminsNav) adminsNav.hidden = !isOwner;
    const apiSec = document.getElementById('sec-api');
    const apiNav = document.getElementById('nav-api');
    if (apiSec) { apiSec.dataset.tcAllowed = isOwner ? '1' : '0'; apiSec.hidden = !isOwner; }
    if (apiNav) apiNav.hidden = !isOwner;
    if (typeof tcShowView === 'function' && document.querySelector('.tc-navbtn')) tcShowView(tcCurrentView || 'dashboard');
    loadPanelUsers();
    loadPlanPresets();
    if (isOwner) { loadPanelAdmins(); loadApiKeyStatus(); }
}

/* --- Sales API + plan presets + backup (v1.0, owner only) --- */
let ttnPlans = [];
async function loadPlanPresets() {
    try {
        const { plans } = await ttnApi('plans');
        ttnPlans = plans || [];
    } catch (error) {
        console.error('Plans load error:', error);
        ttnPlans = [];
    }
    renderPlanPresets();
    renderPlanEditor();
}
function planButtonLabel(plan) {
    const wrap = elm('span', { className: 'ttn-plan-label' });
    wrap.append(
        elm('span', { textContent: plan.label }),
        elm('span', { className: 'mono', textContent: ` ${plan.days} ` }),
        elm('span', { textContent: 'days' }),
        elm('span', { className: 'mono', textContent: ` · ${plan.quotaGB} ` }),
        elm('span', { textContent: 'GB' })
    );
    return wrap;
}
function renderPlanPresets() {
    const row = document.getElementById('plan-presets');
    if (!row) return;
    row.innerHTML = '';
    ttnPlans.forEach(plan => {
        const btn = elm('button', {
            type: 'button', className: 'button ttn-plan-btn',
            onclick: () => createUserFromPlan(plan)
        });
        btn.appendChild(planButtonLabel(plan));
        row.appendChild(btn);
    });
}
async function createUserFromPlan(plan) {
    const name = document.getElementById('new-user-name').value.trim();
    if (!name) { notify('error', 'Users', ['User name is required.']); return; }
    const note = document.getElementById('new-user-note').value.trim();
    try {
        const { user } = await ttnApi('users', 'POST', { name, plan: plan.id, note });
        document.getElementById('new-user-name').value = '';
        document.getElementById('new-user-note').value = '';
        await loadPanelUsers();
        notify('success', 'Users', [`${user.name}`, userSubUrl(user)]);
    } catch (error) {
        notify('error', 'Users', [String(error.message || error)]);
    }
}
function renderPlanEditor() {
    const box = document.getElementById('plan-editor');
    if (!box) return;
    box.innerHTML = '';
    ttnPlans.forEach(plan => {
        const row = elm('div', { className: 'ttn-plan-edit' });
        row.append(
            elm('span', { className: 'ttn-plan-name', textContent: plan.label }),
            elm('label', { className: 'ttn-field' }, [
                elm('span', { textContent: 'Duration (days)' }),
                elm('input', { type: 'number', id: `plan-days-${plan.id}`, min: '1', max: '3650', value: plan.days })
            ]),
            elm('label', { className: 'ttn-field' }, [
                elm('span', { textContent: 'Volume quota (GB)' }),
                elm('input', { type: 'number', id: `plan-quota-${plan.id}`, min: '0', step: 'any', value: plan.quotaGB })
            ])
        );
        box.appendChild(row);
    });
}
async function savePlans() {
    const plans = ttnPlans.map(plan => ({
        id: plan.id,
        label: plan.label,
        days: Number(document.getElementById(`plan-days-${plan.id}`).value),
        quotaGB: Number(document.getElementById(`plan-quota-${plan.id}`).value)
    }));
    try {
        const saved = await ttnApi('plans', 'PUT', { plans });
        ttnPlans = saved.plans || plans;
        renderPlanPresets();
        renderPlanEditor();
        notify('success', 'Sales API', ['Plans saved.']);
    } catch (error) {
        notify('error', 'Sales API', [String(error.message || error)]);
    }
}
function apiBaseUrl() {
    const secure = window.location.pathname.split('/').filter(Boolean)[0] || '';
    return `${window.location.origin}/${secure}/api/v1`;
}
function renderApiDocs() {
    const docs = document.getElementById('api-docs');
    if (!docs) return;
    const base = apiBaseUrl();
    docs.textContent = [
        `Base: ${base}`,
        'Auth: Authorization: Bearer ttn_...',
        '',
        'POST   /users              {name, plan:"1m"|days, quotaGB} -> 201 {user, links}',
        'GET    /users              -> {users}',
        'GET    /users/:id          -> {user}',
        'POST   /users/:id/renew    {days} -> {user, links}',
        'POST   /users/:id/disable  -> {user}',
        'POST   /users/:id/enable   -> {user}'
    ].join('\n');
}
async function loadApiKeyStatus() {
    renderApiDocs();
    const status = document.getElementById('api-key-status');
    if (!status) return;
    try {
        const info = await ttnApi('api-key');
        status.innerHTML = '';
        if (!info.hasKey) {
            status.appendChild(elm('span', { className: 'ttn-badge warn', textContent: 'No API key yet' }));
            return;
        }
        status.append(
            elm('span', { className: 'ttn-badge ok', textContent: 'API key is active' }),
            elm('span', { textContent: 'Created' }),
            elm('span', { className: 'mono', textContent: new Date(info.createdAt).toLocaleString() }),
            elm('span', { textContent: 'Last used' }),
            info.lastUsedAt
                ? elm('span', { className: 'mono', textContent: new Date(info.lastUsedAt).toLocaleString() })
                : elm('span', { textContent: 'Never used yet' })
        );
    } catch (error) {
        console.error('API key status error:', error);
    }
}
async function generateApiKeyUi() {
    try {
        const { apiKey } = await ttnApi('api-key', 'POST');
        const box = document.getElementById('api-key-once');
        const keyInput = document.getElementById('api-key-value');
        keyInput.value = apiKey; maskSecretInput(keyInput);
        box.hidden = false;
        await loadApiKeyStatus();
        notify('success', 'Sales API', ['Copy this key now. It will not be shown again.']);
    } catch (error) {
        notify('error', 'Sales API', [String(error.message || error)]);
    }
}
async function revokeApiKeyUi() {
    const ok = await notify('confirm', 'Sales API',
        ['Revoke the API key? Your sales bot will stop working until you generate a new one.']);
    if (!ok) return;
    try {
        await ttnApi('api-key', 'DELETE');
        document.getElementById('api-key-once').hidden = true;
        const keyInput = document.getElementById('api-key-value');
        keyInput.value = ''; maskSecretInput(keyInput);
        await loadApiKeyStatus();
    } catch (error) {
        notify('error', 'Sales API', [String(error.message || error)]);
    }
}
async function downloadBackup() {
    try {
        const res = await fetch('./panel/backup', { credentials: 'include', cache: 'no-store' });
        if (!res.ok) throw new Error(`status ${res.status}`);
        const blob = await res.blob();
        const url = URL.createObjectURL(blob);
        const a = elm('a', { href: url, download: 'tipstopnetwork-panel-backup.json' });
        document.body.appendChild(a);
        a.click();
        a.remove();
        URL.revokeObjectURL(url);
    } catch (error) {
        notify('error', 'Backup', [String(error.message || error)]);
    }
}
async function importBackupUi() {
    const input = document.getElementById('backup-file');
    const file = input.files && input.files[0];
    if (!file) { notify('error', 'Backup', ['Choose a backup file first.']); return; }
    const ok = await notify('confirm', 'Backup',
        ['Importing replaces all current users and plans. Continue?']);
    if (!ok) return;
    try {
        const data = JSON.parse(await file.text());
        await ttnApi('backup', 'POST', data);
        await loadPanelUsers();
        await loadPlanPresets();
        notify('success', 'Backup', ['Backup imported.']);
    } catch (error) {
        notify('error', 'Backup', [String(error.message || error)]);
    }
}
(function wireCommercialUi() {
    const on = (id, event, fn) => {
        const el = document.getElementById(id);
        if (el) el.addEventListener(event, fn);
    };
    on('api-key-generate', 'click', generateApiKeyUi);
    on('api-key-revoke', 'click', revokeApiKeyUi);
    on('api-key-copy', 'click', () => copyToClipboard(document.getElementById('api-key-value').value));
    on('plans-save', 'click', savePlans);
    on('backup-download', 'click', downloadBackup);
    on('backup-import', 'click', importBackupUi);
    on('backup-file', 'change', (event) => {
        const name = document.getElementById('backup-file-name');
        if (name) name.textContent = event.target.files[0]?.name || '';
    });
})();

/* TipCloud clean-IP scan (1.0.3) — clean-room browser scanner.
   All probes run in the user's browser on their own internet (VPN must be OFF).
   Auto: fastest clean IPs overall. Country: seeded subranges target that
   country's Cloudflare entry (target, not a guaranteed exit). SNI: ready
   list for Windows SNI Spoofer; spoofing itself is tested in the Windows app. */
const CLEAN_COUNTRIES = [
    { code: 'AUTO', fa: 'خودکار', en: 'Auto', colo: 'AUTO' },
    { code: 'DE', fa: 'آلمان', en: 'Germany', colo: 'FRA' },
    { code: 'NL', fa: 'هلند', en: 'Netherlands', colo: 'AMS' },
    { code: 'FI', fa: 'فنلاند', en: 'Finland', colo: 'HEL' },
    { code: 'GB', fa: 'انگلیس', en: 'United Kingdom', colo: 'LHR' },
    { code: 'US', fa: 'آمریکا', en: 'United States', colo: 'IAD' },
    { code: 'TR', fa: 'ترکیه', en: 'Turkey', colo: 'IST' },
    { code: 'AE', fa: 'امارات', en: 'UAE', colo: 'DXB' },
    { code: 'SG', fa: 'سنگاپور', en: 'Singapore', colo: 'SIN' },
    { code: 'FR', fa: 'فرانسه', en: 'France', colo: 'CDG' }
];
const CLEAN_RANGES = [
    '103.21.244.0/22', '103.22.200.0/22', '103.31.4.0/22', '104.16.0.0/13',
    '104.24.0.0/14', '108.162.192.0/18', '131.0.72.0/22', '141.101.64.0/18',
    '162.158.0.0/15', '172.64.0.0/13', '173.245.48.0/20', '188.114.96.0/20',
    '190.93.240.0/20', '197.234.240.0/22', '198.41.128.0/17'
];
/* Heuristic seed prefixes per target country (anycast: entry target only). */
const CLEAN_SEEDS = {
    DE: ['104.18', '172.67', '188.114.97', '162.159', '104.21'],
    NL: ['104.19', '172.66', '188.114.98', '162.158', '104.20'],
    FI: ['104.17', '172.65', '188.114.99', '141.101.65', '104.22'],
    GB: ['104.16', '172.64', '188.114.96', '162.159', '104.23'],
    US: ['104.24', '172.68', '198.41.129', '162.158', '104.25'],
    TR: ['104.26', '172.69', '188.114.100', '141.101.66', '104.27'],
    AE: ['104.28', '172.70', '188.114.101', '162.159', '104.29'],
    SG: ['104.30', '172.71', '103.21.245', '162.158', '104.31'],
    FR: ['104.16', '172.64', '188.114.97', '162.159', '104.17']
};
const cleanState = { mode: 'auto', country: 'DE', lastAt: 0, running: false, abort: null, sniBest: [],
    autoApply: true, appliedAt: 0, pending: null, listKind: 'panel', applying: false,
    selected: ['AUTO'], appliedGroups: {}, lastGroups: [], lastShowHeaders: true, stateOverride: null };
function cleanSyncMode() {
    const countries = cleanState.selected.filter(c => c !== 'AUTO');
    cleanState.mode = countries.length ? 'country' : 'auto';
    if (countries.length) cleanState.country = countries[0];
}
function cleanGroupName(code) {
    return code === 'AUTO' ? cleanT('خودکار', 'Auto') : cleanCountryName(code);
}
const cleanFa = () => document.documentElement.lang !== 'en';
const cleanT = (fa, en) => cleanFa() ? fa : en;

function cleanCandidates(mode, country, count) {
    const seen = new Set();
    const out = [];
    const rnd = (n) => Math.floor(Math.random() * n);
    const push = (ip) => { if (!seen.has(ip)) { seen.add(ip); out.push(ip); } };
    let guard = 0;
    while (out.length < count && guard++ < count * 30) {
        if (mode === 'country' && CLEAN_SEEDS[country]) {
            const seed = CLEAN_SEEDS[country][rnd(CLEAN_SEEDS[country].length)];
            const parts = seed.split('.');
            while (parts.length < 3) parts.push(String(rnd(256)));
            push(`${parts[0]}.${parts[1]}.${parts[2]}.${1 + rnd(254)}`);
        } else {
            const [base, bits] = CLEAN_RANGES[rnd(CLEAN_RANGES.length)].split('/');
            const size = 2 ** (32 - Number(bits));
            const start = base.split('.').reduce((a, o) => a * 256 + Number(o), 0);
            const n = start + 1 + rnd(Math.min(size - 2, 65534));
            push([24, 16, 8, 0].map(s => Math.floor(n / 2 ** s) % 256).join('.'));
        }
    }
    return out;
}

async function cleanProbe(ip, signal) {
    const started = performance.now();
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort('timeout'), 2500);
    const onAbort = () => ctl.abort('cancel');
    if (signal) signal.addEventListener('abort', onAbort, { once: true });
    try {
        await fetch(`https://${ip}/cdn-cgi/trace`, {
            mode: 'no-cors', cache: 'no-store', signal: ctl.signal
        });
        return { ip, ms: Math.round(performance.now() - started), ok: true };
    } catch (e) {
        const ms = Math.round(performance.now() - started);
        /* A fast TLS/cert rejection still proves the edge answered on this
           network; only a timeout (or user cancel) counts as unreachable. */
        if (ctl.signal.reason === 'timeout' || ctl.signal.reason === 'cancel') {
            return { ip, ms, ok: false };
        }
        return { ip, ms, ok: ms < 2400 };
    } finally {
        clearTimeout(timer);
        if (signal) signal.removeEventListener('abort', onAbort);
    }
}

function cleanScore(results) {
    return results.filter(r => r.ok).sort((a, b) => a.ms - b.ms);
}

function cleanBest(results, limit = 5) {
    const sorted = cleanScore(results);
    const picked = [];
    const used24 = new Set();
    for (const r of sorted) {
        const key = r.ip.split('.').slice(0, 3).join('.');
        if (used24.has(key) && picked.length < limit - 1) continue;
        used24.add(key);
        picked.push(r);
        if (picked.length >= limit) break;
    }
    if (picked.length < Math.min(limit, sorted.length)) {
        for (const r of sorted) {
            if (!picked.includes(r)) picked.push(r);
            if (picked.length >= limit) break;
        }
    }
    return picked;
}

async function runCleanScan(mode, country, onProgress) {
    const count = mode === 'auto' ? 320 : 240;
    const candidates = cleanCandidates(mode, country, count);
    const results = [];
    let done = 0;
    let idx = 0;
    const ctl = new AbortController();
    cleanState.abort = ctl;
    const worker = async () => {
        while (idx < candidates.length && !ctl.signal.aborted) {
            const ip = candidates[idx++];
            results.push(await cleanProbe(ip, ctl.signal));
            done++;
            if (onProgress) onProgress(done, candidates.length, cleanScore(results).length);
        }
    };
    await Promise.all(Array.from({ length: 40 }, worker));
    return { results, cancelled: ctl.signal.aborted, total: candidates.length };
}

function cleanCountryName(code) {
    const c = CLEAN_COUNTRIES.find(x => x.code === code);
    return c ? (cleanFa() ? c.fa : c.en) : code;
}

function renderCleanChips() {
    const box = document.getElementById('cleanCountries');
    if (!box) return;
    box.replaceChildren(...CLEAN_COUNTRIES.map(c => {
        const btn = document.createElement('button');
        btn.type = 'button';
        const active = cleanState.selected.includes(c.code);
        btn.className = 'country' + (active ? ' active' : '');
        const code = document.createElement('span');
        code.className = 'code';
        code.textContent = c.code;
        btn.append(code, document.createTextNode(cleanFa() ? c.fa : c.en));
        btn.setAttribute('aria-pressed', active ? 'true' : 'false');
        btn.onclick = () => {
            if (cleanState.running) return;
            if (cleanState.selected.includes(c.code)) {
                if (cleanState.selected.length === 1) return;
                cleanState.selected = cleanState.selected.filter(x => x !== c.code);
            } else {
                cleanState.selected = CLEAN_COUNTRIES.map(x => x.code)
                    .filter(x => x === c.code || cleanState.selected.includes(x));
            }
            cleanSyncMode();
            cleanState.stateOverride = null;
            renderCleanChips();
            renderCleanHead();
        };
        return btn;
    }));
}

function renderCleanHead() {
    const pill = document.getElementById('cleanLockPillText');
    const btn = document.getElementById('cleanScanBtn');
    const state = document.getElementById('cleanScanState');
    if (!pill || !btn || !state) return;
    const codes = cleanState.selected;
    if (codes.length === 1 && codes[0] === 'AUTO') {
        pill.textContent = cleanT('حالت خودکار', 'Auto mode');
        btn.textContent = cleanT('اسکن خودکار IP تمیز', 'Scan clean IPs automatically');
    } else if (codes.length === 1) {
        const name = cleanCountryName(codes[0]);
        pill.textContent = cleanT(`هدف: ${name}`, `Target: ${name}`);
        btn.textContent = cleanT(`اسکن آنلاین IP تمیز ${name}`, `Scan clean IPs for ${name} now`);
    } else {
        const label = codes.join(' + ');
        pill.textContent = cleanT(`هدف: ${label}`, `Target: ${label}`);
        btn.textContent = cleanT(`اسکن IP تمیز ${label}`, `Scan clean IPs for ${label}`);
    }
    if (!cleanState.running) {
        if (cleanState.stateOverride) {
            state.textContent = cleanT(cleanState.stateOverride[0], cleanState.stateOverride[1]);
            return;
        }
        const pending = cleanState.pending;
        if (pending && cleanState.listKind === 'panel') {
            state.textContent = pending.applied
                ? cleanT(`اسکن تموم شد — ${pending.found} IP تمیز از ${pending.total} پیدا شد، ${pending.appliedIps.length} IP تیک‌خورده روی پنل اعمال شد.`,
                         `Scan done — ${pending.found} clean IPs of ${pending.total} found, ${pending.appliedIps.length} checked IP(s) applied to the panel.`)
                : cleanT(`اسکن تموم شد — ${pending.found} IP تمیز از ${pending.total} پیدا شد؛ هنوز روی پنل اعمال نشده، دکمه «اعمال روی پنل» رو بزن.`,
                         `Scan done — ${pending.found} clean IPs of ${pending.total} found; not applied yet, press “Apply to panel”.`);
        } else {
            state.textContent = cleanState.lastAt
                ? cleanT(`آخرین اسکن: ${new Date(cleanState.lastAt).toLocaleString('fa-IR')}`,
                         `Last scan: ${new Date(cleanState.lastAt).toLocaleString()}`)
                : cleanT('هنوز اسکنی انجام نشده', 'No scan yet');
        }
    }
}

function cleanCheckedIps() {
    return [...new Set([...document.querySelectorAll('#cleanIpList .ipcheck:checked')]
        .map(el => el.dataset.ip).filter(Boolean))];
}

function cleanCheckedGroups() {
    const groups = {};
    document.querySelectorAll('#cleanIpList .ipcheck:checked').forEach(el => {
        const code = el.dataset.group || 'AUTO';
        if (!groups[code]) groups[code] = [];
        if (!groups[code].includes(el.dataset.ip)) groups[code].push(el.dataset.ip);
    });
    return groups;
}

function renderCleanGroups(groups, preserve = false, showHeaders = true) {
    const list = document.getElementById('cleanIpList');
    if (!list) return;
    cleanState.lastGroups = groups;
    cleanState.lastShowHeaders = showHeaders;
    const prevChecked = new Set([...document.querySelectorAll('#cleanIpList .ipcheck:checked')]
        .map(el => `${el.dataset.group || 'AUTO'}|${el.dataset.ip}`));
    const children = [];
    for (const group of groups) {
        if (showHeaders && groups.length) {
            const head = document.createElement('div');
            head.className = 'grouphead';
            const title = document.createElement('strong');
            title.textContent = `${cleanGroupName(group.code)} · ${group.code}`;
            const meta = document.createElement('span');
            meta.className = 'groupmeta';
            meta.textContent = cleanT(
                `${group.best.length} IP تمیز از ${group.total} — کانفیگ ${group.code} توی اشتراک`,
                `${group.best.length} clean IPs of ${group.total} — ${group.code} configs in subscription`);
            const all = document.createElement('button');
            all.type = 'button';
            all.className = 'button scan-reset groupbtn';
            all.textContent = cleanT('همه', 'All');
            all.onclick = () => {
                document.querySelectorAll(`#cleanIpList .ipcheck[data-group="${group.code}"]`)
                    .forEach(el => { el.checked = true; });
                onCleanSelectionChange();
            };
            const none = document.createElement('button');
            none.type = 'button';
            none.className = 'button scan-reset groupbtn';
            none.textContent = cleanT('هیچ‌کدام', 'None');
            none.onclick = () => {
                document.querySelectorAll(`#cleanIpList .ipcheck[data-group="${group.code}"]`)
                    .forEach(el => { el.checked = false; });
                onCleanSelectionChange();
            };
            head.append(title, meta, all, none);
            children.push(head);
        }
        group.best.forEach((r, i) => {
            const row = document.createElement('div');
            row.className = 'iprow' + (i === 0 ? ' best' : '');
            const check = document.createElement('input');
            check.type = 'checkbox';
            check.className = 'ipcheck';
            check.dataset.ip = r.ip;
            check.dataset.group = group.code;
            check.checked = preserve ? prevChecked.has(`${group.code}|${r.ip}`) : true;
            check.setAttribute('aria-label',
                cleanT(`انتخاب IP ${r.ip} برای ${group.code}`, `Select IP ${r.ip} for ${group.code}`));
            check.addEventListener('change', onCleanSelectionChange);
            const ip = document.createElement('span');
            ip.className = 'ip';
            ip.textContent = r.ip;
            const coloPill = document.createElement('span');
            coloPill.className = 'colopill';
            coloPill.textContent = group.colo || group.code;
            const ping = document.createElement('span');
            ping.className = 'pingpill' + (r.ms > 450 ? ' mid' : '');
            ping.textContent = `${r.ms} ms`;
            ping.title = cleanT(`پینگ دقیق: ${r.ms} میلی‌ثانیه`, `Exact ping: ${r.ms} ms`);
            row.append(check, ip, coloPill, ping);
            if (i === 0) {
                const tag = document.createElement('span');
                tag.className = 'besttag';
                tag.textContent = cleanT('بهترین', 'Best');
                row.append(tag);
            }
            children.push(row);
        });
        if (!group.best.length && showHeaders) {
            const empty = document.createElement('div');
            empty.className = 'groupempty';
            empty.textContent = cleanT(
                `برای ${cleanGroupName(group.code)} IP تمیزی پیدا نشد.`,
                `No clean IP found for ${cleanGroupName(group.code)}.`);
            children.push(empty);
        }
    }
    list.replaceChildren(...children);
    const selectRow = document.getElementById('cleanSelectRow');
    if (selectRow) selectRow.hidden = !groups.some(g => g.best.length);
}

function renderCleanResults(best, colo, preserve = false) {
    renderCleanGroups(best.length
        ? [{ code: 'AUTO', best, colo, found: best.length, total: best.length }] : [],
        preserve, false);
}

function cleanTimeText(ts) {
    return ts ? (cleanFa() ? new Date(ts).toLocaleString('fa-IR')
        : new Date(ts).toLocaleString()) : '';
}

function renderCleanApply() {
    const bar = document.getElementById('cleanApplyBar');
    const btn = document.getElementById('cleanApplyBtn');
    const state = document.getElementById('cleanApplyState');
    if (!bar || !btn || !state) return;
    const pending = cleanState.pending;
    if (!pending || cleanState.listKind !== 'panel') { bar.hidden = true; return; }
    bar.hidden = false;
    const checked = cleanCheckedIps();
    btn.textContent = pending.applied
        ? cleanT('اعمال دوباره روی پنل', 'Re-apply to panel')
        : cleanT('اعمال روی پنل', 'Apply to panel');
    btn.disabled = cleanState.applying || cleanState.running || !checked.length;
    state.className = 'applystate';
    if (!checked.length) {
        state.classList.add('warn');
        state.textContent = cleanT(
            'هیچ IPای تیک نخورده — حداقل یک IP رو تیک بزن تا بشه روی پنل اعمالش کرد.',
            'No IP is checked — tick at least one IP to apply it to the panel.');
    } else if (pending.applied) {
        state.classList.add('ok');
        state.textContent = cleanT(
            `✓ روی پنل اعمال شد (${pending.appliedIps.length} IP) — ${cleanTimeText(pending.appliedAt)}. تیک‌ها رو عوض کردی؟ «اعمال دوباره» رو بزن. اشتراک رو توی برنامه‌ت تازه کن.`,
            `✓ Applied to the panel (${pending.appliedIps.length} IPs) — ${cleanTimeText(pending.appliedAt)}. Changed the ticks? Press re-apply. Refresh the subscription in your app.`);
    } else {
        state.classList.add('warn');
        state.textContent = cleanT(
            `${checked.length} IP تیک‌خورده آماده‌ست ولی هنوز روی پنل اعمال نشده — دکمه «اعمال روی پنل» رو بزن.`,
            `${checked.length} checked IP(s) ready but not applied yet — press “Apply to panel”.`);
    }
}

function onCleanSelectionChange() {
    if (cleanState.listKind === 'sni') { renderCleanSniOutput(); return; }
    renderCleanApply();
}

function renderCleanSniOutput() {
    const out = document.getElementById('cleanSniOut');
    const copy = document.getElementById('cleanSniCopy');
    const download = document.getElementById('cleanSniDownload');
    if (!out) return;
    const checked = new Set(cleanCheckedIps());
    const best = cleanState.sniBest.filter(r => checked.has(r.ip));
    if (!best.length) {
        out.value = cleanT(
            'هیچ IPای تیک نخورده — حداقل یک IP رو تیک بزن تا لیست SNI ساخته بشه.',
            'No IP is checked — tick at least one IP to build the SNI list.');
        if (copy) copy.disabled = true;
        if (download) download.disabled = true;
        return;
    }
    const host = window.location.hostname;
    out.value = [
        '# TipCloud — Windows SNI Spoofer clean IPs',
        '# Scanned in your browser on your own internet (VPN OFF).',
        '# The browser cannot test actual SNI spoofing; test in the Windows app.',
        `connect_ip = ${best[0].ip}`,
        `clean_ips = ${best.map(r => r.ip).join(', ')}`,
        `host = ${host}`,
        'port = 443',
        ...best.map(r => `${r.ip}  # ${r.ms} ms`)
    ].join('\n');
    if (copy) copy.disabled = false;
    if (download) download.disabled = false;
}

async function applyCleanSettings(ips, mode, country, groups = {}) {
    const form = validateSettings();
    if (!form) return false;
    form.cleanIPs = ips;
    form.cleanScanMode = mode;
    form.cleanScanCountry = country;
    form.cleanScanLastAt = Date.now();
    form.cleanScanAutoApply = cleanState.autoApply;
    form.cleanScanAppliedAt = Date.now();
    form.cleanScanCountries = [...cleanState.selected];
    form.cleanCountryIPs = groups;
    const ta = document.getElementById('cleanIPs');
    if (ta) { ta.value = ips.join('\r\n'); ta.rows = Math.max(1, ips.length); }
    const ok = await updateSettings({ preventDefault() { }, stopPropagation() { } }, form);
    if (ok) {
        cleanState.lastAt = form.cleanScanLastAt;
        cleanState.appliedAt = form.cleanScanAppliedAt;
        cleanState.appliedGroups = groups;
    }
    return ok;
}

async function applySelectedClean(auto) {
    const pending = cleanState.pending;
    if (!pending || cleanState.applying) return false;
    const groups = cleanCheckedGroups();
    const ips = [...new Set(Object.values(groups).flat())];
    const state = document.getElementById('cleanScanState');
    if (!ips.length) {
        renderCleanApply();
        if (state) state.textContent = cleanT(
            'هیچ IPای تیک نخورده — حداقل یک IP رو تیک بزن تا بشه روی پنل اعمالش کرد.',
            'No IP is checked — tick at least one IP to apply it to the panel.');
        return false;
    }
    cleanState.applying = true;
    renderCleanApply();
    try {
        const ok = await applyCleanSettings(ips, pending.mode, pending.country, groups);
        if (!ok) {
            if (state) state.textContent = cleanT(
                'اعمال روی پنل انجام نشد؛ دوباره دکمه «اعمال روی پنل» رو بزن.',
                'Applying to the panel failed; press “Apply to panel” again.');
            return false;
        }
        pending.applied = true;
        pending.appliedIps = ips;
        pending.appliedGroups = groups;
        pending.appliedAt = cleanState.appliedAt;
        const applied = document.getElementById('cleanApplied');
        const text = document.getElementById('cleanAppliedText');
        if (applied && text) {
            text.replaceChildren(
                document.createTextNode(cleanT(
                    `${auto ? 'اعمال خودکار: ' : ''}${ips.length} IP تیک‌خورده (${Object.keys(groups).join(' + ')}) روی کانفیگ‌ها و لینک اشتراک اعمال شدند: `,
                    `${auto ? 'Auto-applied: ' : ''}${ips.length} checked IP(s) (${Object.keys(groups).join(' + ')}) applied to the configs and subscription link: `)),
                Object.assign(document.createElement('code'), { textContent: ips[0] }),
                document.createTextNode(cleanT(
                    ` — ${cleanTimeText(pending.appliedAt)} — اشتراک رو توی برنامه‌ت تازه کن تا کانفیگ‌های جدید بیان.`,
                    ` — ${cleanTimeText(pending.appliedAt)} — refresh the subscription in your app to get the new configs.`)));
            applied.hidden = false;
        }
        if (state) state.textContent = cleanT(
            `اسکن تموم شد — ${pending.found} IP تمیز از ${pending.total} پیدا شد، ${ips.length} IP تیک‌خورده روی پنل اعمال شد.`,
            `Scan done — ${pending.found} clean IPs of ${pending.total} found, ${ips.length} checked IP(s) applied to the panel.`);
        return true;
    } finally {
        cleanState.applying = false;
        renderCleanApply();
        renderCleanHead();
    }
}

async function persistCleanAutoApply() {
    const form = validateSettings();
    if (!form) return false;
    form.cleanScanMode = cleanState.mode;
    form.cleanScanCountry = cleanState.country;
    form.cleanScanLastAt = cleanState.lastAt;
    form.cleanScanAutoApply = cleanState.autoApply;
    form.cleanScanAppliedAt = cleanState.appliedAt;
    form.cleanScanCountries = [...cleanState.selected];
    form.cleanCountryIPs = cleanState.appliedGroups || {};
    return updateSettings({ preventDefault() { }, stopPropagation() { } }, form);
}

async function startCleanScan(kind) {
    if (cleanState.running) return;
    const ok = await notify('confirm',
        cleanT('قبل از اسکن', 'Before scanning'),
        [cleanT('VPN حتماً خاموش باشد؛ اسکن با اینترنت ایران خودت و بدون VPN انجام می‌شود. ادامه می‌دهی؟',
                'Your VPN must be OFF; the scan runs on your own Iranian internet with no VPN. Continue?')]);
    if (!ok) return;
    cleanState.stateOverride = null;
    const codes = kind === 'sni' ? ['AUTO'] : [...cleanState.selected];
    cleanState.running = true;
    const btn = document.getElementById('cleanScanBtn');
    const sniBtn = document.getElementById('cleanSniScanBtn');
    const cancel = document.getElementById('cleanScanCancel');
    const progress = document.getElementById('cleanProgress');
    const fill = document.getElementById('cleanProgressFill');
    const state = document.getElementById('cleanScanState');
    const applied = document.getElementById('cleanApplied');
    btn.disabled = true;
    if (sniBtn) sniBtn.disabled = true;
    cancel.hidden = false;
    progress.hidden = false;
    applied.hidden = true;
    fill.style.width = '0%';
    try {
        const groups = [];
        let cancelled = false;
        for (let gi = 0; gi < codes.length; gi++) {
            const code = codes[gi];
            const mode = code === 'AUTO' ? 'auto' : 'country';
            const name = cleanGroupName(code);
            const run = await runCleanScan(mode, code, (done, all, found) => {
                fill.style.width = `${Math.round((gi + done / all) / codes.length * 100)}%`;
                state.textContent = codes.length > 1
                    ? cleanT(`در حال اسکن ${name} (${gi + 1} از ${codes.length}) از شبکه تو… ${done} از ${all} IP تست شد، ${found} تمیز پیدا شد`,
                             `Scanning ${name} (${gi + 1}/${codes.length}) from your network… ${done}/${all} tested, ${found} clean found`)
                    : cleanT(`در حال اسکن از شبکه تو… ${done} از ${all} IP تست شد، ${found} تمیز پیدا شد`,
                             `Scanning from your network… ${done}/${all} tested, ${found} clean found`);
            });
            if (run.cancelled) { cancelled = true; break; }
            groups.push({
                code,
                best: cleanBest(run.results, 5),
                colo: code === 'AUTO' ? 'AUTO'
                    : (CLEAN_COUNTRIES.find(c => c.code === code)?.colo || code),
                found: cleanScore(run.results).length,
                total: run.total
            });
            if (kind !== 'sni') renderCleanGroups(groups);
        }
        if (cancelled) {
            cleanState.stateOverride = ['اسکن لغو شد؛ تنظیم قبلی دست نخورد.',
                'Scan cancelled; previous settings kept.'];
            state.textContent = cleanT(...cleanState.stateOverride);
            if (cleanState.pending) renderCleanGroups(cleanState.pending.groups);
            renderCleanApply();
            return;
        }
        const found = groups.reduce((s, g) => s + g.found, 0);
        const total = groups.reduce((s, g) => s + g.total, 0);
        const anyBest = groups.some(g => g.best.length);
        if (!anyBest) {
            /* None found anywhere: no settings change at all. */
            cleanState.pending = null;
            cleanState.stateOverride = [
                'هیچ IP تمیزی پیدا نشد؛ تنظیم قبلی دست نخورد. VPN خاموش باشد و دوباره اسکن کن.',
                'No clean IP found; previous settings kept. Make sure the VPN is off and scan again.'];
            state.textContent = cleanT(...cleanState.stateOverride);
            renderCleanGroups(groups, false, kind !== 'sni');
            renderCleanApply();
            return;
        }
        if (kind === 'sni') {
            cleanState.listKind = 'sni';
            cleanState.pending = null;
            cleanState.sniBest = groups[0].best;
            renderCleanGroups(groups, false, false);
            renderCleanApply();
            renderCleanSniOutput();
            cleanState.stateOverride = [
                `اسکن SNI تموم شد — ${groups[0].best.length} IP آماده کپی و دانلود است؛ فقط IPهای تیک‌خورده توی لیست میان.`,
                `SNI scan done — ${groups[0].best.length} IPs ready to copy or download; only checked IPs go into the list.`];
            state.textContent = cleanT(...cleanState.stateOverride);
            return;
        }
        cleanState.listKind = 'panel';
        renderCleanGroups(groups);
        cleanState.pending = {
            groups, mode: cleanState.mode, country: cleanState.country,
            found, total, applied: false, appliedIps: [], appliedGroups: {}, appliedAt: 0
        };
        if (cleanState.autoApply) {
            await applySelectedClean(true);
        } else {
            applied.hidden = true;
            state.textContent = cleanT(
                `اسکن تموم شد — ${found} IP تمیز از ${total} پیدا شد؛ هنوز روی پنل اعمال نشده، دکمه «اعمال روی پنل» رو بزن.`,
                `Scan done — ${found} clean IPs of ${total} found; not applied yet, press “Apply to panel”.`);
            renderCleanApply();
        }
    } finally {
        cleanState.running = false;
        cleanState.abort = null;
        btn.disabled = false;
        if (sniBtn) sniBtn.disabled = false;
        cancel.hidden = true;
        progress.hidden = true;
        renderCleanHead();
    }
}

function initCleanScan(settings) {
    if (!document.getElementById('cleanCountries')) return;
    if (settings) {
        if (['auto', 'country', 'sni'].includes(settings.cleanScanMode)) {
            cleanState.mode = settings.cleanScanMode === 'sni' ? 'auto' : settings.cleanScanMode;
        }
        if (CLEAN_SEEDS[settings.cleanScanCountry]) cleanState.country = settings.cleanScanCountry;
        cleanState.lastAt = Number(settings.cleanScanLastAt) || 0;
        cleanState.autoApply = settings.cleanScanAutoApply !== false;
        cleanState.appliedAt = Number(settings.cleanScanAppliedAt) || 0;
        const validCodes = CLEAN_COUNTRIES.map(c => c.code);
        if (Array.isArray(settings.cleanScanCountries) && settings.cleanScanCountries.length
            && settings.cleanScanCountries.every(c => validCodes.includes(c))) {
            cleanState.selected = validCodes.filter(c => settings.cleanScanCountries.includes(c));
        } else if (cleanState.mode === 'country') {
            cleanState.selected = [cleanState.country];
        } else {
            cleanState.selected = ['AUTO'];
        }
        cleanSyncMode();
        cleanState.appliedGroups = settings.cleanCountryIPs
            && typeof settings.cleanCountryIPs === 'object' && !Array.isArray(settings.cleanCountryIPs)
            ? settings.cleanCountryIPs : {};
    }
    const toggle = document.getElementById('cleanAutoApply');
    if (toggle) toggle.checked = cleanState.autoApply;
    renderCleanChips();
    renderCleanHead();
    renderCleanApply();
}

(function wireCleanScan() {
    const on = (id, fn) => {
        const el = document.getElementById(id);
        if (el) el.addEventListener('click', fn);
    };
    on('cleanScanBtn', () => startCleanScan('panel'));
    on('cleanApplyBtn', () => applySelectedClean(false));
    on('cleanSelectAll', () => {
        document.querySelectorAll('#cleanIpList .ipcheck')
            .forEach(el => { el.checked = true; });
        onCleanSelectionChange();
    });
    on('cleanSelectNone', () => {
        document.querySelectorAll('#cleanIpList .ipcheck')
            .forEach(el => { el.checked = false; });
        onCleanSelectionChange();
    });
    const autoToggle = document.getElementById('cleanAutoApply');
    if (autoToggle) autoToggle.addEventListener('change', async () => {
        cleanState.autoApply = autoToggle.checked;
        if (cleanState.autoApply && cleanState.pending && !cleanState.pending.applied
            && cleanState.listKind === 'panel' && cleanCheckedIps().length) {
            await applySelectedClean(true);
        } else {
            await persistCleanAutoApply();
            renderCleanApply();
        }
    });
    on('cleanSniScanBtn', () => startCleanScan('sni'));
    on('cleanScanCancel', () => { if (cleanState.abort) cleanState.abort.abort(); });
    on('cleanScanReset', async () => {
        if (cleanState.running) return;
        const ok = await notify('confirm',
            cleanT('برگشت به پیش‌فرض', 'Reset to default'),
            [cleanT('IP تمیز به www.speedtest.net برگردد؟',
                    'Reset clean IPs to www.speedtest.net?')]);
        if (!ok) return;
        cleanState.selected = ['AUTO'];
        cleanSyncMode();
        if (await applyCleanSettings(['www.speedtest.net'], 'auto', cleanState.country, {})) {
            cleanState.pending = null;
            cleanState.listKind = 'panel';
            renderCleanGroups([]);
            document.getElementById('cleanApplied').hidden = true;
            renderCleanApply();
            renderCleanChips();
            renderCleanHead();
        }
    });
    on('cleanSniCopy', () => copyToClipboard(document.getElementById('cleanSniOut').value));
    on('cleanSniDownload', () => {
        const blob = new Blob([document.getElementById('cleanSniOut').value],
            { type: 'text/plain;charset=utf-8' });
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = 'tipcloud-sni-spoofer.txt';
        a.click();
        URL.revokeObjectURL(a.href);
    });
    new MutationObserver(() => {
        renderCleanChips();
        renderCleanHead();
        if (cleanState.lastGroups && cleanState.lastGroups.length) {
            renderCleanGroups(cleanState.lastGroups, true, cleanState.lastShowHeaders);
            if (cleanState.listKind === 'sni') renderCleanSniOutput();
        }
        renderCleanApply();
    }).observe(document.documentElement, { attributes: true, attributeFilter: ['lang'] });
    initCleanScan(null);
})();

/* TipCloud live connected-IP monitoring (1.0.6): authenticated panel
   endpoint, auto-refresh ~10s while the page is visible. */
let liveLastData = null;
function liveRelative(ts, now) {
    const sec = Math.max(0, Math.round((now - ts) / 1000));
    if (sec < 45) return cleanT('همین الان', 'just now');
    const min = Math.round(sec / 60);
    if (min < 60) return cleanT(`${min} دقیقه پیش`, `${min} min ago`);
    const hr = Math.round(min / 60);
    return cleanT(`${hr} ساعت پیش`, `${hr} h ago`);
}
function renderLiveConnections(data) {
    liveLastData = data;
    const list = document.getElementById('liveList');
    const pill = document.getElementById('liveOnlineText');
    if (!list || !pill) return;
    const connections = (data && data.connections) || [];
    const now = (data && data.now) || Date.now();
    const online = data && typeof data.online === 'number'
        ? data.online : new Set(connections.map(c => c.ip)).size;
    pill.textContent = cleanT(`${online} آنلاین`, `${online} online`);
    if (!connections.length) {
        const empty = document.createElement('div');
        empty.className = 'liveempty';
        empty.textContent = cleanT(
            'هنوز اتصال زنده‌ای ثبت نشده — وقتی کاربری با کانفیگ‌های این پنل وصل بشه، IPش اینجا میاد.',
            'No live connection recorded yet — when a client connects with this panel’s configs, its IP appears here.');
        list.replaceChildren(empty);
        return;
    }
    list.replaceChildren(...connections.map(c => {
        const active = now - c.lastSeen < 2 * 60 * 1000;
        const row = document.createElement('div');
        row.className = 'liverow' + (active ? ' active' : '');
        const dot = document.createElement('span');
        dot.className = 'livedot';
        const ip = document.createElement('span');
        ip.className = 'liveip';
        ip.textContent = c.ip;
        const geo = document.createElement('span');
        geo.className = 'livegeo';
        geo.textContent = [c.country, c.city, c.colo].filter(Boolean).join(' · ')
            || cleanT('موقعیت نامشخص', 'Unknown location');
        const proto = document.createElement('span');
        proto.className = 'liveproto';
        proto.textContent = c.protocol;
        const seen = document.createElement('span');
        seen.className = 'liveseen';
        seen.textContent = cleanT(
            `آخرین فعالیت: ${liveRelative(c.lastSeen, now)} · ${c.count} اتصال`,
            `Last seen: ${liveRelative(c.lastSeen, now)} · ${c.count} connection(s)`);
        const badge = document.createElement('span');
        badge.className = 'livebadge' + (active ? '' : ' idle');
        badge.textContent = active ? cleanT('فعال', 'Active') : cleanT('بی‌فعالیت', 'Idle');
        row.append(dot, ip, geo, proto, seen, badge);
        return row;
    }));
}
async function refreshLiveConnections() {
    if (!document.getElementById('liveList')) return;
    try {
        const res = await fetch('./panel/live-connections', {
            credentials: 'include', cache: 'no-store'
        });
        const { success, body } = await res.json();
        if (success && body) renderLiveConnections(body);
        else if (!liveLastData) renderLiveConnections({ connections: [], online: 0, now: Date.now() });
    } catch {
        if (!liveLastData) renderLiveConnections({ connections: [], online: 0, now: Date.now() });
    }
}
(function wireLiveConnections() {
    if (!document.getElementById('liveList')) return;
    renderLiveConnections({ connections: [], online: 0, now: Date.now() });
    refreshLiveConnections();
    setInterval(() => {
        if (document.visibilityState === 'visible') refreshLiveConnections();
    }, 10000);
    document.addEventListener('visibilitychange', () => {
        if (document.visibilityState === 'visible') refreshLiveConnections();
    });
    new MutationObserver(() => { if (liveLastData) renderLiveConnections(liveLastData); })
        .observe(document.documentElement, { attributes: true, attributeFilter: ['lang'] });
})();

/* ===== TipCloud Superset: 9-section views, live log, in-panel update ===== */
const TC_VIEWS = {
    dashboard: ['.app-hero', '.tc-stats-wrap', '#sec-admin', '#subscriptions', '#sec-myip'],
    configs: ['#subscriptions', '#sec-clients'],
    cleanip: ['#sec-cleanip'],
    live: ['#sec-live'],
    users: ['#sec-users', '#sec-admins'],
    sales: ['#sec-api'],
    network: ['#sec-proxy', '#sec-doh'],
    bot: ['#sec-botbackup'],
    settings: ['#sec-settings-new']
};
const TC_ALL_BLOCKS = ['.app-hero','.tc-stats-wrap','#sec-admin','#subscriptions','#sec-myip','#sec-clients','#sec-cleanip','#sec-live','#sec-users','#sec-admins','#sec-api','#sec-proxy','#sec-doh','#sec-botbackup','#sec-settings-new'];
let tcCurrentView = 'dashboard';
function tcShowView(view) {
    if (!TC_VIEWS[view]) view = 'dashboard';
    tcCurrentView = view;
    const show = new Set(TC_VIEWS[view]);
    for (const sel of TC_ALL_BLOCKS) {
        document.querySelectorAll(sel).forEach(el => {
            if (el.id === 'sec-admins' || el.id === 'sec-api') {
                el.hidden = !(show.has(sel) && el.dataset.tcAllowed === '1');
            } else {
                el.hidden = !show.has(sel);
            }
        });
    }
    document.querySelectorAll('.tc-navbtn').forEach(b => b.classList.toggle('active', b.dataset.view === view));
    try { history.replaceState(null, '', '#' + view); } catch {}
    window.scrollTo({ top: 0, behavior: 'smooth' });
    if (view === 'settings') tcRefreshLog();
}
function tcInitSuperset() {
    // Move Telegram + Import/Export accordions into Bot & Backup; Settings accordion into Settings.
    const botSlot = document.getElementById('tcBotSlot');
    const setSlot = document.getElementById('tcSettingsSlot');
    document.querySelectorAll('.accordion-item').forEach(item => {
        const h = item.querySelector('summary h3')?.textContent?.trim();
        if (h === 'Telegram Bot' || h === 'Import - Export') botSlot?.appendChild(item);
        if (h === 'Settings') setSlot?.appendChild(item);
    });
    document.querySelectorAll('.tc-navbtn').forEach(b => b.addEventListener('click', () => tcShowView(b.dataset.view)));
    const fromHash = location.hash.replace('#', '');
    tcShowView(TC_VIEWS[fromHash] ? fromHash : 'dashboard');
    tcInitLog();
    tcInitUpdate();
}
let tcLogTimer = null;
async function tcRefreshLog() {
    const view = document.getElementById('tcLogView');
    if (!view) return;
    try {
        const res = await fetch('./panel/logs');
        const data = await res.json();
        const entries = data?.body?.entries ?? data?.entries ?? [];
        view.textContent = entries.length
            ? entries.map(e => tcMaskProblemReport(`[${new Date(e.ts).toLocaleTimeString('en-GB')}] ${String(e.level || 'INFO').toUpperCase()}  ${e.msg}`)).join('\n')
            : 'No log lines yet.';
        view.scrollTop = view.scrollHeight;
    } catch { view.textContent = 'Log is not available right now.'; }
}
function tcLogText() { return document.getElementById('tcLogView')?.textContent || ''; }
function tcInitLog() {
    const live = document.getElementById('tcLogLive');
    const arm = () => {
        clearInterval(tcLogTimer);
        if (live?.checked) tcLogTimer = setInterval(() => { if (tcCurrentView === 'settings') tcRefreshLog(); }, 5000);
    };
    live?.addEventListener('change', arm); arm();
    document.getElementById('tcReportProblem')?.addEventListener('click', tcProblemReportAction);
    document.getElementById('tcReportCopy')?.addEventListener('click', tcProblemReportCopy);
    document.getElementById('tcReportShare')?.addEventListener('click', tcProblemReportShare);
    document.getElementById('tcLogCopy')?.addEventListener('click', async () => {
        const ok = await tcCopyProblemReport(tcMaskProblemReport(tcLogText().split(/\r?\n/).slice(-300).join('\n')));
        tcLogState(ok ? 'Log copied.' : 'Copy failed — select the text manually.');
    });
    document.getElementById('tcLogSave')?.addEventListener('click', () => {
        const blob = new Blob([tcMaskProblemReport(tcLogText().split(/\r?\n/).slice(-300).join('\n'))], { type: 'text/plain;charset=utf-8' });
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = 'tipcloud-live-log.txt';
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 2000);
        tcLogState('Log saved.');
    });
    document.getElementById('tcLogClear')?.addEventListener('click', async () => {
        await fetch('./panel/logs/clear', { method: 'POST' }).catch(() => {});
        tcRefreshLog(); tcLogState('Log cleared.');
    });
}

/* TC_REPORT_PROBLEM_START */
/* TipCloud one-tap problem report (idea 1): fixed Persian template,
   mandatory masking before preview/copy/share, no automatic sending. */
function tcMaskProblemReport(input) {
    let out = String(input ?? '');
    out = out.replace(/\b(vless|vmess|trojan|ss|ssr|hysteria2?|tuic|wireguard):\/\/[^\s"'<>]+/gi, (whole, proto) => {
        let label = '';
        const hash = whole.indexOf('#');
        if (hash >= 0) {
            try { label = decodeURIComponent(whole.slice(hash + 1)); } catch { label = whole.slice(hash + 1); }
            label = label.replace(/[\r\n\t]+/g, ' ').trim().slice(0, 60);
            if (!label || label.includes('://') || label.includes('@')) label = '';
        }
        return proto.toLowerCase() + '://***' + (label ? ' #' + label : '');
    });
    out = out.replace(/\bhttps?:\/\/[^\s"'<>]+|\bwss?:\/\/[^\s"'<>]+/gi, (whole) => {
        const suffixMatch = whole.match(/[),.;\]}]+$/);
        const suffix = suffixMatch ? suffixMatch[0] : '';
        const raw = suffix ? whole.slice(0, -suffix.length) : whole;
        try {
            const url = new URL(raw);
            if (/(^|\.)workers\.dev$/i.test(url.hostname) || /(^|\.)pages\.dev$/i.test(url.hostname)
                || /\/(panel|login|sub)(\/|$)/i.test(url.pathname)) {
                return url.protocol + '//***' + suffix;
            }
            if (url.username || url.password) { url.username = '***'; url.password = ''; }
            for (const key of [...url.searchParams.keys()]) {
                if (/(token|key|password|passwd|pwd|secret|sub|auth|session|cookie|credential)/i.test(key)) {
                    url.searchParams.set(key, '***');
                }
            }
            url.pathname = url.pathname.split('/').map(seg =>
                /^[A-Za-z0-9_-]{24,}$/.test(seg) ? '***' : seg).join('/');
            return url.toString().replaceAll('%2A%2A%2A', '***') + suffix;
        } catch {
            return '***' + suffix;
        }
    });
    out = out
        .replace(/\b(authorization\s*[:=]\s*)(?:bearer|basic)?\s*[^\s,;]+/gi, '$1***')
        .replace(/\b(set-cookie|cookie)(\s*[:=]\s*)[^\r\n]+/gi, '$1$2***')
        .replace(/\b(Bearer|Basic)\s+[A-Za-z0-9._\-~+/=]+/gi, '$1 ***')
        .replace(/(["']?(?:password|passwd|pwd|pass|token|api[_ -]?token|api[_ -]?key|secret|authorization|cookie|session(?:id)?|uuid|trpass|vlUUID|private[_ -]?key)["']?\s*(?::|=|\bis\b)\s*)(?:"[^"]*"|'[^']*'|[^\s,;}\]]+)/gi, (whole, prefix) => {
            const value = whole.slice(prefix.length);
            return value.startsWith('***') ? prefix + '***' + value.slice(3) : prefix + '***';
        })
        .replace(/\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/gi, '***')
        .replace(/\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g, '***')
        .replace(/(?:\+98[\s-]?|0098[\s-]?|0)9(?:[\s-]?\d){9}\b/g, '***')
        .replace(/\+\d{1,3}(?:[\s-]\d{2,4}){2,4}\b/g, '***')
        .replace(/\b(?:\d{1,3}\.){3}\d{1,3}\b/g, '***')
        .replace(/(?:\b[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){4,7}\b|\b[0-9a-f]{0,4}::[0-9a-f:]+\b)/gi, '***')
        .replace(/\/[A-Za-z0-9_-]{12,}\/(panel|login|sub)\b/g, '/***/$1')
        .replace(/\b(?:sk-[A-Za-z0-9_-]{16,}|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|xox[baprs]-[A-Za-z0-9-]{10,})\b/g, '***')
        .replace(/\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\b/g, '***')
        .replace(/\b[0-9a-f]{32,}\b/gi, '***')
        .replace(/\b[A-Za-z0-9_-]{40,}\b/g, '***');
    return out;
}
function tcProblemReportTime(date = new Date()) {
    const pad = n => String(n).padStart(2, '0');
    const offsetMin = -date.getTimezoneOffset();
    const sign = offsetMin >= 0 ? '+' : '-';
    const abs = Math.abs(offsetMin);
    let zone = '';
    try { zone = Intl.DateTimeFormat().resolvedOptions().timeZone || ''; } catch {}
    return date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate())
        + 'T' + pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds())
        + sign + pad(Math.floor(abs / 60)) + ':' + pad(abs % 60)
        + (zone ? ' (' + zone + ')' : '');
}
function tcBuildProblemReport(options = {}) {
    const field = value => tcMaskProblemReport(String(value ?? 'نامشخص')).replace(/[\r\n]+/g, ' ').trim() || 'نامشخص';
    const rawLog = String(options.log ?? '').trim();
    const emptyLog = !rawLog || rawLog === 'No log lines yet.' || rawLog === 'Log is not available right now.';
    const logLines = emptyLog ? [] : tcMaskProblemReport(rawLog).split(/\r?\n/).slice(-300);
    return [
        'TipsTopNetwork — گزارش مشکل',
        'اپ: ' + field(options.app),
        'نسخه: ' + field(options.version),
        'دستگاه: ' + field(options.device),
        'شبکه: ' + field(options.network),
        'وضعیت: ' + field(options.status),
        'زمان: ' + field(options.time || tcProblemReportTime()),
        '--- لاگ (ماسک‌شده، حداکثر ۳۰۰ خط آخر) ---',
        logLines.length ? logLines.join('\n') : 'لاگی ثبت نشده',
        '--- پایان گزارش ---'
    ].join('\n');
}
async function tcProblemReportDevice() {
    const ua = navigator.userAgent || '';
    let model = '', platform = '', platformVersion = '';
    try {
        const data = navigator.userAgentData;
        platform = data?.platform || '';
        if (data?.getHighEntropyValues) {
            const high = await data.getHighEntropyValues(['model', 'platform', 'platformVersion']);
            model = high.model || '';
            platform = high.platform || platform;
            platformVersion = high.platformVersion || '';
        }
    } catch {}
    let os = platform || 'نامشخص';
    const android = ua.match(/Android\s+([\d.]+)(?:;\s*([^;)]+))?/i);
    const ios = ua.match(/(?:iPhone|iPad).*OS\s+([\d_]+)/i);
    const windows = ua.match(/Windows NT\s+([\d.]+)/i);
    const mac = ua.match(/Mac OS X\s+([\d_]+)/i);
    if (android) { os = 'Android ' + android[1]; if (!model && android[2]) model = android[2].replace(/\s+Build\/.*$/i, '').trim(); }
    else if (ios) { os = 'iOS ' + ios[1].replaceAll('_', '.'); if (!model) model = /iPad/i.test(ua) ? 'iPad' : 'iPhone'; }
    else if (windows) os = 'Windows ' + ({ '10.0': '10/11', '6.3': '8.1', '6.2': '8', '6.1': '7' }[windows[1]] || windows[1]);
    else if (mac) os = 'macOS ' + mac[1].replaceAll('_', '.');
    else if (/Linux/i.test(ua)) os = 'Linux';
    else if (platformVersion) os = platform + ' ' + platformVersion;
    const browser = /Edg\//.test(ua) ? 'Edge'
        : /OPR\//.test(ua) ? 'Opera'
        : /Firefox\//.test(ua) ? 'Firefox'
        : /Chrome\//.test(ua) ? 'Chrome'
        : /Safari\//.test(ua) ? 'Safari' : 'مرورگر';
    return (model || platform || 'دستگاه نامشخص') + ' / ' + os + ' · ' + browser;
}
function tcProblemReportNetwork() {
    if (navigator.onLine === false) return 'قطع';
    const type = navigator.connection?.type || '';
    if (type === 'wifi') return 'Wi-Fi';
    if (type === 'cellular') return 'داده موبایل';
    if (type === 'ethernet') return 'اترنت';
    const effective = navigator.connection?.effectiveType || '';
    return effective ? 'نامشخص (' + effective.toUpperCase() + ')' : 'نامشخص';
}
async function tcCopyProblemReport(text) {
    const masked = tcMaskProblemReport(text);
    try {
        await navigator.clipboard.writeText(masked);
        return true;
    } catch {
        const area = document.createElement('textarea');
        area.value = masked;
        area.setAttribute('readonly', '');
        area.style.position = 'fixed';
        area.style.opacity = '0';
        document.body.appendChild(area);
        area.select();
        let ok = false;
        try { ok = document.execCommand('copy'); } catch {}
        area.remove();
        return ok;
    }
}
async function tcShareProblemReport(text) {
    const masked = tcMaskProblemReport(text);
    if (navigator.share) {
        try {
            await navigator.share({ title: 'TipsTopNetwork — گزارش مشکل', text: masked });
            return 'shared';
        } catch (error) {
            if (error?.name === 'AbortError') return 'cancelled';
        }
    }
    return await tcCopyProblemReport(masked) ? 'copied' : 'failed';
}
/* TC_REPORT_PROBLEM_END */

// --- TipCloud one-tap problem report (idea 1) ---
let tcCurrentProblemReport = '';
function tcProblemReportLang() {
    try {
        const prefs = JSON.parse(localStorage.getItem('ttn-panel-prefs') || '{}');
        if (prefs.lang === 'en' || prefs.lang === 'fa') return prefs.lang;
    } catch {}
    return document.documentElement.lang === 'en' ? 'en' : 'fa';
}
async function tcProblemReportAction() {
    tcLogState(tcProblemReportLang() === 'fa' ? 'در حال ساخت گزارش امن…' : 'Building safe report…');
    await tcRefreshLog();
    const versionText = document.querySelector('.panel-version')?.textContent || '';
    const version = versionText.match(/\d+\.\d+\.\d+/)?.[0] || 'نامشخص';
    tcCurrentProblemReport = tcBuildProblemReport({
        app: 'TipCloud Panel وب',
        version,
        device: await tcProblemReportDevice(),
        network: tcProblemReportNetwork(),
        status: navigator.onLine === false ? 'قطع' : 'پنل باز است؛ اتصال کانفیگ بررسی نشده',
        log: tcLogText()
    });
    const wrap = document.getElementById('tcReportPreviewWrap');
    const preview = document.getElementById('tcReportPreview');
    if (preview) preview.value = tcCurrentProblemReport;
    if (wrap) { wrap.hidden = false; wrap.scrollIntoView({ behavior: 'smooth', block: 'nearest' }); }
    document.getElementById('tcReportCopy')?.removeAttribute('disabled');
    document.getElementById('tcReportShare')?.removeAttribute('disabled');
    tcLogState(tcProblemReportLang() === 'fa' ? 'گزارش آماده است؛ رمز و توکن و لینک‌ها پوشیده‌اند.' : 'Report ready; secrets and links are masked.');
}
async function tcProblemReportCopy() {
    if (!tcCurrentProblemReport) return;
    const ok = await tcCopyProblemReport(tcCurrentProblemReport);
    tcLogState(ok
        ? (tcProblemReportLang() === 'fa' ? 'گزارش کپی شد ✓' : 'Report copied ✓')
        : (tcProblemReportLang() === 'fa' ? 'کپی خودکار نشد؛ متن گزارش را دستی انتخاب کن' : 'Copy failed — select the report text manually.'));
}
async function tcProblemReportShare() {
    if (!tcCurrentProblemReport) return;
    const result = await tcShareProblemReport(tcCurrentProblemReport);
    const fa = tcProblemReportLang() === 'fa';
    tcLogState(result === 'shared' ? (fa ? 'گزارش اشتراک‌گذاری شد ✓' : 'Report shared ✓')
        : result === 'copied' ? (fa ? 'اشتراک‌گذاری در این مرورگر نیست؛ گزارش کپی شد ✓' : 'Sharing is unavailable here; report copied ✓')
        : result === 'cancelled' ? (fa ? 'اشتراک‌گذاری لغو شد' : 'Sharing cancelled')
        : (fa ? 'اشتراک‌گذاری نشد؛ از کپی گزارش استفاده کن' : 'Sharing failed — use Copy report.'));
}
window.tcMaskProblemReport = tcMaskProblemReport;
window.tcBuildProblemReport = tcBuildProblemReport;

function tcLogState(msg) { const el = document.getElementById('tcLogState'); if (el) el.textContent = msg; }
window.tcClientLog = (level, msg) => {
    fetch('./panel/logs/client', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ level, msg: String(msg).slice(0, 300) }) }).catch(() => {});
};
function tcInitUpdate() {
    const state = document.getElementById('tcUpdateState');
    document.getElementById('tcCheckUpdate')?.addEventListener('click', async () => {
        if (state) state.textContent = 'Checking…';
        try {
            const res = await fetch('./panel/update-check');
            const data = await res.json();
            const body = data?.body ?? data;
            if (!data.success) throw new Error(data.message || 'check failed');
            const latest = document.getElementById('tcLatestVersion');
            if (latest) latest.textContent = 'v' + body.latest;
            if (state) state.textContent = body.updateAvailable ? 'Update available.' : 'Panel is up to date.';
        } catch (e) { if (state) state.textContent = 'Update check failed.'; }
    });
    document.getElementById('tcApplyUpdate')?.addEventListener('click', async () => {
        const tokenEl = document.getElementById('tcUpdateToken');
        const apiToken = tokenEl?.value?.trim() || '';
        if (!apiToken) { if (state) state.textContent = 'Paste your Cloudflare token first (one-time, not stored).'; return; }
        if (state) state.textContent = 'Updating… do not close this page.';
        try {
            const res = await fetch('./panel/update-panel', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ apiToken }) });
            const data = await res.json();
            if (tokenEl) { tokenEl.value = ''; maskSecretInput(tokenEl); }
            if (!data.success) throw new Error(data.message || 'update failed');
            if (state) state.textContent = 'Updated. Reloading…';
            setTimeout(() => location.reload(), 3000);
        } catch (e) {
            if (tokenEl) { tokenEl.value = ''; maskSecretInput(tokenEl); }
            if (state) state.textContent = 'Update failed — old panel is untouched. Check the live log.';
            tcRefreshLog();
        }
    });
}
document.addEventListener('DOMContentLoaded', tcInitSuperset);
