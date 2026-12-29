(() => {
    const message = document.getElementById("mcpCallbackMessage");
    const response = window.location.search;
    window.history.replaceState(null, "", window.location.pathname);
    if (window.opener && !window.opener.closed) {
        window.opener.postMessage({type: "cas-palantir-mcp-sign-in", search: response}, window.location.origin);
        window.close();
        if (message) {
            message.textContent = "You are signed in. Close this window to return to Palantir.";
        }
    } else if (message) {
        message.textContent = "Palantir is no longer open. Close this window and sign in again from the MCP Server page.";
    }
})();
