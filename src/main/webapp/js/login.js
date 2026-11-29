document.addEventListener("DOMContentLoaded", async () => {
    const params = new URLSearchParams(window.location.search);
    const presetCode = params.get("code") || "";
    const redirectTarget = params.get("redirect") || "";

    const errorBanner = document.getElementById("auth-error");
    const loginForm = document.getElementById("login-form");
    const guestForm = document.getElementById("guest-form");
    const guestCodeInput = document.getElementById("guest-room-code");
    const registerLink = document.getElementById("register-link");

    if (presetCode && guestCodeInput) {
        guestCodeInput.value = presetCode;
    }

    if (registerLink && (presetCode || redirectTarget)) {
        const regParams = new URLSearchParams();
        if (presetCode) regParams.set("code", presetCode);
        if (redirectTarget) regParams.set("redirect", redirectTarget);
        registerLink.href = `register.html?${regParams.toString()}`;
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

    // Bootstrap CSRF token on page load
    await ensureCsrfToken().catch(() => {});

    function showError(msg) {
        errorBanner.textContent = msg;
        errorBanner.hidden = false;
    }

    function clearError() {
        errorBanner.textContent = "";
        errorBanner.hidden = true;
    }

    async function handlePostAuthNavigation(roomCode) {
        if (roomCode) {
            const csrfToken = await ensureCsrfToken();
            const joinResp = await fetch("api/rooms/join", {
                method: "POST",
                headers: {
                    "Content-Type": "application/json",
                    "X-CSRF-Token": csrfToken
                },
                body: JSON.stringify({ joinCode: roomCode })
            });
            const joinData = await joinResp.json().catch(() => ({}));
            if (!joinResp.ok) {
                showError(joinData.message || "This room does not exist or has ended.");
                return;
            }
            window.location.href = `room.html?code=${encodeURIComponent(roomCode)}`;
            return;
        }

        if (redirectTarget) {
            window.location.href = redirectTarget;
            return;
        }

        window.location.href = "menu.html";
    }

    loginForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        clearError();

        const username = document.getElementById("login-username").value.trim();
        const password = document.getElementById("login-password").value;

        if (!username || !password) {
            showError("Please enter both a username and password.");
            return;
        }

        try {
            const csrfToken = await ensureCsrfToken();
            const resp = await fetch("api/login", {
                method: "POST",
                headers: {
                    "Content-Type": "application/json",
                    "X-CSRF-Token": csrfToken
                },
                body: JSON.stringify({ username, password })
            });
            const data = await resp.json().catch(() => ({}));

            if (!resp.ok) {
                showError(data.message || "Invalid username or password.");
                return;
            }

            if (data.csrfToken) {
                sessionStorage.setItem("csrfToken", data.csrfToken);
            }
            await handlePostAuthNavigation(presetCode);
        } catch (err) {
            showError("Unable to reach the server. Please try again.");
        }
    });

    guestForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        clearError();

        const displayName = document.getElementById("guest-display-name").value.trim();
        const roomCode = guestCodeInput.value.trim();

        if (!displayName) {
            showError("Please enter a display name to continue as a guest.");
            return;
        }

        try {
            const csrfToken = await ensureCsrfToken();
            const resp = await fetch("api/guest", {
                method: "POST",
                headers: {
                    "Content-Type": "application/json",
                    "X-CSRF-Token": csrfToken
                },
                body: JSON.stringify({ displayName })
            });
            const data = await resp.json().catch(() => ({}));

            if (!resp.ok) {
                showError(data.message || "Unable to start guest session.");
                return;
            }

            if (data.csrfToken) {
                sessionStorage.setItem("csrfToken", data.csrfToken);
            }
            await handlePostAuthNavigation(roomCode);
        } catch (err) {
            showError("Unable to reach the server. Please try again.");
        }
    });
});
