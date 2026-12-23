/* TipCloud login + first-run set-password: presentation hooks only.
   Persists ONLY theme/lang (ttn-panel-prefs). Passwords are masked by
   default, never stored or logged, and cleared on modal close. */
var prefs = { theme: 'dark', lang: 'fa' };
try {
    var saved = JSON.parse(localStorage.getItem('ttn-panel-prefs') || '{}');
    if (saved.theme === 'light' || saved.theme === 'dark') prefs.theme = saved.theme;
    if (saved.lang === 'en' || saved.lang === 'fa') prefs.lang = saved.lang;
} catch (e) { }
function savePrefs() {
    try { localStorage.setItem('ttn-panel-prefs', JSON.stringify(prefs)); } catch (e) { }
}
function applyPrefs() {
    document.documentElement.dataset.theme = prefs.theme;
    document.documentElement.classList.toggle('dark', prefs.theme === 'dark');
    document.documentElement.lang = prefs.lang;
    document.documentElement.dir = prefs.lang === 'fa' ? 'rtl' : 'ltr';
    document.querySelectorAll('[data-fa]').forEach(function (el) {
        el.textContent = el.dataset[prefs.lang];
    });
}
document.getElementById('themeToggle').addEventListener('click', function () {
    prefs.theme = prefs.theme === 'dark' ? 'light' : 'dark';
    savePrefs(); applyPrefs();
});
document.getElementById('langToggle').addEventListener('click', function () {
    prefs.lang = prefs.lang === 'fa' ? 'en' : 'fa';
    savePrefs(); applyPrefs();
});
applyPrefs();

const TTN_EYE = "<path d=\"M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/>";
const TTN_EYE_OFF = "<path d=\"M4 4l16 16\"/><path d=\"M10.6 6.1A9.8 9.8 0 0 1 12 6c6 0 9.5 6 9.5 6a17 17 0 0 1-3 3.7M6.6 7.3A16.4 16.4 0 0 0 2.5 12S6 18 12 18c1.5 0 2.9-.4 4.1-1\"/><path d=\"M9.9 9.9a3 3 0 0 0 4.2 4.2\"/>";
function loginFeedback(text, ok) {
    const box = document.getElementById('passwordError');
    box.textContent = text || '';
    box.hidden = !text;
    box.classList.toggle('is-error', Boolean(text) && !ok);
}
document.getElementById('loginForm').addEventListener('submit', async (event) => {
    event.preventDefault();
    const username = document.getElementById('username').value.trim().toLowerCase();
    const password = document.getElementById('password').value;

    try {
        const response = await fetch('./login/authenticate', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                username,
                password
            })
        });

        const { success, status, message } = await response.json();
        if (!success) {
            loginFeedback(prefs.lang === 'fa' ? '⚠️ اطلاعات ورود اشتباه است.' : '⚠️ Wrong Credentials.', false);
            throw new Error(`Login failed with status ${status}: ${message}`);
        }

        window.location.href = './panel';
    } catch (error) {
        console.error('Login error:', error.message || error);
    }
});

/* v1.1.1: masked by default; eye reveals only on tap and re-masks on
   page show (bfcache/autofill can never leave it plain). */
function maskLoginPassword() {
    const passwordInput = document.getElementById('password');
    const icon = document.getElementById('togglePasswordIcon');
    passwordInput.type = 'password';
    icon.innerHTML = TTN_EYE_OFF;
    icon.dataset.icon = 'visibility_off';
}
maskLoginPassword();
window.addEventListener('pageshow', maskLoginPassword);
document.getElementById('togglePassword').addEventListener('click', function () {
    const passwordInput = document.getElementById('password');
    const icon = document.getElementById('togglePasswordIcon');
    const show = passwordInput.type === 'password';
    passwordInput.type = show ? 'text' : 'password';
    icon.innerHTML = show ? TTN_EYE : TTN_EYE_OFF;
    icon.dataset.icon = show ? 'visibility' : 'visibility_off';
});

/* First-run set-password modal (existing ./panel/reset-password endpoint,
   same validation and retry as the panel modal). */
const firstRunModal = document.getElementById('firstRunModal');
function modalFeedback(text, ok) {
    const box = document.getElementById('modalFeedback');
    document.getElementById('modalFeedbackText').textContent = text || '';
    box.hidden = !text;
    box.classList.toggle('is-error', Boolean(text) && !ok);
}
function clearModalPasswords() {
    ['newPassInput', 'confirmPassInput'].forEach(function (id) {
        const input = document.getElementById(id);
        input.value = '';
        input.type = 'password';
    });
}
function closeFirstRun() {
    clearModalPasswords();
    modalFeedback('', false);
    firstRunModal.hidden = true;
}
document.getElementById('openFirstRunBtn').addEventListener('click', function () {
    clearModalPasswords();
    modalFeedback('', false);
    document.getElementById('savePassBtn').disabled = false;
    const email = document.getElementById('username').value.trim();
    if (email) document.getElementById('firstRunEmail').value = email;
    firstRunModal.hidden = false;
    document.getElementById('firstRunEmail').focus();
});
document.getElementById('closeModalBtn').addEventListener('click', closeFirstRun);
document.getElementById('cancelModalBtn').addEventListener('click', closeFirstRun);
firstRunModal.addEventListener('click', function (event) {
    if (event.target === firstRunModal) closeFirstRun();
});
document.addEventListener('keydown', function (event) {
    if (event.key === 'Escape' && !firstRunModal.hidden) closeFirstRun();
});
document.getElementById('toggleNewPass').addEventListener('click', function () {
    const show = document.getElementById('newPassInput').type === 'password';
    document.getElementById('newPassInput').type = show ? 'text' : 'password';
    document.getElementById('confirmPassInput').type = show ? 'text' : 'password';
});
function modalText(fa, en) { return prefs.lang === 'fa' ? fa : en; }
document.getElementById('savePassBtn').addEventListener('click', async function () {
    const username = document.getElementById('firstRunEmail').value.trim().toLowerCase();
    const password = document.getElementById('newPassInput').value;
    const confirmPassword = document.getElementById('confirmPassInput').value;
    const saveBtn = document.getElementById('savePassBtn');

    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(username)) {
        modalFeedback(modalText('ایمیل معتبر وارد کنید.', 'Enter a valid email address.'), false);
        return;
    }
    if (password !== confirmPassword) {
        modalFeedback(modalText('رمزهای عبور مطابقت ندارند.', 'Passwords do not match.'), false);
        return;
    }
    if (!/^(?=.*[A-Z])(?=.*\d).{8,}$/.test(password)) {
        modalFeedback(modalText('رمز باید حداقل ۸ کاراکتر و دارای یک حرف بزرگ و یک عدد باشد.',
            'Password must be at least 8 characters and contain a capital letter and a number.'), false);
        return;
    }

    saveBtn.disabled = true;
    modalFeedback(modalText('در حال ذخیره…', 'Saving…'), true);
    try {
        let response, success, message, body;
        for (let attempt = 0; attempt < 2; attempt++) {
            try {
                response = await fetch('./panel/reset-password', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    credentials: 'same-origin',
                    body: JSON.stringify({ username, password })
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
            modalFeedback((message || modalText('ذخیره نشد؛ دوباره تلاش کنید.', 'Could not save. Please try again.')) + code, false);
            saveBtn.disabled = false;
            return;
        }
        modalFeedback(message || modalText('رمز عبور ذخیره شد؛ حالا وارد شوید.', 'Password saved. Please log in.'), true);
        clearModalPasswords();
        document.getElementById('username').value = username;
        setTimeout(function () {
            closeFirstRun();
            document.getElementById('password').focus();
        }, 900);
    } catch (error) {
        modalFeedback(modalText('ذخیره نشد؛ دوباره تلاش کنید.', 'Could not save. Please try again.'), false);
        saveBtn.disabled = false;
    }
});
