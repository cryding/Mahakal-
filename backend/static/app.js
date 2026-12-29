(() => {
  "use strict";

  const STORAGE_KEYS = {
    access: "mhk_access_token",
    refresh: "mhk_refresh_token",
  };

  const state = {
    user: null,
    wallet: 0,
    tab: "overview",
    agents: [],
    users: [],
    games: [],
    entries: [],
    transactions: [],
    notifications: [],
    auditLogs: [],
    analytics: null,
    reconciliation: null,
    security: null,
    search: "",
    selectedGameId: null,
    selectedOption: null,
    refreshingPromise: null,
  };

  const $ = (id) => document.getElementById(id);

  function fmtNum(n) {
    const v = Number(n ?? 0);
    return Number.isFinite(v) ? v.toLocaleString("en-US") : "0";
  }

  function fmtTime(ms) {
    if (!ms) return "—";
    const d = new Date(Number(ms));
    return Number.isNaN(d.getTime()) ? "—" : d.toLocaleString("en-IN", { dateStyle: "medium", timeStyle: "short" });
  }

  function el(tag, attrs = {}, children = []) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
      if (v === null || v === undefined || v === false) continue;
      if (k === "className") node.className = v;
      else if (k === "textContent") node.textContent = v;
      else if (k.startsWith("on") && typeof v === "function") node.addEventListener(k.slice(2).toLowerCase(), v);
      else node.setAttribute(k, v === true ? "" : String(v));
    }
    for (const c of Array.isArray(children) ? children : [children]) {
      if (c === null || c === undefined || c === false) continue;
      node.appendChild(typeof c === "string" || typeof c === "number" ? document.createTextNode(String(c)) : c);
    }
    return node;
  }

  function toast(message, kind = "ok") {
    const region = $("toast-region");
    const t = el("div", { className: `toast ${kind}`, textContent: message });
    region.appendChild(t);
    setTimeout(() => t.remove(), 3600);
  }

  function getTokens() {
    return {
      access: sessionStorage.getItem(STORAGE_KEYS.access) || "",
      refresh: sessionStorage.getItem(STORAGE_KEYS.refresh) || "",
    };
  }

  function saveTokens(access, refresh) {
    if (access) sessionStorage.setItem(STORAGE_KEYS.access, access);
    if (refresh) sessionStorage.setItem(STORAGE_KEYS.refresh, refresh);
  }

  function clearTokens() {
    sessionStorage.removeItem(STORAGE_KEYS.access);
    sessionStorage.removeItem(STORAGE_KEYS.refresh);
  }

  function idemKey(prefix) {
    return `${prefix}_${Date.now()}_${Math.random().toString(36).slice(2, 10)}`;
  }

  async function tryRefresh() {
    if (state.refreshingPromise) return state.refreshingPromise;
    const { refresh } = getTokens();
    if (!refresh) return false;
    state.refreshingPromise = (async () => {
      try {
        const res = await fetch("/v1/auth/refresh", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ refreshToken: refresh }),
        });
        if (!res.ok) return false;
        const json = await res.json();
        if (json?.data?.accessToken) {
          saveTokens(json.data.accessToken, json.data.refreshToken || refresh);
          return true;
        }
        return false;
      } catch {
        return false;
      } finally {
        state.refreshingPromise = null;
      }
    })();
    return state.refreshingPromise;
  }

  async function api(path, options = {}, allowRetry = true) {
    const { access } = getTokens();
    const headers = { "Content-Type": "application/json", ...(options.headers || {}) };
    if (access && !options.skipAuth) headers.Authorization = `Bearer ${access}`;

    const res = await fetch(path, {
      method: options.method || "GET",
      headers,
      body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
    });

    if (res.status === 401 && allowRetry && !options.skipAuth && path !== "/v1/auth/refresh") {
      const ok = await tryRefresh();
      if (ok) return api(path, options, false);
      clearTokens();
      state.user = null;
      showAuthView("Your session expired. Please sign in again.");
      throw new Error("Session expired.");
    }

    let payload = {};
    try {
      payload = await res.json();
    } catch {
      payload = { message: `Unexpected server response (HTTP ${res.status})` };
    }
    if (!res.ok) {
      throw new Error(payload.message || `Request failed (HTTP ${res.status})`);
    }
    return payload;
  }

  function showAuthView(errorMsg = "") {
    $("auth-view").classList.remove("hidden");
    $("force-pw-view").classList.add("hidden");
    $("app-shell").classList.add("hidden");
    const err = $("auth-error");
    if (errorMsg) {
      err.textContent = errorMsg;
      err.classList.remove("hidden");
    } else {
      err.classList.add("hidden");
    }
  }

  function showForcePasswordView() {
    $("auth-view").classList.add("hidden");
    $("force-pw-view").classList.remove("hidden");
    $("app-shell").classList.add("hidden");
    $("force-pw-desc").textContent = `Welcome @${state.user.loginId}. Replace your temporary password before continuing.`;
    $("force-pw-error").classList.add("hidden");
  }

  function showAppShell() {
    $("auth-view").classList.add("hidden");
    $("force-pw-view").classList.add("hidden");
    $("app-shell").classList.remove("hidden");
    $("sidebar-role-label").textContent = `${state.user.role} PORTAL`;
    $("sidebar-user-name").textContent = state.user.fullName;
    $("sidebar-user-login").textContent = `@${state.user.loginId}`;
    $("topbar-balance").textContent = fmtNum(state.wallet);
    renderNav();
    renderTab();
  }

  function navItemsForRole(role) {
    if (role === "ADMIN") {
      return [
        ["overview", "Overview"],
        ["agents", "Agents"],
        ["users", "Users"],
        ["games", "Games"],
        ["analytics", "Analytics"],
        ["ledger", "Transactions"],
        ["reports", "Reconciliation & Security"],
        ["audit", "Audit Logs"],
        ["account", "Account"],
      ];
    }
    if (role === "AGENT") {
      return [
        ["overview", "Overview"],
        ["users", "My Users"],
        ["ledger", "Transactions"],
        ["account", "Account"],
      ];
    }
    return [
      ["overview", "Arena"],
      ["entries", "My Entries"],
      ["ledger", "Transactions"],
      ["account", "Account"],
    ];
  }

  function renderNav() {
    const nav = $("sidebar-nav");
    nav.innerHTML = "";
    const items = navItemsForRole(state.user.role);
    for (const [id, label] of items) {
      nav.appendChild(
        el("button", {
          type: "button",
          className: `nav-item${state.tab === id ? " active" : ""}`,
          textContent: label,
          onClick: () => {
            state.tab = id;
            state.search = "";
            $("sidebar").classList.remove("open");
            renderNav();
            renderTab();
          },
        })
      );
    }
  }

  async function syncAll() {
    if (!state.user) return;
    const role = state.user.role;
    const tasks = [
      api("/v1/wallets/me").then((r) => { state.wallet = r.data?.balance ?? 0; }),
      api("/v1/wallets/transactions").then((r) => { state.transactions = r.data || []; }),
      api("/v1/notifications").then((r) => { state.notifications = r.data || []; }),
    ];
    if (role === "ADMIN") {
      tasks.push(
        api("/v1/admin/agents").then((r) => { state.agents = r.data || []; }),
        api("/v1/admin/users").then((r) => { state.users = r.data || []; }),
        api("/v1/games").then((r) => { state.games = r.data || []; }),
        api("/v1/admin/audit-logs").then((r) => { state.auditLogs = r.data || []; }),
        api("/v1/admin/analytics").then((r) => { state.analytics = r.data || null; }),
        api("/v1/admin/reports/reconciliation").then((r) => { state.reconciliation = r.data || null; }),
        api("/v1/admin/security/dashboard").then((r) => { state.security = r.data || null; })
      );
    } else if (role === "AGENT") {
      tasks.push(api("/v1/agent/users").then((r) => { state.users = r.data || []; }));
    } else {
      tasks.push(
        api("/v1/games").then((r) => { state.games = r.data || []; }),
        api("/v1/games/my-entries").then((r) => { state.entries = r.data || []; })
      );
    }
    const results = await Promise.allSettled(tasks);
    const failed = results.filter((r) => r.status === "rejected");
    if (failed.length && state.user) {
      toast(failed[0].reason?.message || "Some data could not be synced.", "bad");
    }
    $("topbar-balance").textContent = fmtNum(state.wallet);
    const unread = state.notifications.filter((n) => n.status !== "READ").length;
    const badge = $("notif-badge");
    if (unread > 0) {
      badge.textContent = String(unread);
      badge.classList.remove("hidden");
    } else {
      badge.classList.add("hidden");
    }
  }

  function openModal({ title, bodyNodes, confirmText = "Confirm", confirmClass = "btn-primary", onConfirm = null }) {
    const dlg = $("app-dialog");
    $("modal-title").textContent = title;
    const err = $("modal-error");
    err.classList.add("hidden");
    const body = $("modal-body");
    body.innerHTML = "";
    for (const n of bodyNodes) body.appendChild(n);
    const footer = $("modal-footer");
    footer.innerHTML = "";
    footer.appendChild(el("button", { type: "button", className: "btn btn-ghost btn-sm", textContent: "Close", onClick: () => dlg.close() }));
    if (onConfirm) {
      const btn = el("button", { type: "submit", className: `btn ${confirmClass} btn-sm`, textContent: confirmText });
      footer.appendChild(btn);
      $("modal-form").onsubmit = async (e) => {
        e.preventDefault();
        btn.disabled = true;
        err.classList.add("hidden");
        try {
          await onConfirm();
          dlg.close();
        } catch (ex) {
          err.textContent = ex.message || "Operation failed.";
          err.classList.remove("hidden");
        } finally {
          btn.disabled = false;
        }
      };
    } else {
      $("modal-form").onsubmit = (e) => { e.preventDefault(); dlg.close(); };
    }
    dlg.showModal();
  }

  function statusPill(status) {
    const s = String(status || "").toUpperCase();
    const cls = ["ACTIVE", "OPEN", "SCHEDULED", "WON", "COMPLETED", "BALANCED_HEALTHY"].includes(s)
      ? "ok"
      : ["SUSPENDED", "DISABLED", "LOST", "CANCELLED", "VARIANCE_DETECTED", "CLOSED"].includes(s)
      ? "bad"
      : "warn";
    return el("span", { className: `status-pill ${cls}`, textContent: s });
  }

  function openNotificationsModal() {
    const list = state.notifications.length
      ? state.notifications.map((n) =>
          el("div", { className: "kpi-card" }, [
            el("div", { className: "game-card-head" }, [
              el("strong", { textContent: n.title || "Notification" }),
              statusPill(n.status),
            ]),
            el("div", { className: "game-meta", textContent: n.body || "" }),
            el("div", { className: "game-card-head", style: "margin-top:8px" }, [
              el("span", { className: "muted", style: "font-size:11px", textContent: fmtTime(n.created_at) }),
              n.status !== "READ"
                ? el("button", {
                    type: "button",
                    className: "btn btn-ghost btn-sm",
                    textContent: "Mark Read",
                    onClick: async () => {
                      await api("/v1/notifications/mark-read", { method: "POST", body: { notificationId: n.notification_id } });
                      await syncAll();
                      openNotificationsModal();
                    },
                  })
                : null,
            ]),
          ])
        )
      : [el("div", { className: "empty-state", textContent: "No notifications yet." })];
    openModal({ title: "Notifications", bodyNodes: list });
  }

  function openTransferModal(target, mode = "transfer") {
    const isDeduct = mode === "deduct";
    const amtInput = el("input", { type: "number", min: "1", step: "1", required: true, value: isDeduct ? "500" : "1000" });
    const reasonInput = el("input", { type: "text", required: true, value: isDeduct ? "Balance adjustment" : "Virtual coin allocation" });
    openModal({
      title: isDeduct ? `Deduct Coins — ${target.full_name}` : `Transfer Coins — ${target.full_name}`,
      confirmText: isDeduct ? "Confirm Deduction" : "Send Coins",
      confirmClass: isDeduct ? "btn-danger-outline" : "btn-primary",
      bodyNodes: [
        el("div", { className: "game-meta", textContent: `Account: @${target.login_id} • Current Balance: ${fmtNum(target.balance)} coins` }),
        el("label", { className: "field" }, [el("span", { textContent: "Amount (Virtual Coins)" }), amtInput]),
        el("label", { className: "field" }, [el("span", { textContent: "Reason / Ledger Note" }), reasonInput]),
      ],
      onConfirm: async () => {
        const amount = Number(amtInput.value);
        if (!Number.isInteger(amount) || amount <= 0) throw new Error("Enter a positive whole number of coins.");
        if (isDeduct) {
          await api("/v1/wallets/deduct", {
            method: "POST",
            headers: { "Idempotency-Key": idemKey("ded") },
            body: { targetAccountId: target.id, amount, reason: reasonInput.value.trim() },
          });
          toast(`Deducted ${fmtNum(amount)} coins from @${target.login_id}`);
        } else {
          await api("/v1/wallets/transfer", {
            method: "POST",
            headers: { "Idempotency-Key": idemKey("tx") },
            body: { destinationAccountId: target.id, amount, reason: reasonInput.value.trim() },
          });
          toast(`Transferred ${fmtNum(amount)} coins to @${target.login_id}`);
        }
        await syncAll();
        renderTab();
      },
    });
  }

  function openResetPasswordModal(target) {
    const endpoint = state.user.role === "ADMIN" ? "/v1/admin/accounts/reset-password" : "/v1/agent/users/reset-password";
    const pwInput = el("input", { type: "password", minlength: "8", required: true, placeholder: "Temporary password (min 8 chars)" });
    openModal({
      title: `Reset Password — @${target.login_id}`,
      confirmText: "Reset Password",
      bodyNodes: [
        el("div", { className: "game-meta", textContent: "Existing sessions will be revoked and the user must choose a new password on next sign-in." }),
        el("label", { className: "field" }, [el("span", { textContent: "Temporary Password" }), pwInput]),
      ],
      onConfirm: async () => {
        if (pwInput.value.length < 8) throw new Error("Password must be at least 8 characters.");
        await api(endpoint, { method: "POST", body: { accountId: target.id, newPassword: pwInput.value } });
        toast(`Password reset for @${target.login_id}`);
      },
    });
  }

  function openCreateAccountModal(roleToCreate) {
    const endpoint = roleToCreate === "AGENT" ? "/v1/admin/agents" : state.user.role === "ADMIN" ? "/v1/admin/users" : "/v1/agent/users";
    const loginInput = el("input", { type: "text", required: true, placeholder: "e.g. agent_north" });
    const nameInput = el("input", { type: "text", required: true, placeholder: "Full name" });
    const pwInput = el("input", { type: "password", minlength: "8", required: true, placeholder: "Minimum 8 characters" });
    const initInput = el("input", { type: "number", min: "0", step: "1", value: "0" });
    openModal({
      title: roleToCreate === "AGENT" ? "Appoint New Agent" : "Onboard New Player",
      confirmText: "Create Account",
      bodyNodes: [
        el("label", { className: "field" }, [el("span", { textContent: "Login ID" }), loginInput]),
        el("label", { className: "field" }, [el("span", { textContent: "Full Name" }), nameInput]),
        el("label", { className: "field" }, [el("span", { textContent: "Initial Password (min 8 chars)" }), pwInput]),
        el("label", { className: "field" }, [el("span", { textContent: "Optional Initial Coin Allocation" }), initInput]),
      ],
      onConfirm: async () => {
        const res = await api(endpoint, {
          method: "POST",
          body: { loginId: loginInput.value.trim(), fullName: nameInput.value.trim(), password: pwInput.value },
        });
        const newId = res.data?.agentId || res.data?.userId;
        const initCoins = Number(initInput.value || 0);
        if (newId && initCoins > 0) {
          await api("/v1/wallets/transfer", {
            method: "POST",
            headers: { "Idempotency-Key": idemKey("init") },
            body: { destinationAccountId: newId, amount: initCoins, reason: "Initial Allocation" },
          });
        }
        toast(`${roleToCreate === "AGENT" ? "Agent" : "Player"} @${loginInput.value.trim()} created`);
        await syncAll();
        renderTab();
      },
    });
  }

  function openGameModal(existing = null) {
    const titleInput = el("input", { type: "text", required: true, value: existing?.title || "" });
    const typeSelect = el("select", {}, [
      "COLOR_WHEEL", "MATKA_SINGLE", "LUCKY_DICE", "JODI_PAIR", "STANDARD",
    ].map((t) => el("option", { value: t, textContent: t, selected: (existing?.game_type || "COLOR_WHEEL") === t })));
    const multInput = el("input", { type: "number", step: "0.1", min: "1.1", required: true, value: existing?.reward_multiplier ?? 2.0 });
    const minInput = el("input", { type: "number", min: "1", required: true, value: existing?.min_coins ?? 10 });
    const maxInput = el("input", { type: "number", min: "1", required: true, value: existing?.max_coins ?? 10000 });
    const apiInput = el("input", { type: "text", value: existing?.api_link || "", placeholder: "https://..." });
    openModal({
      title: existing ? `Edit Game — ${existing.title}` : "Create Prediction Game",
      confirmText: existing ? "Save Changes" : "Publish Game",
      bodyNodes: [
        el("label", { className: "field" }, [el("span", { textContent: "Title" }), titleInput]),
        el("div", { className: "form-grid-2" }, [
          el("label", { className: "field" }, [el("span", { textContent: "Game Type" }), typeSelect]),
          el("label", { className: "field" }, [el("span", { textContent: "Reward Multiplier" }), multInput]),
        ]),
        el("div", { className: "form-grid-2" }, [
          el("label", { className: "field" }, [el("span", { textContent: "Min Coins" }), minInput]),
          el("label", { className: "field" }, [el("span", { textContent: "Max Coins" }), maxInput]),
        ]),
        el("label", { className: "field" }, [el("span", { textContent: "Feed / Stream URL (Optional)" }), apiInput]),
      ],
      onConfirm: async () => {
        const body = {
          title: titleInput.value.trim(),
          gameType: typeSelect.value,
          rewardMultiplier: Number(multInput.value),
          minCoins: Number(minInput.value),
          maxCoins: Number(maxInput.value),
          apiLink: apiInput.value.trim(),
        };
        if (existing) {
          body.gameId = existing.game_id;
          await api("/v1/admin/games/edit", { method: "POST", body });
          toast("Game updated");
        } else {
          await api("/v1/admin/games/create", { method: "POST", body: { ...body, status: "OPEN" } });
          toast("Game published");
        }
        await syncAll();
        renderTab();
      },
    });
  }

  async function openGameEntriesModal(game) {
    const res = await api(`/v1/admin/games/entries?gameId=${encodeURIComponent(game.game_id)}`);
    const rows = res.data || [];
    const node = rows.length
      ? el("div", { className: "table-wrap" }, [
          el("table", {}, [
            el("thead", {}, el("tr", {}, ["Player", "Pick", "Stake", "Reward", "Status"].map((h) => el("th", { textContent: h })))),
            el("tbody", {}, rows.map((e) =>
              el("tr", {}, [
                el("td", { textContent: e.user_login_id ? `@${e.user_login_id}` : e.user_id.slice(0, 8) }),
                el("td", { className: "mono", textContent: e.option_code }),
                el("td", { className: "mono", textContent: fmtNum(e.virtual_coin_amount) }),
                el("td", { className: "mono", textContent: fmtNum(e.reward_amount) }),
                el("td", {}, statusPill(e.status)),
              ])
            )),
          ]),
        ])
      : el("div", { className: "empty-state", textContent: "No entries placed for this contest yet." });
    openModal({ title: `Entries — ${game.title} (${rows.length})`, bodyNodes: [node] });
  }

  function openFinalizeModal(game) {
    let picked = "";
    const customInput = el("input", { type: "text", required: true, placeholder: "Select above or type option code" });
    const btns = (game.options || []).map((opt) =>
      el("button", {
        type: "button",
        className: "option-btn",
        textContent: opt.display_name || opt.option_code,
        onClick: (e) => {
          picked = opt.option_code;
          customInput.value = picked;
          e.currentTarget.parentElement.querySelectorAll(".option-btn").forEach((b) => b.classList.remove("selected"));
          e.currentTarget.classList.add("selected");
        },
      })
    );
    openModal({
      title: `Declare Result — ${game.title}`,
      confirmText: "Finalize & Pay Winners",
      confirmClass: "btn-success",
      bodyNodes: [
        el("div", { className: "game-meta", textContent: `Multiplier: ${game.reward_multiplier}x. All winners will be credited atomically.` }),
        btns.length ? el("div", { className: "option-grid" }, btns) : null,
        el("label", { className: "field" }, [el("span", { textContent: "Winning Option Code" }), customInput]),
      ].filter(Boolean),
      onConfirm: async () => {
        const code = customInput.value.trim();
        if (!code) throw new Error("Choose a winning option.");
        const res = await api("/v1/admin/games/finalize-result", {
          method: "POST",
          body: { gameId: game.game_id, winningOptionCode: code },
        });
        toast(`Settled! Winners: ${res.data?.winnersCount ?? 0}, Paid: ${fmtNum(res.data?.totalRewardPaid ?? 0)} coins`);
        await syncAll();
        renderTab();
      },
    });
  }

  function renderAccountsTable(title, list, roleLabel) {
    const q = state.search.toLowerCase();
    const filtered = list.filter((a) => !q || a.login_id.toLowerCase().includes(q) || a.full_name.toLowerCase().includes(q));
    const searchInput = el("input", {
      className: "search-input",
      type: "search",
      placeholder: `Search ${roleLabel.toLowerCase()}s...`,
      value: state.search,
      onInput: (e) => { state.search = e.target.value; renderTab(); },
    });

    const canToggle = state.user.role === "ADMIN" || (state.user.role === "AGENT" && roleLabel === "Player");
    const statusEndpoint = state.user.role === "ADMIN" ? "/v1/admin/accounts/status" : "/v1/agent/users/status";

    return el("section", { className: "panel" }, [
      el("div", { className: "panel-header" }, [
        el("h2", { className: "panel-title", textContent: `${title} (${filtered.length})` }),
        el("div", { className: "toolbar" }, [
          searchInput,
          el("button", {
            type: "button",
            className: "btn btn-primary btn-sm",
            textContent: roleLabel === "Agent" ? "+ New Agent" : "+ Onboard Player",
            onClick: () => openCreateAccountModal(roleLabel === "Agent" ? "AGENT" : "USER"),
          }),
        ]),
      ]),
      filtered.length
        ? el("div", { className: "table-wrap" }, [
            el("table", {}, [
              el("thead", {}, el("tr", {}, ["Name", "Login ID", "Balance", "Status", "Actions"].map((h) => el("th", { textContent: h })))),
              el("tbody", {}, filtered.map((acc) =>
                el("tr", {}, [
                  el("td", { textContent: acc.full_name }),
                  el("td", { className: "mono muted", textContent: `@${acc.login_id}` }),
                  el("td", { className: "mono", textContent: `${fmtNum(acc.balance)} coins` }),
                  el("td", {}, statusPill(acc.status)),
                  el("td", {}, el("div", { className: "actions-row" }, [
                    el("button", { type: "button", className: "btn btn-primary btn-sm", textContent: "Credit", onClick: () => openTransferModal(acc, "transfer") }),
                    el("button", { type: "button", className: "btn btn-danger-outline btn-sm", textContent: "Deduct", onClick: () => openTransferModal(acc, "deduct") }),
                    el("button", { type: "button", className: "btn btn-ghost btn-sm", textContent: "Reset PW", onClick: () => openResetPasswordModal(acc) }),
                    canToggle
                      ? el("button", {
                          type: "button",
                          className: "btn btn-ghost btn-sm",
                          textContent: acc.status === "ACTIVE" ? "Disable" : "Enable",
                          onClick: async () => {
                            const next = acc.status === "ACTIVE" ? "DISABLED" : "ACTIVE";
                            await api(statusEndpoint, { method: "POST", body: { accountId: acc.id, status: next } });
                            toast(`@${acc.login_id} set to ${next}`);
                            await syncAll();
                            renderTab();
                          },
                        })
                      : null,
                  ])),
                ])
              )),
            ]),
          ])
        : el("div", { className: "empty-state", textContent: `No ${roleLabel.toLowerCase()} accounts found.` }),
    ]);
  }

  function renderTransactionsTable() {
    const uid = state.user.id;
    return el("section", { className: "panel" }, [
      el("div", { className: "panel-header" }, [
        el("h2", { className: "panel-title", textContent: `Ledger Transactions (${state.transactions.length})` }),
      ]),
      state.transactions.length
        ? el("div", { className: "table-wrap" }, [
            el("table", {}, [
              el("thead", {}, el("tr", {}, ["Type", "From → To", "Amount", "Reason", "Time"].map((h) => el("th", { textContent: h })))),
              el("tbody", {}, state.transactions.map((tx) => {
                const isDebit = state.user.role === "ADMIN"
                  ? ["DEDUCTION", "GAME_ENTRY"].includes(tx.transaction_type)
                  : tx.destination_owner_id !== uid;
                return el("tr", {}, [
                  el("td", { textContent: String(tx.transaction_type || "").replaceAll("_", " ") }),
                  el("td", { className: "muted", textContent: `${tx.source_name || "SYSTEM"} → ${tx.destination_name || "SYSTEM"}` }),
                  el("td", { className: `mono ${isDebit ? "debit" : "credit"}`, textContent: `${isDebit ? "-" : "+"}${fmtNum(tx.amount)}` }),
                  el("td", { textContent: tx.reason || "—" }),
                  el("td", { className: "muted", textContent: fmtTime(tx.timestamp) }),
                ]);
              })),
            ]),
          ])
        : el("div", { className: "empty-state", textContent: "No ledger transactions yet." }),
    ]);
  }

  function renderAccountTab() {
    const cur = el("input", { type: "password", required: true, autocomplete: "current-password" });
    const nw = el("input", { type: "password", minlength: "8", required: true, autocomplete: "new-password" });
    const cf = el("input", { type: "password", minlength: "8", required: true, autocomplete: "new-password" });
    const form = el("form", { className: "stack-md", style: "max-width:420px" }, [
      el("label", { className: "field" }, [el("span", { textContent: "Current Password" }), cur]),
      el("label", { className: "field" }, [el("span", { textContent: "New Password (min 8 chars)" }), nw]),
      el("label", { className: "field" }, [el("span", { textContent: "Confirm New Password" }), cf]),
      el("button", { type: "submit", className: "btn btn-primary", textContent: "Update Password" }),
    ]);
    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      if (nw.value !== cf.value) return toast("New passwords do not match.", "bad");
      try {
        await api("/v1/auth/change-password", { method: "POST", body: { currentPassword: cur.value, newPassword: nw.value } });
        cur.value = nw.value = cf.value = "";
        toast("Password updated successfully.");
      } catch (ex) {
        toast(ex.message, "bad");
      }
    });
    return el("section", { className: "panel" }, [
      el("div", { className: "panel-header" }, el("h2", { className: "panel-title", textContent: "Account & Security" })),
      el("div", { className: "panel-body stack-md" }, [
        el("div", { className: "kpi-grid" }, [
          kpi("Full Name", state.user.fullName),
          kpi("Login ID", `@${state.user.loginId}`),
          kpi("Role", state.user.role, "gold"),
          kpi("Status", state.user.status, "success"),
        ]),
        form,
      ]),
    ]);
  }

  function kpi(label, value, tone = "") {
    return el("div", { className: "kpi-card" }, [
      el("div", { className: "kpi-label", textContent: label }),
      el("div", { className: `kpi-value ${tone}`, textContent: value }),
    ]);
  }

  function renderAdminGames() {
    return el("div", { className: "stack-md" }, [
      el("div", { className: "toolbar", style: "justify-content:space-between" }, [
        el("h2", { className: "panel-title", textContent: `Contests (${state.games.length})` }),
        el("button", { type: "button", className: "btn btn-primary btn-sm", textContent: "+ Create Game", onClick: () => openGameModal() }),
      ]),
      state.games.length
        ? el("div", { className: "game-grid" }, state.games.map((g) => {
            const playable = ["OPEN", "ACTIVE", "SCHEDULED"].includes(g.status);
            const settled = ["COMPLETED", "SETTLED", "CANCELLED"].includes(g.status);
            const expired = Boolean(g.is_expired);
            return el("article", { className: "game-card" }, [
              el("div", { className: "game-card-head" }, [
                el("div", {}, [
                  el("h3", { className: "game-title", textContent: g.title }),
                  el("div", { className: "game-meta", textContent: `${g.game_type} • ${g.reward_multiplier}x • ${fmtNum(g.min_coins)}–${fmtNum(g.max_coins)} coins` }),
                  g.entry_deadline ? el("div", { className: "game-meta", textContent: `Closes: ${fmtTime(g.entry_deadline)}` }) : null,
                ]),
                statusPill(expired ? "EXPIRED" : g.status),
              ]),
              g.winning_option_code ? el("div", { className: "credit", textContent: `Winner: [${g.winning_option_code}]` }) : null,
              g.api_link ? el("div", { className: "game-meta mono", textContent: g.api_link }) : null,
              el("div", { className: "actions-row" }, [
                el("button", { type: "button", className: "btn btn-ghost btn-sm", textContent: "Edit", onClick: () => openGameModal(g) }),
                el("button", { type: "button", className: "btn btn-ghost btn-sm", textContent: "Entries", onClick: () => openGameEntriesModal(g) }),
                !settled
                  ? el("button", {
                      type: "button",
                      className: "btn btn-ghost btn-sm",
                      textContent: expired ? "Reopen (+24h)" : playable ? "Close" : "Open",
                      onClick: async () => {
                        const targetStatus = expired || !playable ? "OPEN" : "CLOSED";
                        await api("/v1/admin/games/status", { method: "POST", body: { gameId: g.game_id, status: targetStatus } });
                        toast(expired ? "Game reopened for 24 hours" : `Game ${targetStatus === "CLOSED" ? "closed" : "opened"}`);
                        await syncAll();
                        renderTab();
                      },
                    })
                  : null,
                !settled
                  ? el("button", { type: "button", className: "btn btn-success btn-sm", textContent: "Declare Result", onClick: () => openFinalizeModal(g) })
                  : null,
                !settled
                  ? el("button", {
                      type: "button",
                      className: "btn btn-danger-outline btn-sm",
                      textContent: "Cancel & Refund",
                      onClick: async () => {
                        await api("/v1/admin/games/cancel", { method: "POST", body: { gameId: g.game_id, reason: "Cancelled via Web Console" } });
                        toast("Contest cancelled & entries refunded.");
                        await syncAll();
                        renderTab();
                      },
                    })
                  : null,
              ]),
            ]);
          }))
        : el("div", { className: "panel empty-state", textContent: "No games created yet." }),
    ]);
  }

  function renderUserArena() {
    const active = state.games.filter((g) => ["OPEN", "ACTIVE", "SCHEDULED"].includes(g.status));
    if (!active.length) {
      return el("div", { className: "panel empty-state", textContent: "No open contests right now. Check back soon." });
    }
    return el("div", { className: "game-grid" }, active.map((g) => {
      let chosen = null;
      const stakeInput = el("input", { type: "number", min: g.min_coins, max: g.max_coins, value: Math.max(g.min_coins, 100) });
      const est = el("span", { className: "credit mono", textContent: fmtNum(Math.floor(Number(stakeInput.value) * g.reward_multiplier)) });
      stakeInput.addEventListener("input", () => {
        est.textContent = fmtNum(Math.floor((Number(stakeInput.value) || 0) * g.reward_multiplier));
      });
      const optButtons = (g.options || []).map((opt) =>
        el("button", {
          type: "button",
          className: "option-btn",
          textContent: opt.display_name || opt.option_code,
          onClick: (e) => {
            chosen = opt;
            e.currentTarget.parentElement.querySelectorAll(".option-btn").forEach((b) => b.classList.remove("selected"));
            e.currentTarget.classList.add("selected");
          },
        })
      );
      return el("article", { className: "game-card" }, [
        el("div", { className: "game-card-head" }, [
          el("div", {}, [
            el("h3", { className: "game-title", textContent: g.title }),
            el("div", { className: "game-meta", textContent: `${g.game_type} • ${fmtNum(g.min_coins)}–${fmtNum(g.max_coins)} coins` }),
          ]),
          el("span", { className: "status-pill ok", textContent: `${g.reward_multiplier}x` }),
        ]),
        el("div", { className: "option-grid" }, optButtons),
        el("label", { className: "field" }, [el("span", { textContent: "Stake Amount" }), stakeInput]),
        el("div", { className: "game-meta" }, ["Est. Payout: ", est, " coins"]),
        el("button", {
          type: "button",
          className: "btn btn-primary btn-block",
          textContent: "Lock Entry",
          onClick: async () => {
            if (!chosen) return toast("Select an option first.", "bad");
            const amt = Number(stakeInput.value);
            if (!Number.isInteger(amt) || amt < g.min_coins || amt > g.max_coins) {
              return toast(`Stake must be between ${g.min_coins} and ${g.max_coins} coins.`, "bad");
            }
            try {
              await api("/v1/games/enter", {
                method: "POST",
                headers: { "Idempotency-Key": idemKey("entry") },
                body: { gameId: g.game_id, optionId: chosen.option_id, optionCode: chosen.option_code, amount: amt },
              });
              toast(`Entry placed: ${fmtNum(amt)} coins on [${chosen.option_code}]`);
              await syncAll();
              renderTab();
            } catch (ex) {
              toast(ex.message, "bad");
            }
          },
        }),
      ]);
    }));
  }

  function renderTab() {
    const area = $("content-area");
    area.innerHTML = "";
    const role = state.user.role;
    const navMatch = navItemsForRole(role).find(([id]) => id === state.tab);
    $("page-title").textContent = navMatch ? navMatch[1] : "Overview";

    if (state.tab === "account") {
      area.appendChild(renderAccountTab());
      return;
    }
    if (state.tab === "ledger") {
      area.appendChild(renderTransactionsTable());
      return;
    }

    if (role === "ADMIN") {
      if (state.tab === "overview") {
        const rec = state.reconciliation || {};
        area.appendChild(el("div", { className: "toolbar", style: "justify-content:flex-end" }, [
          el("button", {
            type: "button",
            className: "btn btn-primary btn-sm",
            textContent: "+ Mint Treasury Coins",
            onClick: () => {
              const amtInput = el("input", { type: "number", min: "1", max: "10000000", step: "1", value: "100000" });
              const reasonInput = el("input", { type: "text", value: "Treasury Virtual Coin Replenishment" });
              openModal({
                title: "Mint Virtual Coins (Treasury)",
                confirmText: "Mint Coins",
                bodyNodes: [
                  el("div", { className: "game-meta", textContent: "Adds strictly non-monetary virtual coins to the Master Treasury reserve." }),
                  el("label", { className: "field" }, [el("span", { textContent: "Amount (1 – 10,000,000)" }), amtInput]),
                  el("label", { className: "field" }, [el("span", { textContent: "Reason / Audit Note" }), reasonInput]),
                ],
                onConfirm: async () => {
                  const amount = Number(amtInput.value);
                  if (!Number.isInteger(amount) || amount <= 0 || amount > 10000000) {
                    throw new Error("Enter a whole number between 1 and 10,000,000.");
                  }
                  await api("/v1/admin/wallets/mint", {
                    method: "POST",
                    headers: { "Idempotency-Key": idemKey("mint") },
                    body: { amount, reason: reasonInput.value.trim() },
                  });
                  toast(`Minted ${fmtNum(amount)} virtual coins into Treasury`);
                  await syncAll();
                  renderTab();
                },
              });
            },
          }),
        ]));
        area.appendChild(el("div", { className: "kpi-grid" }, [
          kpi("Treasury Reserve", fmtNum(state.wallet), "gold"),
          kpi("Circulating Coins", fmtNum(rec.totalCirculatingCoins)),
          kpi("Agents", fmtNum(state.agents.length)),
          kpi("Users", fmtNum(state.users.length)),
          kpi("Games", fmtNum(state.games.length)),
          kpi("Health", rec.status || "—", rec.status === "BALANCED_HEALTHY" ? "success" : "danger"),
        ]));
        area.appendChild(renderTransactionsTable());
      } else if (state.tab === "agents") {
        area.appendChild(renderAccountsTable("Regional Agents", state.agents, "Agent"));
      } else if (state.tab === "users") {
        area.appendChild(renderAccountsTable("System Players", state.users, "Player"));
      } else if (state.tab === "games") {
        area.appendChild(renderAdminGames());
      } else if (state.tab === "analytics") {
        const a = state.analytics || {};
        area.appendChild(el("div", { className: "kpi-grid" }, [
          kpi("Total Games", fmtNum(a.totalGames)),
          kpi("Open Games", fmtNum(a.openGames), "success"),
          kpi("Total Entries", fmtNum(a.totalEntries)),
          kpi("Total Staked", fmtNum(a.totalStakedCoins), "gold"),
          kpi("Rewards Paid", fmtNum(a.totalRewardsPaid)),
          kpi("Net Game Pool", fmtNum(a.netGamePool)),
        ]));
      } else if (state.tab === "reports") {
        const rec = state.reconciliation || {};
        const sec = state.security || {};
        area.appendChild(el("div", { className: "kpi-grid" }, [
          kpi("Status", rec.status || "—", rec.status === "BALANCED_HEALTHY" ? "success" : "danger"),
          kpi("Admin Reserve", fmtNum(rec.adminBalance), "gold"),
          kpi("Agent Balances", fmtNum(rec.agentBalance)),
          kpi("User Balances", fmtNum(rec.userBalance)),
          kpi("Active Sessions", fmtNum(sec.activeSessionsCount)),
          kpi("Negative Wallets", fmtNum(rec.negativeBalanceWallets), rec.negativeBalanceWallets ? "danger" : "success"),
        ]));
        const events = sec.recentEvents || [];
        area.appendChild(el("section", { className: "panel" }, [
          el("div", { className: "panel-header" }, el("h2", { className: "panel-title", textContent: `Security Events (${events.length})` })),
          events.length
            ? el("div", { className: "table-wrap" }, [
                el("table", {}, [
                  el("thead", {}, el("tr", {}, ["Event", "Severity", "Description", "Time"].map((h) => el("th", { textContent: h })))),
                  el("tbody", {}, events.map((ev) =>
                    el("tr", {}, [
                      el("td", { className: "mono", textContent: ev.event_type }),
                      el("td", {}, statusPill(ev.severity === "CRITICAL" || ev.severity === "HIGH" ? "DISABLED" : "PENDING")),
                      el("td", { textContent: ev.description }),
                      el("td", { className: "muted", textContent: fmtTime(ev.created_at) }),
                    ])
                  )),
                ]),
              ])
            : el("div", { className: "empty-state", textContent: "No security events recorded." }),
        ]));
      } else if (state.tab === "audit") {
        area.appendChild(el("section", { className: "panel" }, [
          el("div", { className: "panel-header" }, el("h2", { className: "panel-title", textContent: `Audit Logs (${state.auditLogs.length})` })),
          state.auditLogs.length
            ? el("div", { className: "table-wrap" }, [
                el("table", {}, [
                  el("thead", {}, el("tr", {}, ["Action", "Role", "Target", "Time"].map((h) => el("th", { textContent: h })))),
                  el("tbody", {}, state.auditLogs.map((l) =>
                    el("tr", {}, [
                      el("td", { className: "mono", textContent: l.action }),
                      el("td", { textContent: l.actor_role }),
                      el("td", { className: "mono muted", textContent: `${l.target_type || ""} ${(l.target_id || "").slice(0, 12)}` }),
                      el("td", { className: "muted", textContent: fmtTime(l.created_at) }),
                    ])
                  )),
                ]),
              ])
            : el("div", { className: "empty-state", textContent: "No audit logs yet." }),
        ]));
      }
      return;
    }

    if (role === "AGENT") {
      if (state.tab === "overview") {
        const downlineCoins = state.users.reduce((sum, u) => sum + Number(u.balance || 0), 0);
        area.appendChild(el("div", { className: "kpi-grid" }, [
          kpi("Agent Balance", fmtNum(state.wallet), "gold"),
          kpi("My Players", fmtNum(state.users.length)),
          kpi("Downline Coins", fmtNum(downlineCoins)),
        ]));
        area.appendChild(renderAccountsTable("Subordinated Players", state.users, "Player"));
      } else if (state.tab === "users") {
        area.appendChild(renderAccountsTable("Subordinated Players", state.users, "Player"));
      }
      return;
    }

    if (state.tab === "overview") {
      area.appendChild(renderUserArena());
    } else if (state.tab === "entries") {
      area.appendChild(el("section", { className: "panel" }, [
        el("div", { className: "panel-header" }, el("h2", { className: "panel-title", textContent: `My Contest Entries (${state.entries.length})` })),
        state.entries.length
          ? el("div", { className: "table-wrap" }, [
              el("table", {}, [
                el("thead", {}, el("tr", {}, ["Contest", "Pick", "Stake", "Reward", "Status", "Time"].map((h) => el("th", { textContent: h })))),
                el("tbody", {}, state.entries.map((e) =>
                  el("tr", {}, [
                    el("td", { textContent: e.game_title || e.game_id }),
                    el("td", { className: "mono", textContent: e.option_code }),
                    el("td", { className: "mono", textContent: fmtNum(e.virtual_coin_amount) }),
                    el("td", { className: "mono credit", textContent: e.reward_amount ? `+${fmtNum(e.reward_amount)}` : "0" }),
                    el("td", {}, statusPill(e.status)),
                    el("td", { className: "muted", textContent: fmtTime(e.created_at) }),
                  ])
                )),
              ]),
            ])
          : el("div", { className: "empty-state", textContent: "You have not entered any contests yet." }),
      ]));
    }
  }

  async function boot() {
    $("toggle-login-pw").addEventListener("click", () => {
      const inp = $("login-password");
      const show = inp.type === "password";
      inp.type = show ? "text" : "password";
      $("toggle-login-pw").textContent = show ? "Hide" : "Show";
    });

    $("modal-close").addEventListener("click", () => $("app-dialog").close());
    $("btn-menu").addEventListener("click", () => $("sidebar").classList.toggle("open"));
    $("btn-notifications").addEventListener("click", openNotificationsModal);
    $("btn-refresh").addEventListener("click", async () => {
      await syncAll();
      renderTab();
      toast("Synced with server.");
    });

    const handleLogout = async () => {
      try { await api("/v1/auth/logout", { method: "POST" }); } catch {}
      clearTokens();
      state.user = null;
      showAuthView();
    };
    $("btn-logout").addEventListener("click", handleLogout);
    $("fpw-logout").addEventListener("click", handleLogout);

    $("login-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const btn = $("login-submit");
      btn.disabled = true;
      $("auth-error").classList.add("hidden");
      try {
        const res = await api("/v1/auth/login", {
          method: "POST",
          skipAuth: true,
          body: { loginId: $("login-id").value.trim(), password: $("login-password").value },
        });
        saveTokens(res.data.accessToken, res.data.refreshToken);
        state.user = res.data.user;
        state.tab = "overview";
        $("login-password").value = "";
        if (state.user.mustChangePassword) {
          showForcePasswordView();
        } else {
          await syncAll();
          showAppShell();
        }
      } catch (ex) {
        showAuthView(ex.message || "Sign in failed.");
      } finally {
        btn.disabled = false;
      }
    });

    $("force-pw-form").addEventListener("submit", async (e) => {
      e.preventDefault();
      const err = $("force-pw-error");
      err.classList.add("hidden");
      if ($("fpw-new").value !== $("fpw-confirm").value) {
        err.textContent = "New passwords do not match.";
        err.classList.remove("hidden");
        return;
      }
      try {
        await api("/v1/auth/change-password", {
          method: "POST",
          body: { currentPassword: $("fpw-current").value, newPassword: $("fpw-new").value },
        });
        state.user.mustChangePassword = false;
        await syncAll();
        showAppShell();
        toast("Password updated.");
      } catch (ex) {
        err.textContent = ex.message || "Failed to update password.";
        err.classList.remove("hidden");
      }
    });

    const { access } = getTokens();
    if (!access) {
      showAuthView();
      return;
    }
    try {
      const me = await api("/v1/auth/me");
      state.user = me.data;
      if (state.user.mustChangePassword) {
        showForcePasswordView();
      } else {
        await syncAll();
        showAppShell();
      }
    } catch {
      clearTokens();
      showAuthView();
    }
  }

  document.addEventListener("DOMContentLoaded", boot);
})();
