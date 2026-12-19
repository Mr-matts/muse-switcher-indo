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
  let lastIdentityStatusKey = "";
  let authCheckLastAt = 0;
  const installedNames = new Set();
  const installedDiag = { api: 0, settings: 0, action: 0, flight: 0, dom: 0,
    rute: 0, actions: [], preload: "?", ruteStatus: "", catatan: "" };
  let installedSource = "api";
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

  function reportIdentityStatus(state, reason, force) {
    try {
      const key = state + "|" + (reason || "");
      if (!force && key === lastIdentityStatusKey) return;
      lastIdentityStatusKey = key;
      if (postBridge({ type: "identityStatus", state: state, reason: reason || "" })) return;
      if (window.MuseAndroid && typeof window.MuseAndroid.reportIdentityStatus === "function") {
        window.MuseAndroid.reportIdentityStatus(state, reason || "");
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
    try { localStorage.setItem("__muse_cached_quota_indo__", JSON.stringify(obj)); } catch (_) {}
    reportUsageStatus("berhasil", "sisa " + obj.remainingPercent + "%" +
      (obj.resetText ? ", " + obj.resetText.toLowerCase() : "") +
      (typeof obj.extraRemainingPercent === "number"
        ? ", bonus sisa " + obj.extraRemainingPercent + "%"
        : obj.bonusState === "kosong"
          ? ", akun ini tidak ada bonus topup di data subscription"
          : ", bonus belum kebaca dari data subscription"));
  }

  let lastUsageStatusKey = "";
  function reportUsageStatus(state, reason, force) {
    try {
      const key = state + "|" + (reason || "");
      if (!force && key === lastUsageStatusKey) return;
      lastUsageStatusKey = key;
      if (postBridge({ type: "usageStatus", state: state, reason: reason || "" })) return;
      if (window.MuseAndroid && typeof window.MuseAndroid.reportUsageStatus === "function") {
        window.MuseAndroid.reportUsageStatus(state, reason || "");
      }
    } catch (_) {}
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

  // Ekstraktor daftar repo/skill terpasang (indo.8). inspectNode
  // umum melewati kunci plugins/tools/connectors/apps/mcp
  // (SKIP_KEYS, buat keamanan email) sehingga daftar yang bersarang
  // di kunci itu tidak pernah terbaca — salah satu akar Repo kosong
  // di indo.7. Walker khusus ini menelusuri semua kunci kecuali
  // isi chat, dan mengambil array/map di bawah kunci berbau
  // skill/plugin/repo/tool/connector/app/extension.
  const INSTALLED_KEY_RE = /skill|plugin|repo|extension|connector|tool|app/i;
  const INSTALLED_SKIP_RE = /^(messages?|conversations?|turns|history|content|contents|prompt|prompts|choices|parts|examples|suggestions|tool_calls|toolCalls|delta|deltas|recipients|senders|emails|from|to|cc|bcc)$/i;
  function tambahInstalled(nama, ket) {
    if (typeof nama !== "string") return;
    const n = nama.trim();
    if (n.length < 2 || n.length > 80) return;
    const k = typeof ket === "string" && ket.trim()
      ? " — " + ket.trim().slice(0, 80) : "";
    if (!installedNames.has(n + k)) {
      installedNames.add(n + k);
      installedDiag[installedSource] =
        (installedDiag[installedSource] || 0) + 1;
    }
  }
  function extractInstalled(node, depth, seen) {
    if (!node || typeof node !== "object" || depth > 12) return;
    seen = seen || new Set();
    if (seen.has(node)) return;
    seen.add(node);
    if (Array.isArray(node)) {
      for (let i = 0; i < node.length && i < 200; i++) {
        extractInstalled(node[i], depth + 1, seen);
      }
      return;
    }
    for (const lk of Object.keys(node)) {
      if (INSTALLED_SKIP_RE.test(lk)) continue;
      const v = node[lk];
      if (INSTALLED_KEY_RE.test(lk) &&
          !/count|total|enabled|disabled|settings|config|url|icon/i.test(lk)) {
        const items = Array.isArray(v) ? v
          : (v && typeof v === "object" ? Object.values(v) : null);
        if (items) {
          for (const item of items.slice(0, 100)) {
            if (typeof item === "string") { tambahInstalled(item, ""); continue; }
            if (!item || typeof item !== "object") continue;
            tambahInstalled(
              item.name || item.title || item.label || item.displayName ||
              item.display_name || item.slug || item.command || item.repo ||
              item.repository || item.id,
              item.description || item.desc || item.subtitle);
          }
        }
      }
      if (v && typeof v === "object") extractInstalled(v, depth + 1, seen);
    }
  }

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
      } else if (typeof rawReset === "string" && rawReset.trim()) {
        const d = new Date(rawReset);
        if (!Number.isNaN(d.getTime())) {
          extra.resetText = "Reset " + d.getDate() + "/" + (d.getMonth() + 1);
        }
      }
      if (!extra.resetText && typeof s.statusSubtitle === "string" && s.statusSubtitle.trim()) {
        extra.resetText = s.statusSubtitle.trim().slice(0, 64);
      }
      // Bonus = topup di objek subscription (desktop upstream
      // mapMuseSub, MuseScripts.swift): field aslinya topupRowLabel,
      // topupRowValueLabel (label teks), topupBalance, topupTotal.
      // indo.6 cuma baca balance/total angka — akun yang bonusnya
      // cuma tampil sebagai label teks jadi "bonus belum kebaca"
      // terus (laporan HP 2026-12-20).
      // SEMANTIK LABEL (bukti screenshot HP indo.7 2026-12-20):
      // persen di topupRowValueLabel adalah persen SISA bonus,
      // BUKAN terpakai. Desktop mapMuseSub memperlakukannya
      // sebagai extraUsedPercent — itu kebalik: Zeta label 94%
      // tampil "Sisa 6%" bar merah penuh padahal bonus belum
      // kepake, Gamma label 100% tampil "Sisa 0%". Jadi default
      // persen label = sisa; hanya dibalik bila labelnya sendiri
      // eksplisit bilang terpakai/used.
      const topupLabelVal = [s.topupRowValueLabel, s.topup_row_value_label,
        node.topupRowValueLabel, node.topup_row_value_label]
        .find((v) => typeof v === "string" && v.trim());
      const adaFieldTopup = ["topupRowLabel", "topup_row_label",
        "topupRowValueLabel", "topup_row_value_label", "topupBalance",
        "topup_balance", "topupTotal", "topup_total"].some((k) =>
        k in s || k in node);
      if (topupLabelVal) {
        const mp = topupLabelVal.match(/(\d{1,3})\s*%/);
        const frac = topupLabelVal.match(/([\d.,]+)\s*\/\s*([\d.,]+)/);
        // Default persen/pecahan label = SISA (bukti HP indo.7).
        // Balik hanya bila label eksplisit menyebut terpakai dan
        // tidak menyebut sisa.
        const labelTerpakai =
          /terpakai|digunakan|kepake|used|已使用|使用/i.test(topupLabelVal) &&
          !/sisa|remaining|left|剩余/i.test(topupLabelVal);
        if (mp) {
          const pct = parseInt(mp[1], 10);
          extra.extraRemainingPercent = clampPct(
            labelTerpakai ? 100 - pct : pct);
        } else if (frac) {
          const a = parseFloat(frac[1].replace(",", "."));
          const b = parseFloat(frac[2].replace(",", "."));
          if (b > 0 && Number.isFinite(a)) {
            extra.extraRemainingPercent = clampPct(
              labelTerpakai ? 100 - (a / b) * 100 : (a / b) * 100);
          }
        }
        if (typeof extra.extraRemainingPercent === "number") {
          extra.bonusState = "ada";
        }
      }
      const bonusSumber = [s, u,
        (s.bonus && typeof s.bonus === "object") ? s.bonus : null,
        (s.topup && typeof s.topup === "object") ? s.topup : null,
        (s.extra && typeof s.extra === "object") ? s.extra : null,
        (u.bonus && typeof u.bonus === "object") ? u.bonus : null,
      ].filter(Boolean);
      for (const bs of bonusSumber) {
        if (typeof extra.extraRemainingPercent === "number") break;
        const bal = [bs.topupBalance, bs.topup_balance, bs.bonusBalance,
          bs.bonus_balance, bs.extraBalance, bs.extra_balance,
          bs.balance, bs.remaining, bs.remainingBalance, bs.remaining_balance]
          .find((v) => typeof v === "number" && Number.isFinite(v));
        const tot = [bs.topupTotal, bs.topup_total, bs.bonusTotal,
          bs.bonus_total, bs.extraTotal, bs.extra_total,
          bs.total, bs.limit, bs.granted, bs.grantedTotal, bs.granted_total]
          .find((v) => typeof v === "number" && Number.isFinite(v));
        if (typeof tot === "number" && tot > 0 && typeof bal === "number") {
          extra.extraRemainingPercent = clampPct((bal / tot) * 100);
          break;
        }
        const pctSisa = [bs.remainingPercent, bs.remaining_percent,
          bs.bonusRemainingPercent, bs.bonus_remaining_percent,
          bs.extraRemainingPercent, bs.extra_remaining_percent]
          .find((v) => typeof v === "number" && Number.isFinite(v));
        if (typeof pctSisa === "number") {
          extra.extraRemainingPercent = clampPct(pctSisa);
          break;
        }
        const pctPakai = [bs.percentUsed, bs.percent_used, bs.usedPercent,
          bs.used_percent].find((v) => typeof v === "number" && Number.isFinite(v));
        // percentUsed di objek bonus/topup saja (bukan usage utama s/u)
        if (bs !== s && bs !== u && typeof pctPakai === "number") {
          extra.extraRemainingPercent = clampPct(100 - pctPakai);
        }
      }
      if (typeof extra.extraRemainingPercent === "number") {
        extra.bonusState = "ada";
      } else if (!adaFieldTopup) {
        // Data subscription terbaca utuh tapi tidak ada field topup
        // sama sekali: akun ini memang tidak punya bonus, bukan
        // "belum kebaca" menggantung.
        extra.bonusState = "kosong";
      }
      if (u.state === "UNLIMITED") {
        reportUsage(0, extra);
      } else if (typeof rawPct === "number" && Number.isFinite(rawPct)) {
        reportUsage(rawPct, extra);
      } else if (typeof s.usageRowValueLabel === "string" &&
                 /\d{1,3}\s*%/.test(s.usageRowValueLabel)) {
        const mp = s.usageRowValueLabel.match(/(\d{1,3})\s*%/);
        const pctLabel = parseInt(mp[1], 10);
        reportUsage(/sisa|remaining/i.test(s.usageRowValueLabel) ? 100 - pctLabel : pctLabel, extra);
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
      for (const ak of ["avatarUrl", "profile_picture_url", "profilePictureUrl",
                        "photo_url", "photoUrl", "profile_image_url", "image_url"]) {
        if (typeof node[ak] === "string" && node[ak].startsWith("http")) {
          apiAvatarUrl = node[ak];
        }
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
    // Daftar repo/skill terpasang: walker khusus (indo.8), lihat
    // extractInstalled — tidak ke-skip SKIP_KEYS.
    if (depth === 0) extractInstalled(node, 0);
    if (installedNames.size && typeof kirimInstalled === "function") {
      kirimInstalled();
    }
    const keys = Object.keys(node);
    for (let i = 0; i < keys.length && i < 40; i++) {
      const k = keys[i];
      if (SKIP_KEYS.has(k)) continue;
      const v = node[k];
      if (v && typeof v === "object") inspectNode(v, depth + 1);
    }
  }

  const INSPECT_HINT_RE = /percent_used|percentUsed|quota_status|quotaStatus|usage_row_value_label|usageRowValueLabel|topup_balance|topupBalance|bonus_balance|bonusBalance|extra_balance|extraBalance|remaining_credits|credit_balance|out_of_credits|avatar_url|avatarUrl|profile_picture|photo_url|subscription|installed_skills|installedSkills|installed_plugins|installedPlugins|topupRowValueLabel|topup_row_value_label|"skills"|"plugins"/i;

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
    const avM = txt.match(/\\?"(?:avatar_url|avatarUrl|picture|profile_picture_url|profilePictureUrl|photo_url|photoUrl)\\?"\s*:\s*\\?"(https?:[^"\\]+)\\?"/);
    if (avM) apiAvatarUrl = avM[1].replace(/\\u0026/g, "&").replace(/\\\//g, "/");
  }

  // ---- Usage aktif (indo.5): porting jalur desktop upstream ----
  // Laporan HP 2026-12-19 malam: usage mingguan belum kebaca di sidebar
  // padahal avatar sudah tampil. Akar: bridge Android cuma PASIF
  // mengintip fetch/XHR halaman; data subscription tidak selalu lewat
  // fetch yang tertangkap (server action + WebSocket). Desktop upstream
  // AKTIF memanggil fetchSubscriptionAction lewat runtime TURBOPACK
  // (__museRefreshBackendQuota) + mengintip WebSocket. Itu yang
  // diporting di sini, hasil diarahkan ke reportUsage yang sama.
  let usageFetchedAt = 0;
  let usageInflight = false;
  let usageScriptsScanned = false;

  function scanTpChunk(chunk) {
    if (!Array.isArray(chunk)) return;
    if (window.__museSubActionId && window.__musePreloadModId && window.__museSubModId) return;
    for (let i = 0; i < chunk.length; i++) {
      const item = chunk[i];
      if (Array.isArray(item)) { scanTpChunk(item); continue; }
      if (typeof item === "function") {
        let src = "";
        try { src = Function.prototype.toString.call(item); } catch (_) { continue; }
        if (src.includes("fetchSubscriptionAction")) {
          const mAct = src.match(/createServerReference\)\("([0-9a-f]{32,64})"[^)]*"fetchSubscriptionAction"\)/);
          if (mAct) window.__museSubActionId = mAct[1];
          if (i > 0 && typeof chunk[i - 1] === "number") window.__museSubModId = chunk[i - 1];
        }
        if (src.includes("preloadHatchSettingsData")) {
          const mPre = src.match(/\.A\((\d+)\)\.then\(\(\{preloadHatchSettingsData\b/);
          if (mPre) window.__musePreloadModId = parseInt(mPre[1], 10);
        }
      }
    }
  }

  try {
    const tpArr = Array.isArray(globalThis.TURBOPACK) ? globalThis.TURBOPACK : [];
    try { tpArr.forEach(scanTpChunk); } catch (_) {}
    const origArrPush = Array.prototype.push;
    tpArr.push = function (...items) {
      try { items.forEach(scanTpChunk); } catch (_) {}
      return origArrPush.apply(this, items);
    };
    let tpRuntime = (!Array.isArray(globalThis.TURBOPACK) && globalThis.TURBOPACK)
      ? globalThis.TURBOPACK : null;
    if (tpRuntime && typeof tpRuntime.push === "function") {
      const origObjPush = tpRuntime.push.bind(tpRuntime);
      tpRuntime.push = function (...items) {
        try { items.forEach(scanTpChunk); } catch (_) {}
        return origObjPush(...items);
      };
    } else {
      Object.defineProperty(globalThis, "TURBOPACK", {
        configurable: true,
        enumerable: true,
        get() { return tpRuntime || tpArr; },
        set(val) {
          if (val && typeof val === "object" && !Array.isArray(val) &&
              typeof val.push === "function") {
            const origPush = val.push.bind(val);
            val.push = function (...items) {
              try { items.forEach(scanTpChunk); } catch (_) {}
              return origPush(...items);
            };
            tpRuntime = val;
            setTimeout(() => { refreshBackendQuota(false); }, 1200);
          } else {
            tpRuntime = val;
          }
        },
      });
    }
  } catch (_) {}

  function quotaBaruSaja() {
    return usageFetchedAt > 0 && Date.now() - usageFetchedAt < 90000;
  }

  async function refreshBackendQuota(force) {
    if (usageInflight) return;
    if (!force && quotaBaruSaja()) return;
    if (/\/login|\/auth|auth\.meta\.com/i.test(location.href)) {
      if (force) reportUsageStatus("gagal", "halaman login, usage belum bisa diambil", true);
      return;
    }
    const tpGlobal = globalThis.TURBOPACK;
    if (!tpGlobal || Array.isArray(tpGlobal) || typeof tpGlobal.push !== "function") {
      if (force) reportUsageStatus("gagal", "runtime halaman belum siap, coba lagi sebentar", true);
      return;
    }
    usageInflight = true;
    const sebelum = lastQuotaKey;
    try {
      if (!window.__museTp) {
        tpGlobal.push(["__muse_init__", 999999991, (ctx) => { window.__museTp = ctx; }]);
        tpGlobal.push(["__muse_run__", { otherChunks: [], runtimeModuleIds: [999999991] }]);
      }
      const tp = window.__museTp;
      if (!tp) throw new Error("runtime tidak menjawab");
      // indo.8: scan script jalan bila SALAH SATU id belum ketemu.
      // Syarat lama (dua-duanya kosong) membuat id modul preload
      // tidak pernah dicari bila modul subscription sudah ketemu
      // dari chunk — sumber settings Repo mati diam-diam.
      if ((!window.__museSubModId || !window.__musePreloadModId) && !usageScriptsScanned) {
        usageScriptsScanned = true;
        for (const sc of Array.from(document.querySelectorAll('script[src*="/_next/static/"]'))) {
          if (!sc.src) continue;
          try {
            const txt = await fetch(sc.src, { cache: "force-cache" }).then((r) => r.text());
            const mPre = txt.match(/\.A\((\d+)\)\.then\(\(\{preloadHatchSettingsData\b/);
            if (mPre) window.__musePreloadModId = parseInt(mPre[1], 10);
            const mAct = txt.match(/createServerReference\)\("([0-9a-f]{32,64})"[^)]*"fetchSubscriptionAction"\)/);
            if (mAct) window.__museSubActionId = mAct[1];
            if (window.__musePreloadModId && window.__museSubActionId) break;
          } catch (_) {}
        }
      }
      if (!window.__museSubModId && window.__musePreloadModId && typeof tp.A === "function") {
        await tp.A(window.__musePreloadModId).catch(() => {});
      }
      if (window.__museSubModId && typeof tp.i === "function") {
        const mod = tp.i(window.__museSubModId);
        const fn = mod && (mod.f || mod.default ||
          Object.values(mod).find((x) => typeof x === "function"));
        if (typeof fn === "function") {
          const res = await fn({ includeAgreement: true });
          inspectNode(res, 0);
          if (lastQuotaKey !== sebelum) { usageFetchedAt = Date.now(); return; }
        }
      }
      let callServerFn = null;
      if (tp.c && typeof tp.c.values === "function") {
        for (const m of tp.c.values()) {
          if (m && m.exports && typeof m.exports.callServer === "function") {
            callServerFn = m.exports.callServer;
            break;
          }
        }
      }
      const aid = window.__museSubActionId || "40e0249eeae158685b6a8d0c3b203f53dd4f2c7d63";
      if (callServerFn && aid) {
        const res = await callServerFn(aid, [{ includeAgreement: true }]);
        inspectNode(res, 0);
        if (lastQuotaKey !== sebelum) { usageFetchedAt = Date.now(); return; }
      }
      reportUsageStatus("gagal",
        "server action subscription tidak mengembalikan usage", force);
    } catch (err) {
      const msg = String((err && (err.message || err)) || err).slice(0, 100);
      reportUsageStatus("gagal", "ambil usage gagal: " + msg, force);
    } finally {
      usageInflight = false;
    }
  }

  window.__museAmbilUsagePaksa = function () {
    usageFetchedAt = 0;
    reportUsageStatus("mencoba", "mengambil usage mingguan akun aktif", true);
    try {
      const cache = localStorage.getItem("__muse_cached_quota_indo__");
      if (cache) {
        const obj = JSON.parse(cache);
        if (obj && typeof obj.remainingPercent === "number") reportQuotaSafe(obj);
      }
    } catch (_) {}
    refreshBackendQuota(true);
    maybeAuthCheck(false);
    return "ok";
  };

  // Intersepsi WebSocket pola desktop: usage bisa datang lewat WS.
  try {
    const OrigWS = window.WebSocket;
    if (typeof OrigWS === "function") {
      const WS_QUOTA_RE = /percent_used|percentUsed|quota_status|quotaStatus|usage_row_value_label|usageRowValueLabel|topup_balance|topupBalance|remaining_credits|credit_balance|out_of_credits/;
      let lastWsInspectAt = 0;
      window.WebSocket = new Proxy(OrigWS, {
        construct(target, args, newTarget) {
          const ws = Reflect.construct(target, args, newTarget);
          ws.addEventListener("message", (ev) => {
            const data = ev.data;
            if (typeof data !== "string" || data.length < 16 || data.length > 120000) return;
            const now = Date.now();
            if (now - lastWsInspectAt < 3000) return;
            if (WS_QUOTA_RE.test(data)) {
              lastWsInspectAt = now;
              inspectText(data);
            }
          });
          return ws;
        },
      });
    }
  } catch (_) {}

  // ---- Avatar/profil (indo.3) ----
  // Laporan HP 2026-12-19 malam: profil tetap tidak keambil di indo.2.
  // Akar paling mungkin dari kode: avatar Muse adalah elemen VIDEO
  // animasi (hatch avatar), sedangkan probe indo.2 hanya mencari <img>;
  // ditambah gerbang isVisible + ambang skor <4, gerbang isLogin di
  // scanPage, dan apiAvatarUrl yang kalau fetch-nya gagal tidak pernah
  // jatuh ke kandidat DOM. Sekarang porting extractLiveAvatar desktop
  // upstream (video+img, canvas 72px, cek piksel terlihat, poster/blob)
  // + kandidat skor pola v1.3.4 TANPA ambang + rantai fallback
  // API -> DOM -> meta og:image -> __next_f/localStorage, fetch ->
  // FileReader langsung (pola v1.3.4 yang terbukti di HP), dan status
  // jujur berhasil/gagal + sebab dilaporkan ke aplikasi.
  function canvasDariElemen(el) {
    try {
      const isVideo = el.tagName === "VIDEO";
      const sw = isVideo ? el.videoWidth : el.naturalWidth;
      const sh = isVideo ? el.videoHeight : el.naturalHeight;
      if (!sw || !sh) return "";
      const size = 128;
      const c = document.createElement("canvas");
      c.width = size; c.height = size;
      const g = c.getContext("2d");
      if (!g) return "";
      const sisi = Math.min(sw, sh);
      g.drawImage(el, (sw - sisi) / 2, (sh - sisi) / 2, sisi, sisi, 0, 0, size, size);
      try {
        const px = g.getImageData(0, 0, size, size).data;
        let terlihat = 0;
        for (let i = 3; i < px.length; i += 64) {
          if (px[i] > 12) { terlihat++; if (terlihat >= 4) break; }
        }
        if (terlihat < 4) return "";
      } catch (_) {}
      let d = c.toDataURL("image/jpeg", 0.85);
      if (!d || d.indexOf("data:image/") !== 0 || d.length < 32) d = c.toDataURL("image/png");
      return (d && d.indexOf("data:image/") === 0 && d.length <= 190000) ? d : "";
    } catch (_) { return ""; }
  }

  function extractLiveAvatar() {
    const selectors = [
      '[data-hatch-media-owner="avatar-layer"]',
      '[data-hatch-avatar-host]:not([data-hatch-avatar-host-hidden="true"]) video',
      '[data-hatch-avatar-host]:not([data-hatch-avatar-host-hidden="true"]) img',
      '[data-hatch-avatar-host] video',
      '[data-hatch-avatar-host] img',
      '[data-hatch-avatar-media-static] video',
      '[data-hatch-avatar-media-static] img',
      '[class*="hatch-avatar"] video',
      '[class*="hatch-avatar"] img',
      '[data-avatar-parity-side] img',
      '[data-testid*="avatar" i] img',
      'header [class*="avatar" i] img',
      'nav [class*="avatar" i] img',
      'button[aria-label*="Profile" i] img',
      'button[aria-label*="Account" i] img',
      'button[aria-label*="Profil" i] img',
      'button[aria-label*="Akun" i] img',
      'img[src^="blob:"]',
      '[class*="avatar" i] img',
    ];
    for (const sel of selectors) {
      let list;
      try { list = document.querySelectorAll(sel); } catch (_) { continue; }
      for (const el of list) {
        try {
          if (el.closest && el.closest(".landing-rebus-avatar-slot")) continue;
          const r = el.getBoundingClientRect();
          const isHatch = sel.indexOf("hatch") >= 0;
          if (!isHatch && (r.width < 16 || r.height < 16 || r.width > 520 ||
              Math.abs(r.width - r.height) > 64)) continue;
          if (isHatch && r.width > 520) continue;
          // Elemen layer bisa membungkus video/img di dalamnya.
          let target = el;
          if (el.tagName !== "VIDEO" && el.tagName !== "IMG") {
            target = el.querySelector("video, img");
            if (!target) continue;
          }
          if (target.tagName === "VIDEO" && target.readyState >= 2 && target.videoWidth > 0) {
            const d = canvasDariElemen(target);
            if (d) return { dataUrl: d, sumber: "video avatar halaman" };
            if (target.poster) return { src: target.poster, el: target, sumber: "poster video avatar" };
            continue;
          }
          if (target.tagName === "IMG" && target.complete && target.naturalWidth > 0) {
            const d = canvasDariElemen(target);
            if (d) return { dataUrl: d, sumber: "gambar avatar halaman" };
            const src = target.currentSrc || target.src || "";
            if (src) return { src: src, el: target, sumber: "gambar avatar halaman" };
          }
        } catch (_) {}
      }
    }
    return null;
  }

  function findAvatarCandidate() {
    const kandidat = [];
    function nilai(el, src) {
      if (!src) return;
      const rendah = String(src).toLowerCase();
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
    const vids = document.querySelectorAll("video");
    for (let v = 0; v < vids.length; v++) {
      const vd = vids[v];
      nilai(vd, vd.currentSrc || vd.src || vd.poster || "video");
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
    // Tanpa ambang skor (pola v1.3.4 yang terbukti): kandidat terbaik
    // selalu dicoba; ambang <4 di indo.2 ikut membuang avatar asli.
    return kandidat[0];
  }

  function urlAvatarDariStorage() {
    try {
      const meta = document.querySelector(
        'meta[property="og:image"], meta[name="twitter:image"], meta[name="twitter:image:src"]');
      const mc = meta && meta.getAttribute("content");
      if (mc && /^https?:/.test(mc) && /avatar|profile|foto/i.test(mc)) return mc;
    } catch (_) {}
    try {
      if (Array.isArray(self.__next_f)) {
        for (let i = 0; i < self.__next_f.length && i < 200; i++) {
          const e = self.__next_f[i];
          const s = Array.isArray(e) && typeof e[1] === "string" ? e[1]
            : (typeof e === "string" ? e : "");
          if (!s || s.length > 400000) continue;
          const m = s.match(/\\?"(?:avatar_url|avatarUrl|picture|profile_picture_url|profilePictureUrl|photo_url|photoUrl)\\?"\s*:\s*\\?"(https?:[^"\\]+)\\?"/);
          if (m) return m[1].replace(/\\u0026/g, "&").replace(/\\\//g, "/");
        }
      }
    } catch (_) {}
    try {
      for (const store of [localStorage, sessionStorage]) {
        for (let i = 0; i < store.length && i < 200; i++) {
          const k = store.key(i) || "";
          if (!/avatar|profile|picture|foto/i.test(k)) continue;
          const v = store.getItem(k) || "";
          const m = v.match(/https?:\/\/[^\s"'\\]+/);
          if (m) return m[0];
          if (v.indexOf("data:image/") === 0 && v.length <= 190000) return v;
        }
      }
    } catch (_) {}
    return "";
  }

  function ambilSrcJadiDataUrl(src, el, cb) {
    if (!src) { cb(""); return; }
    if (src.indexOf("data:image") === 0) { cb(src.length <= 190000 ? src : ""); return; }
    if (el && (el.tagName === "VIDEO" || el.tagName === "IMG")) {
      const d0 = canvasDariElemen(el);
      if (d0) { cb(d0); return; }
    }
    const viaCanvas = function () {
      const muat = new Image();
      muat.crossOrigin = "anonymous";
      muat.onload = function () { cb(canvasDariElemen(muat)); };
      muat.onerror = function () {
        if (el && el.tagName === "IMG") cb(canvasDariElemen(el));
        else cb("");
      };
      muat.src = src;
    };
    // Pola v1.3.4: fetch -> FileReader langsung, tanpa decode canvas dulu.
    fetch(src, { credentials: "include" })
      .then(function (r) { if (!r.ok) throw 0; return r.blob(); })
      .then(function (b) {
        if (!b || b.size === 0 || b.size > 140000) { viaCanvas(); return; }
        const fr = new FileReader();
        fr.onload = function () {
          const d = String(fr.result || "");
          if (d.indexOf("data:image/") === 0) cb(d);
          else viaCanvas();
        };
        fr.onerror = function () { viaCanvas(); };
        fr.readAsDataURL(b);
      })
      .catch(function () { viaCanvas(); });
  }

  function tryAvatar(force) {
    const now = Date.now();
    if (avatarBusy) return;
    if (!force && avatarDoneAt && now - avatarDoneAt < 300000) return;
    if (!force && now - avatarLastTry < 8000) return;
    avatarLastTry = now;
    avatarBusy = true;
    const alasan = [];
    const antrean = [];
    try {
      const live = extractLiveAvatar();
      if (live && live.dataUrl) antrean.push({ dataUrl: live.dataUrl, sumber: live.sumber });
      else if (live && live.src) antrean.push({ src: live.src, el: live.el, sumber: live.sumber });
      else alasan.push("elemen avatar halaman tidak ketemu");
    } catch (_) { alasan.push("probe elemen avatar error"); }
    if (apiAvatarUrl) antrean.push({ src: apiAvatarUrl, el: null, sumber: "API halaman" });
    try {
      const cand = findAvatarCandidate();
      if (cand && cand.src && cand.src !== apiAvatarUrl) {
        antrean.push({ src: cand.src, el: cand.el, sumber: "kandidat gambar halaman" });
      } else if (!cand) alasan.push("kandidat gambar tidak ada");
    } catch (_) { alasan.push("probe kandidat error"); }
    try {
      const dariStorage = urlAvatarDariStorage();
      if (dariStorage && dariStorage !== apiAvatarUrl) {
        antrean.push({ src: dariStorage, el: null, sumber: "meta/storage halaman" });
      }
    } catch (_) {}
    let idx = 0;
    const lanjut = function () {
      if (idx >= antrean.length) {
        avatarBusy = false;
        if (apiEmail) reportIdentitySafe("");
        reportIdentityStatus("gagal",
          alasan.join("; ") || "semua jalur avatar gagal diambil", !!force);
        return;
      }
      const item = antrean[idx++];
      const selesai = function (dataUrl) {
        if (dataUrl && dataUrl.indexOf("data:image/") === 0) {
          avatarBusy = false;
          avatarDoneAt = Date.now();
          lastIdentityKey = "";
          reportIdentitySafe(dataUrl);
          reportIdentityStatus("berhasil", item.sumber, !!force);
        } else {
          alasan.push(item.sumber + " gagal diambil");
          lanjut();
        }
      };
      if (item.dataUrl) selesai(item.dataUrl);
      else ambilSrcJadiDataUrl(item.src, item.el, selesai);
    };
    lanjut();
  }

  // Tombol manual "Ambil ulang profil" di Pengaturan memanggil ini.
  window.__museAmbilProfilPaksa = function () {
    avatarDoneAt = 0;
    avatarLastTry = 0;
    reportIdentityStatus("mencoba", "diminta manual dari Pengaturan", true);
    tryAvatar(true);
    return "ok";
  };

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

  // ---- Scrape daftar repo/skill terpasang per akun (indo.6) ----
  // Permintaan Baginda Raja 2026-12-20: menu Repo meng-scrape daftar
  // repo/skill dari halaman tiap akun agent, dikelompokkan per akun.
  // Sumber: (1) data API halaman (inspectNode -> installedNames),
  // (2) DOM yang tampil: tautan GitHub di sidebar/nav + daftar di bawah
  // judul Skill/Plugin/Repo. Kosong = status jujur, isi tidak dikarang.
  let lastInstalledStatusKey = "";
  let installedScanLastAt = 0;
  function reportInstalledStatus(state, reason) {
    try {
      const key = state + "|" + (reason || "");
      if (key === lastInstalledStatusKey) return;
      lastInstalledStatusKey = key;
      postBridge({ type: "installedStatus", state: state, reason: reason || "" });
    } catch (_) {}
  }
  function kirimInstalled() {
    if (!installedNames.size) return false;
    const daftar = Array.from(installedNames).slice(0, 100);
    const key = daftar.join("|");
    if (key !== lastInstalledKey) {
      lastInstalledKey = key;
      postBridge({ type: "installed", items: daftar });
    }
    reportInstalledStatus("berhasil",
      daftar.length + " repo/skill terbaca — " + diagInstalledText());
    return true;
  }
  function scrapeInstalledDom() {
    const sebelumDom = installedNames.size;
    try {
      // Tautan GitHub yang tampil di sidebar/nav/aside halaman akun ini
      const wadahNav = document.querySelectorAll(
        'nav, aside, [role="navigation"], [class*="sidebar" i], [class*="drawer" i]');
      wadahNav.forEach((w) => {
        w.querySelectorAll('a[href*="github.com/"]').forEach((a) => {
          if (!isVisible(a)) return;
          const m = (a.href || "").match(/github\.com\/([\w.-]+)\/([\w.-]+)/i);
          if (m && !/^(login|join|settings|features|about|pricing)$/i.test(m[1])) {
            installedNames.add(m[1] + "/" + m[2].replace(/\.git$/, ""));
          }
        });
      });
      // Daftar item di bawah judul Skill/Plugin/Repo/Extension yang tampil
      const judulRe = /^(skills?|plugins?|repos?|repositories|extensions?|installed|terpasang)$/i;
      document.querySelectorAll("h1,h2,h3,h4,[role='heading']").forEach((h) => {
        if (!isVisible(h)) return;
        const ht = (h.innerText || h.textContent || "").trim();
        if (!judulRe.test(ht)) return;
        let wadah = h.parentElement;
        for (let d = 0; d < 3 && wadah; d++) {
          const item = wadah.querySelectorAll(
            'li, [role="listitem"], a[href], button');
          let ketemu = 0;
          item.forEach((el) => {
            if (el === h || !isVisible(el)) return;
            const t = (el.innerText || el.textContent || "").trim()
              .split("\n")[0].trim();
            if (t.length >= 2 && t.length <= 80 && !judulRe.test(t) &&
                !/^(tambah|add|baru|new|lihat|see|semua|all|atur|manage|pengaturan|settings)$/i.test(t)) {
              installedNames.add(t);
              ketemu++;
            }
          });
          if (ketemu) break;
          wadah = wadah.parentElement;
        }
      });
      // Elemen berlabel skill/plugin/repo (data-testid / aria-label)
      document.querySelectorAll(
        '[data-testid*="skill" i], [data-testid*="plugin" i]').forEach((el) => {
        if (!isVisible(el)) return;
        const t = ((el.getAttribute("aria-label") || el.innerText ||
          el.textContent || "").trim()).split("\n")[0].trim();
        if (t.length >= 2 && t.length <= 80) installedNames.add(t);
      });
    } catch (_) {}
    installedDiag.dom = installedNames.size - sebelumDom;
  }
  function diagInstalledText() {
    const d = installedDiag;
    return "diag: api " + d.api + ", settings " + d.settings +
      ", rute " + d.rute + ", action " + d.action + ", flight " +
      d.flight + ", dom " + d.dom +
      "; preload: " + d.preload +
      (d.ruteStatus ? "; rute: " + d.ruteStatus : "") +
      (d.actions.length ? "; action ketemu: " + d.actions.slice(0, 6).join(", ") : "; action skill/plugin tidak ketemu") +
      (d.catatan ? "; " + d.catatan : "");
  }
  // Sumber nyata indo.7: desktop upstream TIDAK punya fitur daftar
  // skill (dicek MuseScripts.swift + group-engine: tidak ada), jadi
  // indo.6 murni tebakan DOM dan gagal di HP. Jalur yang benar-benar
  // ada di halaman Muse: (1) preloadHatchSettingsData() — data
  // settings akun yang sama yang dipakai desktop buat email/profil,
  // (2) server action halaman bernama *Skill*/*Plugin*/*Repo* yang
  // ditemukan dari chunk TURBOPACK (pola createServerReference yang
  // sama dengan fetchSubscriptionAction), dipanggil fetch/get-nya,
  // (3) data flight __next_f di script inline. Semua hasil masuk
  // inspectNode yang sama; diagnostik mencatat sumber + jumlahnya.
  let installedActiveAt = 0;
  let installedActiveInflight = false;
  async function fetchInstalledActive() {
    if (installedActiveInflight) return;
    // Kosong = coba lagi 30 detik lagi; sudah dapat = 2 menit.
    const jeda = installedNames.size ? 120000 : 30000;
    if (Date.now() - installedActiveAt < jeda) return;
    if (/\/login|\/auth|auth\.meta\.com/i.test(location.href)) return;
    const tpGlobal = globalThis.TURBOPACK;
    if (!tpGlobal || Array.isArray(tpGlobal) || typeof tpGlobal.push !== "function") {
      installedDiag.catatan = "runtime TURBOPACK belum siap";
      return;
    }
    installedActiveInflight = true;
    installedActiveAt = Date.now();
    const reAct = /createServerReference\)\("([0-9a-f]{32,64})"[^)]*"((?:fetch|get|list|load)[A-Za-z0-9_]*(?:Skill|Plugin|Repo|Extension|Connector|Tool|App)[A-Za-z0-9_]*Action)"/g;
    const kumpulAction = (txt) => {
      let m;
      reAct.lastIndex = 0;
      while ((m = reAct.exec(txt)) !== null) {
        if (!window.__museSkillActions.some((a) => a.id === m[1])) {
          window.__museSkillActions.push({ id: m[1], name: m[2] });
        }
      }
      const mPre = txt.match(/\.A\((\d+)\)\.then\(\(\{preloadHatchSettingsData\b/);
      if (mPre && !window.__musePreloadModId) {
        window.__musePreloadModId = parseInt(mPre[1], 10);
      }
    };
    try {
      if (!window.__museTp) {
        tpGlobal.push(["__muse_init__", 999999991, (ctx) => { window.__museTp = ctx; }]);
        tpGlobal.push(["__muse_run__", { otherChunks: [], runtimeModuleIds: [999999991] }]);
      }
      const tp = window.__museTp;
      if (!tp) { installedDiag.catatan = "runtime tidak menjawab"; return; }
      if (!window.__museSkillActions) window.__museSkillActions = [];

      // (1) Chunk rute saat ini: cari action skill + id modul preload.
      if (!window.__museSkillChunkScanned) {
        window.__museSkillChunkScanned = true;
        for (const sc of Array.from(
            document.querySelectorAll('script[src*="/_next/static/"]')).slice(0, 40)) {
          if (!sc.src) continue;
          try {
            kumpulAction(await fetch(sc.src, { cache: "force-cache" })
              .then((r) => r.text()));
          } catch (_) {}
        }
      }

      // (2) Data settings akun via preloadHatchSettingsData (jalur
      // desktop, MuseScripts.swift __museRefreshIdentity).
      installedDiag.preload = window.__musePreloadModId
        ? "modul " + window.__musePreloadModId : "modul tidak ketemu";
      if (window.__musePreloadModId && typeof tp.A === "function") {
        try {
          const preMod = await tp.A(window.__musePreloadModId).catch(() => null);
          if (preMod && typeof preMod.preloadHatchSettingsData === "function") {
            const preRes = await Promise.resolve(
              preMod.preloadHatchSettingsData()).catch((e) => {
                installedDiag.preload = "error: " +
                  String((e && e.message) || e).slice(0, 60);
                return null;
              });
            if (preRes && typeof preRes === "object") {
              installedDiag.preload = "ok, kunci: " +
                Object.keys(preRes).slice(0, 8).join(",");
              installedSource = "settings";
              extractInstalled(preRes, 0);
              inspectNode(preRes, 0);
              installedSource = "api";
            } else if (preRes != null) {
              installedDiag.preload = "balik " + typeof preRes;
            } else if (!installedDiag.preload.startsWith("error")) {
              installedDiag.preload = "balik kosong (cuma pemanasan cache)";
            }
          } else {
            installedDiag.preload = "fungsi tidak ada di modul";
          }
        } catch (_) {}
      }

      // (3) Rute /tools, /apps, /settings (rute dikenal desktop
      // upstream): daftar skill/plugin kemungkinan hanya dimuat di
      // chunk rute itu, bukan di halaman chat. Ambil flight RSC +
      // HTML-nya, inspect, dan kumpulkan action dari chunk-nya.
      if (!installedNames.size && !window.__museSkillRouteScanned) {
        window.__museSkillRouteScanned = true;
        const statusRute = [];
        for (const rute of ["/tools", "/apps", "/settings"]) {
          try {
            const r = await fetch(rute, {
              credentials: "include", cache: "no-store",
              headers: { RSC: "1", "Next-Router-Prefetch": "1" },
            });
            const txt = await r.text();
            statusRute.push(rute + " " + r.status + "/" + txt.length);
            if (r.ok && txt.length > 40) {
              installedSource = "rute";
              inspectText(txt.slice(0, 400000));
              installedSource = "api";
              const chunkUrls = Array.from(new Set(
                (txt.match(/\/_next\/static\/[^\s"'\\]+\.js/g) || [])
                  .slice(0, 30)));
              for (const cu of chunkUrls) {
                try {
                  kumpulAction(await fetch(cu, { cache: "force-cache" })
                    .then((x) => x.text()));
                } catch (_) {}
              }
            }
          } catch (e) {
            statusRute.push(rute + " gagal");
          }
          if (installedNames.size) break;
        }
        installedDiag.ruteStatus = statusRute.join(", ");
      }
      installedDiag.actions = window.__museSkillActions.map((a) => a.name);

      // (4) Panggil server action skill/plugin yang ketemu, pola
      // callServer yang sama dengan fetchSubscriptionAction.
      if (!installedNames.size && window.__museSkillActions.length &&
          tp.c && typeof tp.c.values === "function") {
        let callServerFn = null;
        for (const m of tp.c.values()) {
          if (m && m.exports && typeof m.exports.callServer === "function") {
            callServerFn = m.exports.callServer;
            break;
          }
        }
        if (callServerFn) {
          for (const act of window.__museSkillActions.slice(0, 8)) {
            for (const args of [[], [{}]]) {
              try {
                const res = await callServerFn(act.id, args);
                installedSource = "action";
                if (res && typeof res === "object") extractInstalled(res, 0);
                inspectNode(res, 0);
                installedSource = "api";
                break;
              } catch (_) {}
            }
            if (installedNames.size) break;
          }
        } else {
          installedDiag.catatan = "callServer tidak ketemu di runtime";
        }
      }

      // (5) Flight data inline halaman saat ini.
      try {
        installedSource = "flight";
        document.querySelectorAll("script:not([src])").forEach((sc) => {
          const t = sc.textContent || "";
          if (t.length > 40 && t.length < 400000 &&
              /skill|plugin/i.test(t)) inspectText(t);
        });
        installedSource = "api";
      } catch (_) {}

      if (!kirimInstalled()) {
        reportInstalledStatus("gagal",
          "belum kebaca dari settings/rute/action/flight/DOM — " +
          diagInstalledText());
      }
    } catch (e) {
      installedDiag.catatan = "error: " +
        String((e && e.message) || e).slice(0, 80);
    } finally {
      installedActiveInflight = false;
    }
  }
  function scanInstalled(isLogin) {
    const now = Date.now();
    if (now - installedScanLastAt < 15000) return;
    installedScanLastAt = now;
    if (isLogin) {
      reportInstalledStatus("gagal",
        "belum kebaca, akun belum login — buka akunnya dulu");
      return;
    }
    scrapeInstalledDom();
    fetchInstalledActive();
    if (!kirimInstalled()) {
      reportInstalledStatus("gagal",
        "belum kebaca, lagi ambil dari settings/action halaman — " +
        diagInstalledText());
    }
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
        maybeAuthCheck(isLogin);
        refreshBackendQuota(false);
      }
      scanInstalled(isLogin);
      // Avatar dicoba walau heuristik login ragu (indo.2: gerbang ini
      // bisa mematikan probe selamanya); hanya halaman login/auth asli
      // yang dilewati.
      if (!/\/login|\/auth|auth\.meta\.com/i.test(location.href)) {
        tryAvatar(false);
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
