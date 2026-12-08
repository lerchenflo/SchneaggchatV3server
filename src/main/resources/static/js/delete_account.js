// Check if form was previously submitted
document.addEventListener('DOMContentLoaded', function () {
    const formContainer = document.getElementById('form-container');
    const successContainer = document.getElementById('success-container');
    const deleteForm = document.getElementById('delete-form');
    const newRequestBtn = document.getElementById('new-request-btn');
    const emailInput = document.getElementById('email');

    // Create error message element
    const errorMessage = document.createElement('div');
    errorMessage.id = 'error-message';
    errorMessage.style.color = '#721c24';
    errorMessage.style.backgroundColor = '#f8d7da';
    errorMessage.style.borderColor = '#f5c6cb';
    errorMessage.style.padding = '10px';
    errorMessage.style.marginTop = '15px';
    errorMessage.style.marginBottom = '15px';
    errorMessage.style.borderRadius = '5px';
    errorMessage.style.textAlign = 'center';
    errorMessage.style.fontSize = '0.9rem';
    errorMessage.classList.add('hidden');

    // Insert error message before the submit button's container (the form)
    deleteForm.parentNode.insertBefore(errorMessage, deleteForm.nextSibling);

    // Check localStorage for submission status
    const wasSubmitted = localStorage.getItem('accountDeletionRequested');

    if (wasSubmitted === 'true') {
        // Show success message
        formContainer.classList.add('hidden');
        successContainer.classList.remove('hidden');

        // Clear the stored email if any, we want privacy
        localStorage.removeItem('deletionRequestEmail');
    } else {
        // Show form
        formContainer.classList.remove('hidden');
        successContainer.classList.add('hidden');

        // We do NOT load saved email anymore - start clean
    }

    // Handle form submission
    deleteForm.addEventListener('submit', async function (e) {
        e.preventDefault();

        const email = emailInput.value.trim();
        errorMessage.classList.add('hidden'); // Hide any previous errors

        if (email) {
            try {
                const response = await fetch('/auth/send_delete_email?email=' + encodeURIComponent(email), {
                    method: 'POST',
                    headers: {
                        'Content-Type': 'application/json'
                    },
                });

                if (response.status === 429) {
                    // Show small box if the server throws "Too many requests"
                    errorMessage.textContent = window.__schneaggchatI18n?.common_error_ratelimit
                        || 'Zu viele Anfragen. Bitte warte einen Moment, bevor du es erneut versuchst.';
                    errorMessage.classList.remove('hidden');
                    return;
                }

                if (!response.ok) {
                    // Generic error
                    throw new Error('Server responded with ' + response.status);
                }

                // Clear input field after successful sending
                emailInput.value = '';

                // Store submission status
                localStorage.setItem('accountDeletionRequested', 'true');
                // No need to store email anymore as we clear it
                localStorage.removeItem('deletionRequestEmail');

                // Show success message
                formContainer.classList.add('hidden');
                successContainer.classList.remove('hidden');

            } catch (error) {
                console.error('Error:', error);
                errorMessage.textContent = window.__schneaggchatI18n?.common_error_generic
                    || 'Ein Fehler ist aufgetreten. Bitte versuche es später erneut.';
                errorMessage.classList.remove('hidden');
            }
        }
    });

    // Handle new request button
    newRequestBtn.addEventListener('click', function () {
        // Clear submission status
        localStorage.removeItem('accountDeletionRequested');

        // Show form again
        formContainer.classList.remove('hidden');
        successContainer.classList.add('hidden');
        errorMessage.classList.add('hidden');

        // Ensure input is empty for new request
        emailInput.value = '';
    });
});
