async function initializeThrottlesOperations() {
    const throttlesTable = palantirDataTable($("#throttlesTable"), {
        columnDefs: [
            {width: "15%", targets: 0},
            {width: "10%", targets: [1, 2, 8]},
            {className: "text-end", targets: [3, 4]}
        ]
    });

    function removeThrottledAttempt(context) {
        const key = context.rowData.key;
        PalantirDialogs.confirm({
            title: "Are you sure you want to delete this entry?",
            text: "Once deleted, you may not be able to recover this entry."
        })
            .then((result) => {
                if (result.isConfirmed) {
                    $.ajax({
                        url: `${CasActuatorEndpoints.throttles()}?key=${encodeURIComponent(key)}`,
                        type: "DELETE",
                        contentType: "application/x-www-form-urlencoded",
                        success: (response, status, xhr) => removePalantirRows(context.row),
                        error: (xhr, status, error) => {
                            console.error("Error fetching data:", error);
                            displayBanner(xhr);
                        }
                    });
                }
            });
    }

    initializeDataTableContextMenu({
        table: throttlesTable,
        selector: "#throttlesTable tbody tr",
        items: {
            remove: {name: "Remove Throttled Attempt", write: "throttles", icon: contextMenuIcon("mdi-delete")},
            unlock: {
                name: "Unlock This User",
                write: "throttles",
                icon: contextMenuIcon("mdi-lock-open-variant"),
                visible: context => Boolean(context.rowData?.username)
            }
        },
        callback: (key, context) => {
            if (key === "remove") {
                removeThrottledAttempt(context);
            } else if (key === "unlock") {
                unlockThrottledUser(context.rowData.username);
            }
        }
    });

    let throttlesUsername = "";

    function throttledValue(value) {
        return `${palantirCode(value ?? "")}`;
    }

    /**
     * Show the tenant column only while a listed attempt was made in a tenant, so that deployments without tenants
     * see no empty column.
     *
     * @param records the listed records
     */
    function showThrottlesTenantColumn(records) {
        const column = throttlesTable.column(10);
        const visible = records.some(record => Boolean(record.tenant));
        if (column.visible() !== visible) {
            column.visible(visible);
        }
    }

    function showThrottlesUsername(count) {
        $("#showAllThrottlesButton").prop("hidden", throttlesUsername === "");
        $("#unlockThrottledUserButton").prop("hidden", throttlesUsername === "" || count === 0);
        $("#throttlesUsernameHint").text(throttlesUsername === ""
            ? "Every throttled attempt is shown; enter a username to see only that username's attempts, matched regardless of case, accents and spacing."
            : `${count} throttled attempt${count === 1 ? "" : "s"} for ${throttlesUsername}. Clear and Release still apply to every attempt.`);
    }

    let throttlesLookup = 0;

    let readThrottledAttempts = () => null;

    /**
     * Unlock a user after the operator confirms it: every throttled attempt of the username is removed, so the user can
     * sign in again at once, and the attempts are read again. When CAS removed nothing, such as when the attempts expired
     * after they were shown, the operator is told that there was nothing to unlock.
     *
     * @param username the username to unlock
     */
    function unlockThrottledUser(username) {
        if (!username) {
            return;
        }
        PalantirDialogs.confirm({
            title: `Unlock ${username}?`,
            text: `Every throttled attempt of ${username} is removed, so ${username} can sign in again at once.`
        }).then(result => {
            if (!result.isConfirmed) {
                return;
            }
            $.ajax({
                url: `${CasActuatorEndpoints.throttles()}?username=${encodeURIComponent(username)}`,
                type: "DELETE"
            }).done(response => {
                const removed = Number(response?.removed ?? 0);
                if (removed === 0) {
                    PalantirDialogs.info("Nothing to Unlock", `${username} has no throttled attempts, so nothing was removed.`);
                } else {
                    notyf.success(`Unlocked ${username}: ${removed} throttled attempt${removed === 1 ? "" : "s"} removed.`);
                }
                readThrottledAttempts();
            }).fail(xhr => displayBanner(xhr));
        });
    }

    function fetchThrottledAttempts() {
        const lookup = ++throttlesLookup;
        const url = throttlesUsername === ""
            ? CasActuatorEndpoints.throttles()
            : `${CasActuatorEndpoints.throttles()}?username=${encodeURIComponent(throttlesUsername)}`;
        return $.get(url, response => {
            if (lookup !== throttlesLookup) {
                return;
            }
            replacePalantirTableRows(throttlesTable, response.map(record => ({
                0: throttledValue(record.key),
                1: PalantirEntityLinks.user(record.username, throttledValue(record.username)),
                2: throttledValue(record.clientIpAddress),
                3: String(record.failures ?? 0),
                4: String(record.locks ?? 0),
                5: throttledValue(record.firstFailure),
                6: throttledValue(record.value),
                7: throttledValue(record.expiration),
                8: throttledValue(record.endpoint),
                9: throttledValue(record.node),
                10: throttledValue(record.tenant),
                key: record.key,
                username: record.username ?? ""
            })));
            showThrottlesTenantColumn(response);
            showThrottlesUsername(response.length);
        }).fail((xhr, status, error) => {
            if (lookup !== throttlesLookup) {
                return;
            }
            console.error("Error fetching data:", error);
            displayBanner(xhr);
        });
    }

    if (CasActuatorEndpoints.throttles()) {
        readThrottledAttempts = PalantirPolling.every("throttled attempts", fetchThrottledAttempts,
            {tab: Tabs.THROTTLES, status: `#attribute-tab-${Tabs.THROTTLES.index}`});
        readThrottledAttempts();
        $("#unlockThrottledUserButton").off("click").on("click", () => unlockThrottledUser(throttlesUsername));

        $("#fmThrottlesUsername").off("submit").on("submit", event => {
            event.preventDefault();
            throttlesUsername = String($("#throttlesUsername").val() ?? "").trim();
            readThrottledAttempts();
        });
        $("#showAllThrottlesButton").off("click").on("click", () => {
            $("#throttlesUsername").val("").trigger("input");
            throttlesUsername = "";
            readThrottledAttempts();
            $("#throttlesUsername").trigger("focus");
        });

        $("button[name=releaseThrottlesButton]").off().on("click", () =>
            PalantirDialogs.confirm({
                title: "Are you sure you want to release throttled entries?",
                text: "Released entries, when eligible, will be removed from the authentication throttling store."
            })
                .then((result) => {
                    if (result.isConfirmed) {
                        $.ajax({
                            url: `${CasActuatorEndpoints.throttles()}`,
                            type: "DELETE",
                            data: {
                                clear: false
                            },
                            success: (response, textStatus, jqXHR) => readThrottledAttempts(),
                            error: (jqXHR, textStatus, errorThrown) => displayBanner(jqXHR)
                        });
                    }
                }));

        $("button[name=clearThrottlesButton]").off().on("click", () =>
            PalantirDialogs.confirm({
                title: "Are you sure you want to clear throttled entries?",
                text: "All entries will be removed from the authentication throttling store."
            })
                .then((result) => {
                    if (result.isConfirmed) {
                        $.ajax({
                            url: `${CasActuatorEndpoints.throttles()}`,
                            type: "DELETE",
                            data: {
                                clear: true
                            },
                            success: (response, textStatus, jqXHR) => readThrottledAttempts(),
                            error: (jqXHR, textStatus, errorThrown) => displayBanner(jqXHR)
                        });
                    }
                }));
    }
}
