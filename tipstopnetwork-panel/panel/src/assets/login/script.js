const TTN_EYE = "<path d=\"M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/>";
const TTN_EYE_OFF = "<path d=\"M4 4l16 16\"/><path d=\"M10.6 6.1A9.8 9.8 0 0 1 12 6c6 0 9.5 6 9.5 6a17 17 0 0 1-3 3.7M6.6 7.3A16.4 16.4 0 0 0 2.5 12S6 18 12 18c1.5 0 2.9-.4 4.1-1\"/><path d=\"M9.9 9.9a3 3 0 0 0 4.2 4.2\"/>";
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
            const passwordError = document.getElementById('passwordError');
            passwordError.textContent = '⚠️ Wrong Credentials.';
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
    const toggle = document.getElementById('togglePassword');
    passwordInput.type = 'password';
    toggle.innerHTML = TTN_EYE_OFF;
    toggle.dataset.icon = 'visibility_off';
}
maskLoginPassword();
window.addEventListener('pageshow', maskLoginPassword);
document.getElementById('togglePassword').addEventListener('click', function () {
    const passwordInput = document.getElementById('password');
    const show = passwordInput.type === 'password';
    passwordInput.type = show ? 'text' : 'password';
    this.innerHTML = show ? TTN_EYE : TTN_EYE_OFF;
    this.dataset.icon = show ? 'visibility' : 'visibility_off';
});