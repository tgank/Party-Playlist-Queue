
let csrfToken = null;
let currentSession = null;

class ApiError extends Error {

    constructor(status, code, message, data) {
        super(message);

        this.name = "ApiError";
        this.status = status;
        this.code = code;
        this.data = data;
    }
}

async function apiRequest(path, options = {}) {

    // 1. Determine the HTTP method and URL
    const method = (options.method || "GET").toUpperCase();
    const url = "api/" + path;

    // 2. Prepare request headers
    const headers = {
        "Accept": "application/json"
    };

    if (options.body !== undefined) {
        headers["Content-Type"] = "application/json";
    }

    // 3. Include CSRF token for state-changing requests
    if (["POST", "PUT", "PATCH", "DELETE"].includes(method)) {

        if (!csrfToken) {
            throw new Error("Missing CSRF token.");
        }

        headers["X-CSRF-Token"] = csrfToken;
    }

    // 4. Construct fetch options
    const requestOptions = {
        method,
        headers,
        credentials: "same-origin",
        cache: "no-store"
    };

    // 5. Convert request body to JSON
    if (options.body !== undefined) {
        requestOptions.body = JSON.stringify(options.body);
    }

    // 6. Send HTTP request
    const response = await fetch(url, requestOptions);

    // 7. Read and parse response body
    const text = await response.text();
    let data = null;

    if (text !== "") {
        try {
            data = JSON.parse(text);
        } catch (error) {
            if (response.ok) {
                throw new Error("Server returned invalid JSON.");
            }
        }
    }

    // 8. Handle unsuccessful HTTP responses
    if (!response.ok) {
        throw new ApiError(
            response.status,
            data?.error || "HTTP_ERROR",
            data?.message || `Request failed (${response.status})`,
            data
        );
    }

    // 9. Update session state after successful authentication
    if (
        method === "POST" &&
        ["login", "register", "guest"].includes(path)
    ) {
        currentSession = {
            ...data,
            displayName: data.displayName ?? data.username
        };

        setCsrfToken(data.csrfToken);
    }

    // 10. Return HTTP status and response data
    return {
        status: response.status,
        data
    };
}


function showMessage(element, message, type = "info") {
    element.classList.remove(
        "error-message",
        "success-message",
        "warning-message",
        "info-message"
    );

    element.classList.add(`${type}-message`);
    element.textContent = message;
    element.hidden = false;
}


function clearMessage(element) {
    element.textContent = "";
    element.hidden = true;
}


function formatDuration(ms) {
    const totalSeconds = Math.max(
        0, Math.round((ms || 0) / 1000)
    );

    const minutes = Math.floor(totalSeconds / 60);
    const seconds = totalSeconds % 60;

    return `${minutes}:${String(seconds).padStart(2, "0")}`;
}


// Synchronize the current token with browser session storage
function setCsrfToken(token) {
    csrfToken = token ?? null;

    if (csrfToken) {
        sessionStorage.setItem("csrfToken", csrfToken);
    } else {
        sessionStorage.removeItem("csrfToken");
    }
}


function getCsrfToken() {
    return csrfToken;
}


function getSession() {
    return currentSession;
}


// Retrieve the current session and CSRF token from the server
async function refreshSession() {
    try {
        const result = await apiRequest("me");

        currentSession = result.data;
        setCsrfToken(result.data?.csrfToken);

    } catch (error) {
        currentSession = null;
        setCsrfToken(null);

        if (
            error instanceof ApiError &&
            error.status === 401
        ) {
            // Anonymous visitors receive a CSRF token
            // for login, registration and guest creation.
            setCsrfToken(error.data?.csrfToken);

        } else {
            throw error;
        }
    }

    return currentSession;
}


// Check whether the current participant is a guest
function isGuest() {
    return currentSession?.accountType === "GUEST";
}


// Check whether the current participant is a registered user
function isAuthenticated() {
    return currentSession?.accountType === "USER";
}


// Invalidate the current session and clear local session data
async function logout() {
    await apiRequest("logout", {
        method: "POST"
    });

    currentSession = null;
    setCsrfToken(null);
}


window.UpNext = {
    apiRequest,
    ApiError,
    showMessage,
    clearMessage,
    formatDuration,
    getCsrfToken,
    getSession,
    refreshSession,
    isGuest,
    isAuthenticated,
    logout
};
