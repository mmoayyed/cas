/*
 * Clears what CAS keeps in the browser for a login: local storage, session storage and the cookies that carry browser
 * storage when web storage is unavailable (CasBrowserStorage_*, set by cas.js under the CAS context path). The logout
 * view and the stale-request page load this script on their own, so it relies on no other script, a theme that
 * replaces cas.js included, and it declares a single global name.
 */
function clearCasBrowserStorage() {
    for (const type of ["localStorage", "sessionStorage"]) {
        try {
            window[type]?.clear();
        } catch (e) {
            console.error(`Unable to clear ${type}: ${e}`);
        }
    }
    try {
        const configuredPath = typeof casBrowserStorageCookiePath === "string" ? casBrowserStorageCookiePath : "/";
        const path = configuredPath.split(";")[0].replace(/\/+$/, "") || "/";
        const secure = window.location.protocol === "https:" ? "; Secure" : "";
        document.cookie.split(";")
            .map(entry => entry.split("=")[0].trim())
            .filter(name => name.startsWith("CasBrowserStorage_"))
            .forEach(name => {
                document.cookie = `${name}=; Path=${path}; SameSite=Lax${secure}; Max-Age=0`;
            });
    } catch (e) {
        console.error(`Unable to clear browser storage cookies: ${e}`);
    }
}
