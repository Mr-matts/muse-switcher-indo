(function () {
  if (!/^(?:.+\.)?muse\.ai$/i.test(location.hostname)) return;

  const ACCOUNT_SAFETY_RE = /(?:退出登录|注销账号|删除账号|永久删除账号|取消订阅|支付|付款|绑定银行卡|log\s*out|sign\s*out|delete\s*account|deactivate\s*account|cancel\s*subscription|payment|billing|credit\s*card)/i;
  const BASE_DANGER_RE = /(?:删除|移除|清空|覆盖|格式化|重置|密码|凭证|密钥|delete|remove|drop|wipe|format|reset|password|credential|secret|token|sudo|rm\s+-rf)/i;
  const PROMPT_RE = /(?:允许\s*muse|直接连接|始终允许|总是允许|允许一次|请求权限|需要您的批准|需要你的批准|是否允许|授权访问|确认执行|允许.{0,24}(?:打开|连接|访问|执行|运行|读取|写入|调用|发送|创建|修改|使用)|allow\s*muse|direct\s*connection|always\s*allow|allow\s*once|permission\s*request|approval\s*required|needs\s*your\s*approval|confirm\s*action)/i;
  const ALWAYS_BTN_RE = /^(?:总是允许此站点|总是允许|始终允许|一律允许|全部允许|always\s*allow(?:\s*this\s*site)?|allow\s*always)$/i;
  const ONCE_BTN_RE = /^(?:允许一次|允许|批准|同意|确认|继续|allow\s*once|allow|approve|confirm|accept|continue)$/i;
  const LOGIN_WALL_RE = /(?:continue\s*with\s*meta|log\s*in\s*with\s*meta|log\s*in\s*or\s*create\s*an\s*account|mobile\s*number\s*or\s*email|sign\s*in\s*to\s*muse|登录\s*muse|使用\s*meta\s*账号登录)/i;

  if (window.__museAndroidBridgeInit) return;
  window.__museAndroidBridgeInit = true;

  let lastApproveAt = 0;
  let lastStatusKey = "";
  let lastQuotaKey = "";
  let lastIdentityKey = "";
  let apiAvatarUrl = "";
  let apiEmail = "";
  let avatarLastTry = 0;
  let avatarDoneAt = 0;
  let avatarBusy = false;
  let authCheckLastAt = 0;
  const installedNames = new Set();
  let lastInstalledKey = "";

  function isVisible(el) {
    if (!el || !el.getBoundingClientRect) return false;
    const r = el.getBoundingClientRect();
    if (r.width < 12 || r.height < 12) return false;
    const st = getComputedStyle(el);
    return st.display !== "none" && st.visibility !== "hidden" && Number(st.opacity) > 0.05;
  }

  function postBridge(payload) {
    try {
      if (window.MuseAndroidBridge && typeof window.MuseAndroidBridge.postMessage === "function") {
        window.MuseAndroidBridge.postMessage(JSON.stringify(payload));
        return true;
      }
    } catch (_) {}
    return false;
  }

  function reportStatusSafe(authState, botState) {
    const key = authState + "|" + botState;
    if (key === lastStatusKey) return;
    lastStatusKey = key;
    try {
      if (postBridge({ type: "status", authState: authState, botState: botState })) return;
      if (window.MuseAndroid && typeof window.MuseAndroid.reportStatus === "function") {
        window.MuseAndroid.reportStatus(authState, botState);
      }
    } catch (_) {}
  }

  function reportQuotaSafe(obj) {
    try {
      const json = JSON.stringify(obj);
      if (json === lastQuotaKey) return;
      lastQuotaKey = json;
      if (postBridge({ type: "quota", quotaJson: json })) return;
      if (window.MuseAndroid && typeof window.MuseAndroid.reportQuota === "function") {
        window.MuseAndroid.reportQuota(json);
      }
    } catch (_) {}
  }

  function reportIdentitySafe(avatarDataUrl) {
    try {
      const payload = { type: "identity", avatar: avatarDataUrl || "", email: apiEmail || "" };
      const key = (avatarDataUrl ? avatarDataUrl.slice(0, 64) + avatarDataUrl.length : "") + "|" + (apiEmail || "");
      if (key === lastIdentityKey) return;
      lastIdentityKey = key;
      if (postBridge(payload)) return;
      if (window.MuseAndroid && typeof window.MuseAndroid.reportIdentity === "function") {
        window.MuseAndroid.reportIdentity(avatarDataUrl || "", apiEmail || "");
      }
    } catch (_) {}
  }

  // ---- Usage/kuota: pola desktop upstream (subscription.usage) ----
  function clampPct(n) {
    return Math.max(0, Math.min(100, Math.round(n)));
  }

  function reportUsage(usedPercent, extra) {
    if (typeof usedPercent !== "number" || !Number.isFinite(usedPercent)) return;
    const used = clampPct(usedPercent);
    const obj = {
      usedPercent: used,
      remainingPercent: 100 - used,
      updatedAtMs: Date.now(),
    };
    if (extra) Object.assign(obj, extra);
    reportQuotaSafe(obj);
  }

  const SKIP_KEYS = new Set([
    "messages", "message", "conversation", "conversations", "turns", "history",
    "content", "contents", "prompt", "prompts", "choices", "parts", "examples",
    "suggestions", "tool_calls", "toolCalls", "delta", "deltas",
    "integrations", "integration", "connectors", "connector", "connected_accounts",
    "connectedAccounts", "linked_accounts", "linkedAccounts", "mailboxes",
    "mailbox", "gmail", "smtp", "imap", "connections", "connection", "apps",
    "tools", "plugins", "mcp", "mcp_servers", "mcpServers", "channels",
    "channel", "webhooks", "recipients", "senders", "emails", "from", "to", "cc", "bcc",
  ]);

  function inspectNode(node, depth) {
    if (!node || typeof node !== "object" || depth > 10) return;
    if (Array.isArray(node)) {
      for (let i = 0; i < node.length && i < 30; i++) inspectNode(node[i], depth + 1);
      return;
    }
    const s = (node.subscription && typeof node.subscription === "object" && node.subscription.usage)
      ? node.subscription : node;
    const u = s.usage;
    if (u && typeof u === "object" &&
        ("state" in u || "percentUsed" in u || "percent_used" in u ||
         "quotaStatus" in u || "quota_status" in u)) {
      const rawPct = typeof u.percentUsed === "number" ? u.percentUsed : u.percent_used;
      const qStatus = u.quotaStatus || u.quota_status || "";
      const extra = {};
      const tierName = (s.tier && typeof s.tier.name === "string" && s.tier.name.trim()) || "";
      const planLabel = (typeof s.usageRowLabel === "string" && s.usageRowLabel.trim()) ||
        (typeof s.usage_row_label === "string" && s.usage_row_label.trim()) || tierName;
      if (planLabel) extra.planName = planLabel.slice(0, 48);
      const rawReset = u.resetsAt != null ? u.resetsAt : u.resets_at;
      if (typeof rawReset === "number" && rawReset > 1000000000) {
        const d = new Date(rawReset > 100000000000 ? rawReset : rawReset * 1000);
        if (!Number.isNaN(d.getTime())) {
          extra.resetText = "Reset " + d.getDate() + "/" + (d.getMonth() + 1);
        }
      } else if (typeof s.statusSubtitle === "string" && s.statusSubtitle.trim()) {
        extra.resetText = s.statusSubtitle.trim().slice(0, 64);
      }
      const topupBal = typeof s.topupBalance === "number" ? s.topupBalance : s.topup_balance;
      const topupTot = typeof s.topupTotal === "number" ? s.topupTotal : s.topup_total;
      if (typeof topupTot === "number" && topupTot > 0 && typeof topupBal === "number") {
        extra.extraRemainingPercent = clampPct((topupBal / topupTot) * 100);
      }
      if (u.state === "UNLIMITED") {
        reportUsage(0, extra);
      } else if (typeof rawPct === "number" && Number.isFinite(rawPct)) {
        reportUsage(rawPct, extra);
      } else if (qStatus === "DEPLETED") {
        reportUsage(100, extra);
      }
    }
    const remCredits = node.remaining_credits != null ? node.remaining_credits
      : node.credits_remaining != null ? node.credits_remaining
      : node.credit_balance != null ? node.credit_balance : node.quota_remaining;
    if (typeof remCredits === "number" && Number.isFinite(remCredits)) {
      const total = node.total_credits != null ? node.total_credits
        : node.monthly_limit != null ? node.monthly_limit : node.quota_limit;
      if (typeof total === "number" && total > 0) {
        reportUsage(100 - (remCredits / total) * 100, null);
      }
    }
    if (node.code === "out_of_credits" || node.error === "rate_limit_exceeded") {
      reportUsage(100, null);
    }
    const looksLikeUser = "user_id" in node || "userId" in node || "viewer_id" in node ||
      "viewerId" in node || "subscription" in node || "subscriptionType" in node ||
      "subscription_type" in node || "is_authenticated" in node || "authenticated" in node;
    if (looksLikeUser) {
      if (typeof node.avatar_url === "string" && node.avatar_url.startsWith("http")) {
        apiAvatarUrl = node.avatar_url;
      }
      if (typeof node.picture === "string" && node.picture.startsWith("http")) {
        apiAvatarUrl = node.picture;
      }
      if (typeof node.email === "string" && /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(node.email.trim())) {
        apiEmail = node.email.trim().toLowerCase();
      }
    }
    for (const ek of ["user_email", "userEmail", "primary_email", "primaryEmail",
                      "account_email", "accountEmail", "login_email", "loginEmail"]) {
      if (typeof node[ek] === "string" && /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(node[ek].trim())) {
        apiEmail = node[ek].trim().toLowerCase();
      }
    }
    // Daftar repo/skill/plugin terpasang bila API halaman menyediakannya
    for (const lk of ["skills", "plugins", "installed_skills", "installedSkills",
                      "installed_plugins", "installedPlugins", "installed_repos",
                      "installedRepos", "repos", "repositories"]) {
      const arr = node[lk];
      if (!Array.isArray(arr)) continue;
      for (const item of arr.slice(0, 100)) {
        if (!item || typeof item !== "object") continue;
        const nama = item.name || item.title || item.slug || item.repo || item.repository;
        if (typeof nama === "string" && nama.trim().length >= 2 && nama.trim().length <= 80) {
          const ket = typeof item.description === "string" && item.description.trim()
            ? " — " + item.description.trim().slice(0, 80) : "";
          installedNames.add(nama.trim() + ket);
        }
      }
    }
    if (installedNames.size) {
      const daftar = Array.from(installedNames).slice(0, 100);
      const key = daftar.join("|");
      if (key !== lastInstalledKey) {
        lastInstalledKey = key;
        postBridge({ type: "installed", items: daftar });
      }
    }
    const keys = Object.keys(node);
    for (let i = 0; i < keys.length && i < 40; i++) {
      const k = keys[i];
      if (SKIP_KEYS.has(k)) continue;
      const v = node[k];
      if (v && typeof v === "object") inspectNode(v, depth + 1);
    }
  }

  const INSPECT_HINT_RE = /percent_used|percentUsed|quota_status|quotaStatus|usage_row_value_label|usageRowValueLabel|topup_balance|topupBalance|remaining_credits|credit_balance|out_of_credits|avatar_url|subscription|installed_skills|installedSkills|installed_plugins|installedPlugins/i;

  function inspectText(txt) {
    if (typeof txt !== "string" || txt.length < 2 || txt.length > 400000) return;
    if (!INSPECT_HINT_RE.test(txt)) return;
    try { inspectNode(JSON.parse(txt), 0); return; } catch (_) {}
    // RSC / flight text: baris "id:{json}" dan pola regex langsung
    const lines = txt.split("\n");
    for (let i = 0; i < lines.length && i < 400; i++) {
      const idx = lines[i].indexOf(":");
      if (idx > 0 && idx < 16) {
        const rest = lines[i].slice(idx + 1).trim();
        if (rest.startsWith("{") || rest.startsWith("[")) {
          try { inspectNode(JSON.parse(rest), 0); } catch (_) {}
        }
      }
    }
    const pctM = txt.match(/\\?"(?:percentUsed|percent_used)\\?"\s*:\s*(\d+(?:\.\d+)?)/);
    if (pctM) reportUsage(parseFloat(pctM[1]), null);
    const avM = txt.match(/\\?"(?:avatar_url|picture)\\?"\s*:\s*\\?"(https?:[^"\\]+)\\?"/);
    if (avM) apiAvatarUrl = avM[1].replace(/\\u0026/g, "&").replace(/\\\//g, "/");
  }

  // ---- Avatar: selector hatch + skor kandidat (pola v1.3.4 kita) ----
  function findAvatarCandidate() {
    const selectors = [
      '[data-hatch-media-owner="avatar-layer"] img',
      '[data-hatch-avatar-host]:not([data-hatch-avatar-host-hidden="true"]) img',
      '[data-hatch-avatar-media-static] img',
      '[class*="hatch-avatar"] img',
      '[data-avatar-parity-side] img',
      '[data-testid*="avatar" i] img',
      'header [class*="avatar" i] img',
      'nav [class*="avatar" i] img',
      '[class*="avatar" i] img',
    ];
    for (const sel of selectors) {
      try {
        const els = document.querySelectorAll(sel);
        for (const el of els) {
          if (el.closest && el.closest(".landing-rebus-avatar-slot")) continue;
          const src = el.currentSrc || el.src || "";
          if (src && isVisible(el)) return { el: el, src: src };
        }
      } catch (_) {}
    }
    const kandidat = [];
    function nilai(el, src) {
      if (!src) return;
      const rendah = src.toLowerCase();
      if (/logo|favicon|sprite/.test(rendah)) return;
      const r = el.getBoundingClientRect();
      if (r.width < 16 || r.width > 260 || r.height < 16 || r.height > 260) return;
      const rasio = r.width / r.height;
      if (rasio < 0.6 || rasio > 1.6) return;
      const tanda = ((el.alt || "") + " " + (el.className || "") + " " + (el.id || "") + " " +
        (el.getAttribute && el.getAttribute("aria-label") || "") + " " +
        (el.parentElement ? (el.parentElement.className || "") : "")).toLowerCase();
      if (/\.svg/.test(rendah) && !/avatar|profile|agent/.test(tanda)) return;
      let skor = 0;
      if (/avatar|profile|profil|foto|agent|pengguna|user|account/.test(tanda)) skor += 10;
      if (/icon|ikon|logo/.test(tanda)) skor -= 8;
      if (r.top < 200) skor += 3;
      if (r.left < 120) skor += 2;
      try {
        const br = parseFloat(getComputedStyle(el).borderRadius) || 0;
        if (br >= r.width * 0.35) skor += 3;
      } catch (_) {}
      if (rasio > 0.85 && rasio < 1.18) skor += 2;
      if (r.width >= 24 && r.width <= 110) skor += 2;
      skor += Math.min(r.width, 120) / 60;
      kandidat.push({ el: el, src: src, skor: skor });
    }
    const imgs = document.images;
    for (let i = 0; i < imgs.length; i++) {
      const im = imgs[i];
      let src = im.currentSrc || im.src || im.getAttribute("data-src") || "";
      if (!src && im.srcset) src = im.srcset.split(",")[0].trim().split(" ")[0];
      nilai(im, src);
    }
    const semua = document.querySelectorAll("div,span,a,button");
    for (let j = 0; j < semua.length && j < 900; j++) {
      const el = semua[j];
      try {
        const bg = getComputedStyle(el).backgroundImage || "";
        const m = bg.match(/url\(["']?([^"')]+)["']?\)/);
        if (m) nilai(el, m[1]);
      } catch (_) {}
    }
    if (!kandidat.length) return null;
    kandidat.sort(function (a, b) { return b.skor - a.skor; });
    if (kandidat[0].skor < 4) return null;
    return kandidat[0];
  }

  function canvasDataUrl(gambar) {
    try {
      const c = document.createElement("canvas");
      c.width = 128; c.height = 128;
      const g = c.getContext("2d");
      const sisi = Math.min(gambar.naturalWidth, gambar.naturalHeight);
      if (!sisi) return "";
      g.drawImage(gambar, (gambar.naturalWidth - sisi) / 2,
        (gambar.naturalHeight - sisi) / 2, sisi, sisi, 0, 0, 128, 128);
      return c.toDataURL("image/jpeg", 0.82);
    } catch (_) { return ""; }
  }

  function tryAvatar() {
    const now = Date.now();
    if (avatarBusy) return;
    if (avatarDoneAt && now - avatarDoneAt < 300000) return;
    if (now - avatarLastTry < 15000) return;
    avatarLastTry = now;
    let cand = null;
    if (apiAvatarUrl) cand = { el: null, src: apiAvatarUrl };
    else cand = findAvatarCandidate();
    if (!cand || !cand.src) {
      if (apiEmail) reportIdentitySafe("");
      return;
    }
    avatarBusy = true;
    const selesai = function (dataUrl) {
      avatarBusy = false;
      if (dataUrl && dataUrl.startsWith("data:image")) {
        avatarDoneAt = Date.now();
        reportIdentitySafe(dataUrl);
      }
    };
    if (cand.src.indexOf("data:image") === 0) { selesai(cand.src); return; }
    const viaCanvas = function () {
      const muat = new Image();
      muat.crossOrigin = "anonymous";
      muat.onload = function () {
        const d = canvasDataUrl(muat);
        if (d) selesai(d);
        else if (cand.el && cand.el.tagName === "IMG") selesai(canvasDataUrl(cand.el));
        else selesai("");
      };
      muat.onerror = function () {
        if (cand.el && cand.el.tagName === "IMG") selesai(canvasDataUrl(cand.el));
        else selesai("");
      };
      muat.src = cand.src;
    };
    fetch(cand.src, { credentials: "include" })
      .then(function (r) { if (!r.ok) throw 0; return r.blob(); })
      .then(function (b) {
        const url = URL.createObjectURL(b);
        const muat = new Image();
        muat.onload = function () {
          const d = canvasDataUrl(muat);
          URL.revokeObjectURL(url);
          if (d) selesai(d); else viaCanvas();
        };
        muat.onerror = function () { URL.revokeObjectURL(url); viaCanvas(); };
        muat.src = url;
      })
      .catch(function () { viaCanvas(); });
  }

  function findApprovalCandidate() {
    const btns = Array.from(document.querySelectorAll('button, [role="button"]')).filter(isVisible);
    const tail = btns.slice(-24);
    const preferAlways = window.__museAutoApprovePreferAlways !== false;
    const allowAll = window.__museAutoApproveAllTools === true;

    for (let i = tail.length - 1; i >= 0; i--) {
      const btn = tail[i];
      const txt = (btn.innerText || btn.textContent || "").trim();
      if (!txt || txt.length > 36) continue;
      const isAlways = ALWAYS_BTN_RE.test(txt);
      const isOnce = ONCE_BTN_RE.test(txt);
      if (!isAlways && !isOnce) continue;

      let container = btn.parentElement;
      let depth = 0;
      let matchedText = "";
      while (container && depth < 7) {
        const cText = (container.innerText || "").trim();
        if (cText.length >= 12 && cText.length <= 4000 && PROMPT_RE.test(cText)) {
          matchedText = cText;
          break;
        }
        container = container.parentElement;
        depth++;
      }
      if (!matchedText) continue;
      if (ACCOUNT_SAFETY_RE.test(matchedText)) continue;
      if (!allowAll && BASE_DANGER_RE.test(matchedText)) continue;

      const siblingBtns = Array.from(container.querySelectorAll('button, [role="button"]')).filter(isVisible);
      const alwaysBtn = siblingBtns.find((b) => ALWAYS_BTN_RE.test((b.innerText || b.textContent || "").trim()));
      const onceBtn = siblingBtns.find((b) => ONCE_BTN_RE.test((b.innerText || b.textContent || "").trim()));
      const chosen = preferAlways ? (alwaysBtn || onceBtn || btn) : (onceBtn || alwaysBtn || btn);
      return { button: chosen, label: (chosen.innerText || chosen.textContent || "").trim() };
    }
    return null;
  }

  function scanDomQuota(bodyText) {
    const lines = bodyText.split("\n");
    for (let i = 0; i < lines.length; i++) {
      const b = lines[i].trim();
      if (b.length < 4 || b.length > 160) continue;
      const pctM = b.match(/(\d{1,3})\s*%/);
      if (!pctM) continue;
      if (!/kuota|usage|sisa|terpakai|digunakan|penggunaan|reset|kredit|limit|已使用|剩余|used|remaining/i.test(b)) continue;
      const pct = clampPct(parseInt(pctM[1], 10));
      if (/sisa|remaining|剩余/i.test(b)) reportUsage(100 - pct, null);
      else reportUsage(pct, null);
      return;
    }
  }

  function maybeAuthCheck(isLogin) {
    if (isLogin) return;
    const now = Date.now();
    if (now - authCheckLastAt < 60000) return;
    authCheckLastAt = now;
    try {
      fetch("/api/auth/check", {
        method: "POST",
        credentials: "include",
        cache: "no-store",
        headers: { Accept: "application/json" },
      }).then(function (res) {
        if (!res.ok) return null;
        return res.clone().text();
      }).then(function (txt) {
        if (txt) inspectText(txt);
      }).catch(function () {});
    } catch (_) {}
  }

  function scanPage() {
    try {
      if (!document.body) return;
      const bodyText = (document.body.innerText ? document.body.innerText : "").slice(0, 8000);
      const isLogin = /\/login|\/auth|auth\.meta\.com/i.test(location.href) ||
        (LOGIN_WALL_RE.test(bodyText) && !document.querySelector('textarea, [contenteditable="true"]'));
      const authState = isLogin ? "logged_out" : "ok";

      const approval = !isLogin ? findApprovalCandidate() : null;
      if (approval && window.__museAutoApproveEnabled === true && Date.now() - lastApproveAt > 1500) {
        lastApproveAt = Date.now();
        approval.button.click();
        try {
          if (!postBridge({ type: "autoApproved", label: approval.label }) &&
              window.MuseAndroid && typeof window.MuseAndroid.reportAutoApproved === "function") {
            window.MuseAndroid.reportAutoApproved(approval.label);
          }
        } catch (_) {}
      }

      const stopBtn = document.querySelector(
        'button[aria-label*="Stop" i], button[aria-label*="停止"], [data-testid*="stop" i]'
      );
      const botState = approval && window.__museAutoApproveEnabled !== true
        ? "needs_auth"
        : (stopBtn && isVisible(stopBtn) ? "working" : "idle");
      reportStatusSafe(authState, botState);

      if (!isLogin) {
        scanDomQuota(bodyText);
        tryAvatar();
        maybeAuthCheck(isLogin);
      }
    } catch (_) {}
  }

  // Intersepsi fetch: tangkap subscription/usage + avatar_url dari respons
  // API/server-action halaman sendiri (pola desktop upstream).
  const origFetch = window.fetch;
  if (typeof origFetch === "function") {
    window.fetch = function (...args) {
      const p = origFetch.apply(this, args);
      try {
        const reqUrl = typeof args[0] === "string" ? args[0] : (args[0] && args[0].url ? args[0].url : "");
        const method = (args[1] && args[1].method) || (args[0] && args[0].method) || "GET";
        let sameOrigin = false;
        let path = "";
        try {
          const u = new URL(reqUrl, location.href);
          sameOrigin = u.origin === location.origin;
          path = u.pathname;
        } catch (_) {}
        const skipStream = /\/api\/(chat|messages|conversations|threads|upload|files|media|attachments|spaces)/.test(path);
        if (sameOrigin && !skipStream && (path.startsWith("/api/") || String(method).toUpperCase() === "POST")) {
          p.then((res) => {
            try {
              if (!res.ok) return;
              const ct = (res.headers && res.headers.get("content-type")) || "";
              if (!/json|text/.test(ct)) return;
              res.clone().text().then((txt) => inspectText(txt)).catch(() => {});
            } catch (_) {}
          }).catch(() => {});
        }
      } catch (_) {}
      return p;
    };
  }

  const OrigXHR = window.XMLHttpRequest;
  if (typeof OrigXHR === "function") {
    const origOpen = OrigXHR.prototype.open;
    const origSend = OrigXHR.prototype.send;
    OrigXHR.prototype.open = function (method, url) {
      this.__museReqUrl = url;
      return origOpen.apply(this, arguments);
    };
    OrigXHR.prototype.send = function () {
      try {
        this.addEventListener("load", function () {
          try {
            const txt = this.responseText;
            if (typeof txt === "string") inspectText(txt);
          } catch (_) {}
        });
      } catch (_) {}
      return origSend.apply(this, arguments);
    };
  }

  setInterval(scanPage, 1600);
  setTimeout(scanPage, 600);
})();
