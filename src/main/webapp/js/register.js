document.addEventListener("DOMContentLoaded", async () => {
    const params = new URLSearchParams(window.location.search);
    const presetCode = params.get("code") || "";
    const redirectTarget = params.get("redirect") || "";

    const form = document.getElementById("register-form");
    const errorBanner = document.getElementById("register-error");
    const backLink = document.getElementById("back-to-login");

    if (backLink && (presetCode || redirectTarget)) {
        backLink.href = `login.html?${params.toString()}`;
    }

    async function ensureCsrfToken() {
        let token = sessionStorage.getItem("csrfToken");
        if (token) return token;
        const meResp = await fetch("api/me");
        const meData = await meResp.json().catch(() => ({}));
        if (meData.csrfToken) {
            sessionStorage.setItem("csrfToken", meData.csrfToken);
            return meData.csrfToken;
        }
        return "";
    }

    await ensureCsrfToken().catch(() => {});

    function showError(msg) {
        errorBanner.textContent = msg;
        errorBanner.hidden = false;
    }

    function clearError() {
        errorBanner.textContent = "";
        errorBanner.hidden = true;
    }

    form.addEventListener("submit", async (e) => {
        e.preventDefault();
        clearError();

        const username = document.getElementById("reg-username").value.trim();
        const password = document.getElementById("reg-password").value;
        const confirmPassword = document.getElementById("reg-confirm-password").value;

        if (!username || !password || !confirmPassword) {
            showError("All fields are required.");
            return;
        }

        if (password !== confirmPassword) {
            showError("Passwords do not match.");
            return;
        }

        try {
            const csrfToken = await ensureCsrfToken();
            const resp = await fetch("api/register", {
                method: "POST",
                headers: {
                    "Content-Type": "application/json",
                    "X-CSRF-Token": csrfToken
                },
                body: JSON.stringify({ username, password })
            });
            const data = await resp.json().catch(() => ({}));

            if (!resp.ok) {
                showError(data.message || "Registration failed.");
                return;
            }

            if (data.csrfToken) {
                sessionStorage.setItem("csrfToken", data.csrfToken);
            }

            if (presetCode) {
                const joinResp = await fetch("api/rooms/join", {
                    method: "POST",
                    headers: {
                        "Content-Type": "application/json",
                        "X-CSRF-Token": data.csrfToken || csrfToken
                    },
                    body: JSON.stringify({ joinCode: presetCode })
                });
                if (joinResp.ok) {
                    window.location.href = `room.html?code=${encodeURIComponent(presetCode)}`;
                    return;
                }
            }

            if (redirectTarget) {
                window.location.href = redirectTarget;
                return;
            }

            window.location.href = "menu.html";
        } catch (err) {
            showError("Unable to reach the server. Please try again.");
        }
    });
});
