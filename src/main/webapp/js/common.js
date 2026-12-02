"use strict";

const UpNext = (() => {
  let csrfToken = "";
  const contextPath = location.pathname.slice(0, location.pathname.lastIndexOf("/"));

  async function session() {
    const response = await fetch("api/me", { credentials: "same-origin" });
    const data = await response.json();
    csrfToken = data.csrfToken || "";
    if (response.status === 401) return null;
    if (!response.ok) throw new Error(data.message || "Unable to verify your session.");
    return data;
  }

  async function api(path, method = "GET", data) {
    const headers = { Accept: "application/json" };
    if (method !== "GET") headers["X-CSRF-Token"] = csrfToken;
    if (data !== undefined) headers["Content-Type"] = "application/json";
    const response = await fetch(path, {
      method, headers, credentials: "same-origin",
      body: data === undefined ? undefined : JSON.stringify(data)
    });
    if (response.status === 204) return null;
    const payload = await response.json().catch(() => ({}));
    if (!response.ok) {
      const error = new Error(payload.message || "The request could not be completed.");
      error.code = payload.error;
      error.status = response.status;
      throw error;
    }
    if (payload.csrfToken) csrfToken = payload.csrfToken;
    return payload;
  }

  function message(element, error) {
    element.textContent = error?.message || error || "";
    element.hidden = !element.textContent;
  }

  function roomLink(code) { return "room.html?code=" + encodeURIComponent(code); }
  function summaryLink(id) { return "summary.html?roomId=" + encodeURIComponent(id); }

  function loginLink(code) {
    return code ? "login.html?code=" + encodeURIComponent(code) : "login.html";
  }

  function safeRedirect(value) {
    if (!value) return "";
    let url;
    try { url = new URL(value, location.href); }
    catch (_) { return ""; }
    const allowed = ["/menu.html", "/room.html", "/summary.html"];
    return url.origin === location.origin && allowed.some(page => url.pathname === contextPath + page)
      ? url.pathname + url.search : "";
  }

  function bindLogout(button, errors) {
    button.addEventListener("click", async () => {
      button.disabled = true;
      try {
        await api("api/logout", "POST");
        location.assign("login.html");
      } catch (error) {
        message(errors, error);
        button.disabled = false;
      }
    });
  }

  return { api, session, message, csrf: () => csrfToken, contextPath, roomLink,
    summaryLink, loginLink, safeRedirect, bindLogout };
})();
