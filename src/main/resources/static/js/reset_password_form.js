document.addEventListener('DOMContentLoaded', function () {
    const formContainer = document.getElementById('form-container');
    const successContainer = document.getElementById('success-container');
    const invalidContainer = document.getElementById('invalid-container');
    const resetForm = document.getElementById('reset-form');
    const errorMessage = document.getElementById('error-message');
    const passwordInput = document.getElementById('password');
    const confirmInput = document.getElementById('password-confirm');

    // Read token from URL query parameter
    const urlParams = new URLSearchParams(window.location.search);
    const token = urlParams.get('token');

    if (!token) {
        // No token in URL — show invalid state
        formContainer.classList.add('hidden');
        invalidContainer.classList.remove('hidden');
        return;
    }

    // Password requirement elements
    const reqLength = document.getElementById('req-length');
    const reqUpper = document.getElementById('req-upper');
    const reqLower = document.getElementById('req-lower');
    const reqDigit = document.getElementById('req-digit');
    const reqSpecial = document.getElementById('req-special');

    // Live password validation
    passwordInput.addEventListener('input', function () {
        const pw = passwordInput.value;
        reqLength.classList.toggle('valid', pw.length >= 8);
        reqUpper.classList.toggle('valid', /[A-Z]/.test(pw));
        reqLower.classList.toggle('valid', /[a-z]/.test(pw));
        reqDigit.classList.toggle('valid', /\d/.test(pw));
        reqSpecial.classList.toggle('valid', /[^A-Za-z0-9]/.test(pw));
    });

    resetForm.addEventListener('submit', async function (e) {
        e.preventDefault();
        errorMessage.classList.add('hidden');

        const password = passwordInput.value;
        const confirm = confirmInput.value;

        // Client-side validation
        if (password !== confirm) {
            errorMessage.textContent = window.__schneaggchatI18n?.resetform_err_mismatch
                || 'Die Passwörter stimmen nicht überein.';
            errorMessage.classList.remove('hidden');
            return;
        }

        const passwordRegex = /^(?=.*[a-z])(?=.*[A-Z])(?=.*\d)(?=.*[^A-Za-z0-9]).{8,}$/;
        if (!passwordRegex.test(password)) {
            errorMessage.textContent = window.__schneaggchatI18n?.resetform_err_requirements
                || 'Das Passwort erfüllt nicht alle Anforderungen.';
            errorMessage.classList.remove('hidden');
            return;
        }

        try {
            const response = await fetch('/auth/confirm_reset_password', {
                method: 'POST',
                headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
                body: 'token=' + encodeURIComponent(token) + '&newPassword=' + encodeURIComponent(password)
            });

            if (!response.ok) {
                throw new Error('Server responded with ' + response.status);
            }

            const result = await response.text();
            if (result === 'true') {
                formContainer.classList.add('hidden');
                successContainer.classList.remove('hidden');
            } else {
                errorMessage.textContent = window.__schneaggchatI18n?.resetform_err_invalid_token
                    || 'Der Link ist ungültig oder abgelaufen. Bitte fordere einen neuen Link an.';
                errorMessage.classList.remove('hidden');
            }
        } catch (error) {
            console.error('Error:', error);
            errorMessage.textContent = window.__schneaggchatI18n?.common_error_generic
                || 'Ein Fehler ist aufgetreten. Bitte versuche es später erneut.';
            errorMessage.classList.remove('hidden');
        }
    });
});
