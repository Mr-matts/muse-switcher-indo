#!/usr/bin/env python3
"""Patch avatar + usage sidebar untuk Muse Switcher lucaisgrowing versi Indo.

Laporan Baginda Raja 2026-12-19: foto avatar sidebar kiri dan data usage
tidak keambil. Akar masalah di source Android upstream v1.9.1:
- Avatar: tidak ada pengambilan foto sama sekali, sidebar cuma huruf inisial
  berwarna (desktop punya avatarUrl, Android tidak diporting).
- Usage: bridge cuma mengintip fetch URL usage/quota/limit/billing/plan
  ber-JSON dengan regex percent_used, dan disuntik sesudah onPageFinished.
  Data usage asli datang dari server action subscription
  (subscription.usage.percentUsed) di awal muat halaman, jadi kelewat.

Patch ini (idempoten, jalankan sesudah checkout tag + sebelum/sesudah
terjemahan, dua-duanya bisa):
1. muse_bridge.js ditulis ulang: intersepsi fetch/XHR sejak document-start,
   inspeksi JSON/RSC subscription (percentUsed, quotaStatus, resetsAt,
   topup, remaining_credits), avatar_url/picture + email dari API,
   probe avatar DOM (selector hatch-avatar + skor kandidat <img>/
   background-image pola Muse Switcher kita v1.3.4), DOM usage
   multibahasa (terpakai/sisa/reset/used/remaining), cek berkala
   /api/auth/check pola desktop upstream.
2. Bridge Kotlin menerima pesan identity (avatar data URL + email),
   batas pesan dinaikkan khusus avatar.
3. AccountRecord.avatarUrl, sidebar menampilkan foto (fallback inisial).
4. Bridge disuntik juga di document-start (addDocumentStartJavaScript)
   supaya fetch awal halaman tertangkap; suntikan onPageFinished tetap
   sebagai cadangan (guard di JS mencegah dobel).
"""
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent / "repo"
KT = ROOT / "android/app/src/main/java/org/museswitcher/android"

BRIDGE_JS = r'''(function () {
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
      (obj.resetText ? ", " + obj.resetText.toLowerCase() : ""));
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
      const topupBal = typeof s.topupBalance === "number" ? s.topupBalance : s.topup_balance;
      const topupTot = typeof s.topupTotal === "number" ? s.topupTotal : s.topup_total;
      if (typeof topupTot === "number" && topupTot > 0 && typeof topupBal === "number") {
        extra.extraRemainingPercent = clampPct((topupBal / topupTot) * 100);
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

  const INSPECT_HINT_RE = /percent_used|percentUsed|quota_status|quotaStatus|usage_row_value_label|usageRowValueLabel|topup_balance|topupBalance|remaining_credits|credit_balance|out_of_credits|avatar_url|avatarUrl|profile_picture|photo_url|subscription|installed_skills|installedSkills|installed_plugins|installedPlugins/i;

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
      if (!window.__museSubModId && !window.__musePreloadModId && !usageScriptsScanned) {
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
'''

REPO_MENU_KT = '''package org.museswitcher.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.museswitcher.android.data.AccountRecord

/**
 * Menu Repo (permintaan Baginda Raja 2026-12-19): daftar repo/skill/plugin
 * yang terpasang + kirim perintah Install/Clone repo ke agent terpilih.
 *
 * Daftar terpasang diambil dari data yang benar-benar terbaca: koleksi
 * skill/plugin backup desktop yang tersimpan di aplikasi, dan daftar yang
 * terbaca bridge dari halaman Muse akun terpilih. Bila keduanya kosong,
 * tampil keadaan kosong apa adanya — daftar tidak dikarang.
 */
@Composable
fun RepoMenuDialog(
    accounts: List<AccountRecord>,
    activeAccountId: String?,
    installedFromBackup: List<String>,
    onDismiss: () -> Unit,
    onSend: (AccountRecord, String) -> Unit,
) {
    var link by remember { mutableStateOf("") }
    var perintah by remember { mutableStateOf("Install") }
    var selectedId by remember {
        mutableStateOf(activeAccountId ?: accounts.firstOrNull()?.id)
    }
    val selected = accounts.firstOrNull { it.id == selectedId } ?: accounts.firstOrNull()
    val terpasang = remember(selected?.id, selected?.installedItems, installedFromBackup) {
        ((selected?.installedItems ?: emptyList()) + installedFromBackup).distinct()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Repo") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Repo/skill terpasang",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                if (terpasang.isEmpty()) {
                    Text(
                        text = "Belum ada daftar terpasang yang terbaca dari akun ini. " +
                            "Daftar muncul bila halaman Muse menyediakan datanya atau " +
                            "backup desktop berisi skill/plugin diimpor ke aplikasi ini.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(terpasang) { item ->
                            Text(
                                text = "• $item",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Text(
                    text = "Kirim repo ke agent",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("Link repo") },
                    placeholder = { Text("Tempel link GitHub di sini") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Agent tujuan",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                if (accounts.isEmpty()) {
                    Text(
                        text = "Belum ada akun/agent. Tambah akun dulu di sidebar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 132.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(accounts, key = { it.id }) { acc ->
                            FilterChip(
                                selected = acc.id == selected?.id,
                                onClick = { selectedId = acc.id },
                                label = { Text(acc.alias) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = perintah == "Install",
                        onClick = { perintah = "Install" },
                        label = { Text("Install") },
                    )
                    FilterChip(
                        selected = perintah == "Clone",
                        onClick = { perintah = "Clone" },
                        label = { Text("Clone") },
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selected != null && link.trim().isNotEmpty(),
                onClick = {
                    val acc = selected ?: return@Button
                    onSend(acc, "$perintah repo ini: ${link.trim()}")
                },
            ) {
                Text("Kirim ke agent")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        },
    )
}
'''

GRUP_MENU_KT = '''package org.museswitcher.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.museswitcher.android.data.AccountRecord
import org.museswitcher.android.data.GroupRecord

/**
 * Sistem grup ala Diehao (permintaan Baginda Raja 2026-12-19), versi simpel:
 * buat grup, pilih anggota dari akun yang ada, satu pesan disiarkan ke tiap
 * anggota satu-satu, balasan tiap agent masuk transkrip berlabel nama akun.
 */
@Composable
fun GrupMenuDialog(
    accounts: List<AccountRecord>,
    groups: List<GroupRecord>,
    sending: Boolean,
    onDismiss: () -> Unit,
    onCreateGroup: (String, List<String>) -> Unit,
    onDeleteGroup: (GroupRecord) -> Unit,
    onSendGroupMessage: (GroupRecord, String) -> Unit,
    onOpenAccount: (AccountRecord) -> Unit,
) {
    var openGroupId by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newMembers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var draft by remember { mutableStateOf("") }
    val openGroup = groups.firstOrNull { it.id == openGroupId }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(openGroup?.name ?: "Grup") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                when {
                    creating -> {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("Nama grup") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Anggota grup",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp),
                        ) {
                            items(accounts, key = { it.id }) { acc ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = acc.id in newMembers,
                                        onCheckedChange = { checked ->
                                            newMembers = if (checked) {
                                                newMembers + acc.id
                                            } else {
                                                newMembers - acc.id
                                            }
                                        },
                                    )
                                    Text(acc.alias, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = newName.trim().isNotEmpty() && newMembers.isNotEmpty(),
                                onClick = {
                                    onCreateGroup(newName.trim(), newMembers.toList())
                                    creating = false
                                    newName = ""
                                    newMembers = emptySet()
                                },
                            ) { Text("Buat grup") }
                            OutlinedButton(onClick = { creating = false }) { Text("Batal") }
                        }
                    }

                    openGroup != null -> {
                        val memberNames = accounts
                            .filter { it.id in openGroup.memberIds }
                            .joinToString(", ") { it.alias }
                        Text(
                            text = "Anggota: $memberNames",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        if (openGroup.messages.isEmpty()) {
                            Text(
                                text = "Belum ada pesan. Kirim satu pesan, disiarkan ke semua anggota.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 300.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(openGroup.messages) { msg ->
                                    Column {
                                        Text(
                                            text = msg.from,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Text(msg.text, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            label = { Text("Pesan untuk grup") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !sending && draft.trim().isNotEmpty(),
                                onClick = {
                                    onSendGroupMessage(openGroup, draft.trim())
                                    draft = ""
                                },
                            ) { Text(if (sending) "Mengirim…" else "Kirim ke grup") }
                            OutlinedButton(onClick = { openGroupId = null }) { Text("Kembali") }
                        }
                        if (sending) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Pesan diteruskan ke tiap anggota satu-satu, balasan masuk ke sini.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> {
                        if (groups.isEmpty()) {
                            Text(
                                text = "Belum ada grup. Buat grup dari akun-agent yang ada, " +
                                    "satu pesan disiarkan ke semua anggota.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(groups, key = { it.id }) { grup ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                grup.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                text = "${grup.memberIds.size} anggota · ${grup.messages.size} pesan",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(onClick = { openGroupId = grup.id }) {
                                            Text("Buka")
                                        }
                                        TextButton(onClick = { onDeleteGroup(grup) }) {
                                            Text("Hapus")
                                        }
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            enabled = accounts.isNotEmpty(),
                            onClick = { creating = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Buat grup baru") }
                        if (accounts.isEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Belum ada akun/agent. Tambah akun dulu di sidebar.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Tutup") }
        },
    )
}
'''


def ganti(path: pathlib.Path, lama: str, baru: str, wajib=True):
    teks = path.read_text()
    if baru in teks or all((not ln.strip()) or ln in teks or ln.replace(chr(92), chr(92)*2) in teks
                           for ln in baru.splitlines()):
        return
    if lama not in teks:
        if wajib:
            print(f"GAGAL: pola tidak ketemu di {path.name}:\n{lama[:200]}")
            sys.exit(1)
        return
    path.write_text(teks.replace(lama, baru, 1))
    print(f"ok: {path.name}")


def main():
    # 1. Bridge JS
    bridge = ROOT / "android/app/src/main/assets/muse_bridge.js"
    if bridge.read_text() != BRIDGE_JS:
        bridge.write_text(BRIDGE_JS)
        print("ok: muse_bridge.js")

    # 2. Models: avatarUrl
    ganti(KT / "data/Models.kt",
          '    val avatarColor: String = "#0064E0",',
          '    val avatarColor: String = "#0064E0",\n'
          '    /** Foto avatar akun (data URL JPEG kecil) dari halaman Muse; null = inisial. */\n'
          '    val avatarUrl: String? = null,')

    # 3. MuseJsBridge: callback identity + batas pesan avatar
    b = KT / "webview/MuseJsBridge.kt"
    ganti(b,
          "    private val onAutoApproved: (accountId: String, buttonLabel: String) -> Unit,\n)",
          "    private val onAutoApproved: (accountId: String, buttonLabel: String) -> Unit,\n"
          "    private val onIdentityUpdate: (accountId: String, avatarDataUrl: String?, email: String?) -> Unit = { _, _, _ -> },\n)")
    ganti(b,
          "                if (raw.length > 8192) return@addWebMessageListener",
          "                if (raw.length > 262144) return@addWebMessageListener")
    ganti(b,
          '''                "autoApproved" -> {''',
          '''                "identity" -> {
                    val avatar = obj["avatar"]?.jsonPrimitive?.content
                        ?.takeIf { it.startsWith("data:image/") && it.length <= 200000 }
                    val email = obj["email"]?.jsonPrimitive?.content
                        ?.trim()?.lowercase()?.takeIf { it.contains("@") && it.length <= 120 }
                    if (avatar != null || email != null) {
                        mainHandler.post { onIdentityUpdate(accountId, avatar, email) }
                    }
                }
                "autoApproved" -> {''')
    ganti(b,
          '''    @JavascriptInterface
    fun reportAutoApproved(label: String) {''',
          '''    @JavascriptInterface
    fun reportIdentity(avatarDataUrl: String, email: String) {
        val avatar = avatarDataUrl.takeIf { it.startsWith("data:image/") && it.length <= 200000 }
        val cleanEmail = email.trim().lowercase().takeIf { it.contains("@") && it.length <= 120 }
        if (avatar == null && cleanEmail == null) return
        runIfMuseOrigin { onIdentityUpdate(accountId, avatar, cleanEmail) }
    }

    @JavascriptInterface
    fun reportAutoApproved(label: String) {''')

    # 4. Pool: teruskan callback + suntik bridge di document-start
    p = KT / "webview/ProfileWebViewPool.kt"
    ganti(p,
          "    private val onToast: (String) -> Unit,\n)",
          "    private val onToast: (String) -> Unit,\n"
          "    private val onIdentityUpdate: (accountId: String, avatarDataUrl: String?, email: String?) -> Unit = { _, _, _ -> },\n)")
    ganti(p,
          """        MuseJsBridge(
            accountId = account.id,
            webView = wv,
            onStatusUpdate = onStatusUpdate,
            onQuotaUpdate = onQuotaUpdate,
            onAutoApproved = onAutoApproved,
        ).attachTo(wv)""",
          """        MuseJsBridge(
            accountId = account.id,
            webView = wv,
            onStatusUpdate = onStatusUpdate,
            onQuotaUpdate = onQuotaUpdate,
            onAutoApproved = onAutoApproved,
            onIdentityUpdate = onIdentityUpdate,
        ).attachTo(wv)

        // Suntik bridge sejak document-start supaya fetch subscription/usage
        // awal halaman tertangkap; suntikan onPageFinished jadi cadangan
        // (guard __museAndroidBridgeInit mencegah dobel).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    bridgeScript,
                    setOf("https://muse.ai", "https://*.muse.ai"),
                )
            } catch (_: Exception) {
            }
        }""")

    # 5. MainActivity: simpan avatar/email bila berubah
    ganti(KT / "MainActivity.kt",
          """            onAutoApproved = { _, label ->
                showMessage("Disetujui otomatis: $label")
            },""",
          """            onAutoApproved = { _, label ->
                showMessage("Disetujui otomatis: $label")
            },
            onIdentityUpdate = { accId, avatar, email ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                if (current != null &&
                    ((avatar != null && avatar != current.avatarUrl) ||
                        (email != null && email != current.email))
                ) {
                    mutateAccount(accId) {
                        it.copy(
                            avatarUrl = avatar ?: it.avatarUrl,
                            email = email ?: it.email,
                        )
                    }
                }
            },""")

    # 6. MainScreen: tampilkan foto avatar di sidebar
    m = KT / "ui/MainScreen.kt"
    ganti(m,
          "import androidx.compose.runtime.Composable",
          "import androidx.compose.runtime.Composable\n"
          "import androidx.compose.runtime.remember")
    ganti(m,
          "import androidx.compose.ui.graphics.graphicsLayer",
          "import androidx.compose.ui.graphics.asImageBitmap\n"
          "import androidx.compose.ui.graphics.graphicsLayer")
    ganti(m,
          "import androidx.compose.ui.res.painterResource",
          "import androidx.compose.ui.layout.ContentScale\n"
          "import androidx.compose.ui.res.painterResource")
    ganti(m,
          """            AccountAvatar(
                alias = account.alias,
                colorHex = account.avatarColor,""",
          """            AccountAvatar(
                alias = account.alias,
                avatarUrl = account.avatarUrl,
                colorHex = account.avatarColor,""")
    ganti(m,
          """private fun AccountAvatar(
    alias: String,
    colorHex: String,""",
          """private fun AccountAvatar(
    alias: String,
    avatarUrl: String? = null,
    colorHex: String,""")
    ganti(m,
          """    Box(modifier = Modifier.size(sizeDp.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(9.dp))
                .background(bgColor),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = alias.trim().take(1).uppercase().ifEmpty { "M" },
                color = Color.White,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelLarge,
            )
        }""",
          """    val avatarBitmap = remember(avatarUrl) {
        avatarUrl?.takeIf { it.startsWith("data:image/") }?.let { dataUrl ->
            try {
                val base64 = dataUrl.substringAfter(",", "")
                val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(modifier = Modifier.size(sizeDp.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(9.dp))
                .background(bgColor),
            contentAlignment = Alignment.Center,
        ) {
            if (avatarBitmap != null) {
                Image(
                    bitmap = avatarBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = alias.trim().take(1).uppercase().ifEmpty { "M" },
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }""")
    # 7. Menu Repo: daftar terpasang + kirim Install/Clone ke agent terpilih
    ganti(KT / "data/Models.kt",
          "    val avatarUrl: String? = null,",
          "    val avatarUrl: String? = null,\n"
          "    /** Repo/skill/plugin terpasang yang terbaca dari halaman Muse akun ini. */\n"
          "    val installedItems: List<String> = emptyList(),")

    ganti(b,
          "    private val onIdentityUpdate: (accountId: String, avatarDataUrl: String?, email: String?) -> Unit = { _, _, _ -> },\n)",
          "    private val onIdentityUpdate: (accountId: String, avatarDataUrl: String?, email: String?) -> Unit = { _, _, _ -> },\n"
          "    private val onInstalledUpdate: (accountId: String, items: List<String>) -> Unit = { _, _ -> },\n)")
    ganti(b,
          '''                "autoApproved" -> {''',
          '''                "installed" -> {
                    val items = (obj["items"] as? kotlinx.serialization.json.JsonArray)
                        ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                        ?.map { it.trim().take(160) }
                        ?.filter { it.length >= 2 }
                        ?.distinct()?.take(100)
                        .orEmpty()
                    if (items.isNotEmpty()) {
                        mainHandler.post { onInstalledUpdate(accountId, items) }
                    }
                }
                "autoApproved" -> {''')

    ganti(p,
          "    private val onIdentityUpdate: (accountId: String, avatarDataUrl: String?, email: String?) -> Unit = { _, _, _ -> },\n)",
          "    private val onIdentityUpdate: (accountId: String, avatarDataUrl: String?, email: String?) -> Unit = { _, _, _ -> },\n"
          "    private val onInstalledUpdate: (accountId: String, items: List<String>) -> Unit = { _, _ -> },\n)")
    ganti(p,
          "            onIdentityUpdate = onIdentityUpdate,\n        ).attachTo(wv)",
          "            onIdentityUpdate = onIdentityUpdate,\n"
          "            onInstalledUpdate = onInstalledUpdate,\n"
          "        ).attachTo(wv)")

    # Pool: kirim teks perintah ke kolom chat akun terpilih lalu tap kirim.
    ganti(p,
          "    fun reloadActive() {",
          '''    /**
     * Isi kolom chat halaman Muse akun [accountId] dengan [text] lalu
     * klik tombol kirimnya. Hasil: "terkirim" bila kolom kosong lagi
     * sesudah klik, "terisi" bila teks masuk tapi kirim otomatis gagal
     * (pengguna tinggal tap kirim), "tidak-ada" bila kolom chat tidak
     * ketemu sesudah beberapa percobaan.
     */
    fun sendChatText(accountId: String, text: String, onResult: (String) -> Unit) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val quoted = org.json.JSONObject.quote(text)
        val js = "(function(){window.__repoSendResult='';" +
            "var kolom=document.querySelector('textarea,[contenteditable=\\"true\\"]');" +
            "if(!kolom)return 'tidak-ada';" +
            "kolom.focus();" +
            "if(kolom.tagName==='TEXTAREA'){" +
            "var setter=Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype,'value').set;" +
            "setter.call(kolom,$quoted);" +
            "kolom.dispatchEvent(new Event('input',{bubbles:true}));}" +
            "else{document.execCommand('selectAll',false,null);" +
            "document.execCommand('insertText',false,$quoted);}" +
            "setTimeout(function(){" +
            "var tombol=null;" +
            "var kandidat=document.querySelectorAll('button,[role=\\"button\\"]');" +
            "for(var i=0;i<kandidat.length;i++){var b=kandidat[i];" +
            "var label=((b.getAttribute('aria-label')||'')+' '+(b.innerText||'')).trim();" +
            "if(/^(send|kirim|submit)$/i.test(label)&&!b.disabled){tombol=b;break;}}" +
            "if(!tombol){window.__repoSendResult='terisi';return;}" +
            "tombol.click();" +
            "setTimeout(function(){" +
            "var isi=kolom.tagName==='TEXTAREA'?kolom.value:(kolom.innerText||'');" +
            "window.__repoSendResult=isi.trim()===''?'terkirim':'terisi';" +
            "},900);" +
            "},350);" +
            "return 'proses';})();"
        var percobaan = 0
        fun coba() {
            val wv = warmViews[accountId]
            if (wv == null) {
                if (++percobaan <= 4) handler.postDelayed({ coba() }, 1500)
                else onResult("tidak-ada")
                return
            }
            wv.evaluateJavascript(js) { hasil ->
                if (hasil?.contains("tidak-ada") == true) {
                    if (++percobaan <= 4) handler.postDelayed({ coba() }, 1500)
                    else onResult("tidak-ada")
                } else {
                    var sisa = 8
                    fun cek() {
                        wv.evaluateJavascript("window.__repoSendResult||''") { r ->
                            when {
                                r?.contains("terkirim") == true -> onResult("terkirim")
                                r?.contains("terisi") == true -> onResult("terisi")
                                --sisa > 0 -> handler.postDelayed({ cek() }, 500)
                                else -> onResult("terisi")
                            }
                        }
                    }
                    handler.postDelayed({ cek() }, 600)
                }
            }
        }
        handler.postDelayed({ coba() }, 800)
    }

    fun reloadActive() {''')

    # MainActivity: simpan daftar terpasang + handler kirim perintah repo
    ma = KT / "MainActivity.kt"
    ganti(ma,
          "            onPageProgress = { accId, progress ->",
          """            onInstalledUpdate = { accId, items ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                if (current != null && items.isNotEmpty() && items != current.installedItems) {
                    mutateAccount(accId) { it.copy(installedItems = items) }
                }
            },
            onPageProgress = { accId, progress ->""")
    ganti(ma,
          "                        onQuickImportBackup = {",
          """                        installedFromBackup = backupInstalledNames(),
                        onSendRepoCommand = { acc, perintah ->
                            selectAccount(acc)
                            scope.launch { drawerState.close() }
                            showMessage("Mengirim perintah ke ${acc.alias}…")
                            webViewPool.sendChatText(acc.id, perintah) { hasil ->
                                showMessage(
                                    when (hasil) {
                                        "terkirim" -> "Perintah terkirim ke ${acc.alias}"
                                        "terisi" -> "Perintah terisi di kolom chat ${acc.alias}, tinggal tap kirim"
                                        else -> "Kolom chat ${acc.alias} tidak ketemu, coba lagi sesudah halaman termuat"
                                    }
                                )
                            }
                        },
                        onQuickImportBackup = {""")
    ganti(ma,
          "    private fun mutateAccount(accountId: String, transform: (AccountRecord) -> AccountRecord) {",
          '''    /** Nama skill/plugin dari koleksi backup desktop yang tersimpan. */
    private fun backupInstalledNames(): List<String> {
        val dc = appState.desktopCollections
        fun names(elements: List<kotlinx.serialization.json.JsonElement>, jenis: String): List<String> =
            elements.mapNotNull { el ->
                val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val nama = (obj["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: (obj["title"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: (obj["slug"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?: return@mapNotNull null
                val ket = (obj["description"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    ?.trim()?.take(80).orEmpty()
                if (ket.isNotEmpty()) "$jenis: $nama — $ket" else "$jenis: $nama"
            }
        return (names(dc.skills, "Skill") + names(dc.plugins, "Plugin")).distinct()
    }

    private fun mutateAccount(accountId: String, transform: (AccountRecord) -> AccountRecord) {''')

    # MainScreen: parameter + tombol Repo di paling bawah sidebar + dialog
    ganti(m,
          "    onQuickImportBackup: () -> Unit,\n) {",
          "    onQuickImportBackup: () -> Unit,\n"
          "    installedFromBackup: List<String> = emptyList(),\n"
          "    onSendRepoCommand: (AccountRecord, String) -> Unit = { _, _ -> },\n) {")
    ganti(m,
          "    val activeAccount = sortedAccounts.firstOrNull { it.id == activeAccountId }",
          "    val activeAccount = sortedAccounts.firstOrNull { it.id == activeAccountId }\n"
          "    var showRepoMenu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }")
    ganti(m,
          """                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(sortedAccounts, key = { it.id }) { acc ->
                            DrawerAccountCard(
                                account = acc,
                                isActive = acc.id == activeAccountId,
                                onSelect = { onSelectAccount(acc) },
                                onEdit = { onEditAccount(acc) },
                                onTogglePin = { onTogglePin(acc) },
                                onDelete = { onDeleteAccount(acc) },
                            )
                        }
                    }""",
          """                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(sortedAccounts, key = { it.id }) { acc ->
                            DrawerAccountCard(
                                account = acc,
                                isActive = acc.id == activeAccountId,
                                onSelect = { onSelectAccount(acc) },
                                onEdit = { onEditAccount(acc) },
                                onTogglePin = { onTogglePin(acc) },
                                onDelete = { onDeleteAccount(acc) },
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { showRepoMenu.value = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Repo")
                    }
                    if (showRepoMenu.value) {
                        RepoMenuDialog(
                            accounts = sortedAccounts,
                            activeAccountId = activeAccountId,
                            installedFromBackup = installedFromBackup,
                            onDismiss = { showRepoMenu.value = false },
                            onSend = { acc, perintah ->
                                showRepoMenu.value = false
                                onSendRepoCommand(acc, perintah)
                            },
                        )
                    }""")

    # File dialog menu Repo
    repo_kt = KT / "ui/RepoMenu.kt"
    isi_repo = REPO_MENU_KT
    if not repo_kt.exists() or repo_kt.read_text() != isi_repo:
        repo_kt.write_text(isi_repo)
        print("ok: RepoMenu.kt")


    # 8. Keyboard menutup kolom ketik (screenshot HP 2026-12-19 11:46):
    # manifest sudah adjustResize, tapi enableEdgeToEdge + targetSdk 35
    # membuat window tidak lagi resize otomatis; Scaffold wajib imePadding
    # supaya WebView mengecil dan kolom ketik Muse di atas keyboard.
    ganti(m,
          "import androidx.compose.foundation.layout.height",
          "import androidx.compose.foundation.layout.height\n"
          "import androidx.compose.foundation.layout.imePadding")
    ganti(m,
          """        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },""",
          """        Scaffold(
            modifier = Modifier.imePadding(),
            snackbarHost = { SnackbarHost(snackbarHostState) },""")
    st = KT / "ui/SettingsScreen.kt"
    ganti(st,
          "import androidx.compose.foundation.layout.height",
          "import androidx.compose.foundation.layout.height\n"
          "import androidx.compose.foundation.layout.imePadding", wajib=False)
    ganti(st,
          """    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },""",
          """    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbarHostState) },""", wajib=False)
    # 9. Sistem grup ala Diehao: grup lokal, siaran ke anggota satu-satu,
    # balasan dipanen dari halaman tiap agent masuk transkrip grup.
    ganti(KT / "data/Models.kt",
          """@Serializable
data class PersistedAppState(""",
          """@Serializable
data class GroupMessage(
    val from: String,
    val text: String,
    val atMs: Long = System.currentTimeMillis(),
)

@Serializable
data class GroupRecord(
    val id: String,
    val name: String,
    val memberIds: List<String> = emptyList(),
    val messages: List<GroupMessage> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class PersistedAppState(""")
    ganti(KT / "data/Models.kt",
          "    val desktopCollections: DesktopBackupCollections = DesktopBackupCollections(),",
          "    val desktopCollections: DesktopBackupCollections = DesktopBackupCollections(),\n"
          "    val groups: List<GroupRecord> = emptyList(),")

    # Pool: panen balasan terakhir dari halaman akun anggota
    ganti(p,
          "    fun reloadActive() {",
          '''    /**
     * Panen teks balasan terpanjang yang bukan pesan kita dari halaman
     * akun [accountId], tunggu sampai stabil (2 bacaan sama) atau
     * timeout ~90 detik. Pola GrupActivity Muse Switcher kita.
     */
    fun harvestReply(accountId: String, pesan: String, onResult: (String) -> Unit) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val js = "(function(){var blok=[].slice.call(document.querySelectorAll('p,div,article,section'));" +
            "var terbaik='';for(var i=0;i<blok.length;i++){var t=(blok[i].innerText||'').trim();" +
            "if(t.length>terbaik.length&&t.length<8000)terbaik=t;}return terbaik;})();"
        var percobaan = 0
        var terakhir = ""
        var stabil = 0
        fun poll() {
            val wv = warmViews[accountId]
            if (wv == null || ++percobaan > 18) {
                onResult(
                    terakhir.ifEmpty {
                        "Balasan belum terbaca. Buka akun ini untuk melihat jawabannya."
                    }
                )
                return
            }
            wv.evaluateJavascript(js) { hasil ->
                val teks = try {
                    org.json.JSONObject("{\\"x\\":" + (hasil ?: "null") + "}").optString("x")
                } catch (_: Exception) {
                    ""
                }.trim()
                val bersih = teks.replace(pesan, "").trim()
                if (bersih.length > 40) {
                    if (bersih == terakhir) {
                        if (++stabil >= 2) {
                            onResult(bersih.take(4000))
                            return@evaluateJavascript
                        }
                    } else {
                        terakhir = bersih
                        stabil = 0
                    }
                }
                handler.postDelayed({ poll() }, 5000)
            }
        }
        handler.postDelayed({ poll() }, 5000)
    }

    fun reloadActive() {''')

    # MainActivity: state + handler grup
    ganti(ma,
          "import org.museswitcher.android.data.DesktopBackupCollections",
          "import org.museswitcher.android.data.DesktopBackupCollections\n"
          "import org.museswitcher.android.data.GroupMessage\n"
          "import org.museswitcher.android.data.GroupRecord")
    ganti(ma,
          "    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null",
          "    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null\n"
          "    private var groupSending by mutableStateOf(false)")
    ganti(ma,
          "                        installedFromBackup = backupInstalledNames(),",
          """                        groups = appState.groups,
                        groupSending = groupSending,
                        onCreateGroup = { nama, anggota ->
                            val grup = GroupRecord(
                                id = UUID.randomUUID().toString(),
                                name = nama,
                                memberIds = anggota,
                            )
                            persist(appState.copy(groups = appState.groups + grup))
                            showMessage("Grup $nama dibuat")
                        },
                        onDeleteGroup = { grup ->
                            persist(appState.copy(groups = appState.groups.filter { it.id != grup.id }))
                            showMessage("Grup ${grup.name} dihapus")
                        },
                        onSendGroupMessage = { grup, pesan -> sendGroupMessage(grup, pesan) },
                        installedFromBackup = backupInstalledNames(),""")
    ganti(ma,
          "    private fun mutateAccount(accountId: String, transform: (AccountRecord) -> AccountRecord) {",
          '''    private fun appendGroupMessage(groupId: String, from: String, text: String) {
        val updated = appState.groups.map { g ->
            if (g.id == groupId) {
                g.copy(messages = (g.messages + GroupMessage(from, text)).takeLast(200))
            } else {
                g
            }
        }
        persist(appState.copy(groups = updated))
    }

    /**
     * Siaran grup ala Diehao: pesan yang sama dikirim ke chat tiap anggota
     * satu-satu (jeda wajar), balasan tiap agent dipanen masuk transkrip.
     * Sesudah selesai kembali ke akun semula.
     */
    private fun sendGroupMessage(grup: GroupRecord, pesan: String) {
        if (groupSending) return
        val anggota = appState.accounts.filter { it.id in grup.memberIds }
        if (anggota.isEmpty()) {
            showMessage("Grup ${grup.name} tidak punya anggota yang masih ada")
            return
        }
        groupSending = true
        appendGroupMessage(grup.id, "Saya", pesan)
        val akunSemula = appState.accounts.firstOrNull { it.id == appState.activeAccountId }
        fun kirimBerikutnya(indeks: Int) {
            if (indeks >= anggota.size) {
                groupSending = false
                if (akunSemula != null) selectAccount(akunSemula)
                showMessage("Siaran grup ${grup.name} selesai")
                return
            }
            val akun = anggota[indeks]
            selectAccount(akun)
            webViewPool.sendChatText(akun.id, pesan) { hasil ->
                when (hasil) {
                    "terkirim" -> webViewPool.harvestReply(akun.id, pesan) { balasan ->
                        appendGroupMessage(grup.id, akun.alias, balasan)
                        android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed({ kirimBerikutnya(indeks + 1) }, 2000)
                    }
                    "terisi" -> {
                        appendGroupMessage(
                            grup.id, akun.alias,
                            "Pesan terisi di kolom chat tapi belum terkirim. Buka akun ini untuk mengirim sendiri.",
                        )
                        kirimBerikutnya(indeks + 1)
                    }
                    else -> {
                        appendGroupMessage(
                            grup.id, akun.alias,
                            "Kolom chat tidak ketemu. Akun mungkin belum login atau halaman berubah.",
                        )
                        kirimBerikutnya(indeks + 1)
                    }
                }
            }
        }
        kirimBerikutnya(0)
    }

    private fun mutateAccount(accountId: String, transform: (AccountRecord) -> AccountRecord) {''')

    # MainScreen: parameter + tombol Grup di atas Repo + dialog
    ganti(m,
          "import org.museswitcher.android.data.AccountRecord",
          "import org.museswitcher.android.data.AccountRecord\n"
          "import org.museswitcher.android.data.GroupRecord")
    ganti(m,
          "    onSendRepoCommand: (AccountRecord, String) -> Unit = { _, _ -> },\n) {",
          "    onSendRepoCommand: (AccountRecord, String) -> Unit = { _, _ -> },\n"
          "    groups: List<GroupRecord> = emptyList(),\n"
          "    groupSending: Boolean = false,\n"
          "    onCreateGroup: (String, List<String>) -> Unit = { _, _ -> },\n"
          "    onDeleteGroup: (GroupRecord) -> Unit = {},\n"
          "    onSendGroupMessage: (GroupRecord, String) -> Unit = { _, _ -> },\n) {")
    ganti(m,
          "    var showRepoMenu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }",
          "    var showRepoMenu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }\n"
          "    var showGrupMenu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }")
    ganti(m,
          """                    OutlinedButton(
                        onClick = { showRepoMenu.value = true },""",
          """                    OutlinedButton(
                        onClick = { showGrupMenu.value = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Grup")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { showRepoMenu.value = true },""")
    ganti(m,
          "                    if (showRepoMenu.value) {",
          """                    if (showGrupMenu.value) {
                        GrupMenuDialog(
                            accounts = sortedAccounts,
                            groups = groups,
                            sending = groupSending,
                            onDismiss = { showGrupMenu.value = false },
                            onCreateGroup = onCreateGroup,
                            onDeleteGroup = onDeleteGroup,
                            onSendGroupMessage = onSendGroupMessage,
                            onOpenAccount = { acc ->
                                showGrupMenu.value = false
                                onSelectAccount(acc)
                            },
                        )
                    }
                    if (showRepoMenu.value) {""")

    grup_kt = KT / "ui/GrupMenu.kt"
    if not grup_kt.exists() or grup_kt.read_text() != GRUP_MENU_KT:
        grup_kt.write_text(GRUP_MENU_KT)
        print("ok: GrupMenu.kt")

    # 10. Tiga clone berdampingan + update dari repo kita sendiri
    # (codevibe30-hub/muse-switcher-indo), notifikasi per clone,
    # unduh + install APK clone yang sesuai package-nya.
    gradle = ROOT / "android/app/build.gradle.kts"
    ganti(gradle,
          'val appVersionCode: Int = providers.gradleProperty("appVersionCode").map { it.toInt() }.orElse(1).get()',
          'val appVersionCode: Int = providers.gradleProperty("appVersionCode").map { it.toInt() }.orElse(1).get()\n'
          'val appApplicationId: String = providers.gradleProperty("appApplicationId").orElse("org.museswitcher.android").get()\n'
          'val appLabel: String = providers.gradleProperty("appLabel").orElse("Muse Switcher").get()')
    ganti(gradle,
          '        applicationId = "org.museswitcher.android"',
          '        applicationId = appApplicationId\n'
          '        resValue("string", "app_name", appLabel)')
    strings = ROOT / "android/app/src/main/res/values/strings.xml"
    if strings.exists():
        isi = strings.read_text()
        isi = isi.replace('    <string name="app_name">Muse Switcher</string>\n', "")
        strings.write_text(isi)

    manifest = ROOT / "android/app/src/main/AndroidManifest.xml"
    ganti(manifest,
          '    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />',
          '    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />\n'
          '    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />\n'
          '    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />')
    ganti(manifest,
          "        </activity>",
          """        </activity>

        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/file_paths" />
        </provider>""")
    file_paths = ROOT / "android/app/src/main/res/xml/file_paths.xml"
    file_paths.parent.mkdir(parents=True, exist_ok=True)
    isi_fp = ('<?xml version="1.0" encoding="utf-8"?>\n<paths>\n'
              '    <external-files-path name="unduhan" path="Download/" />\n'
              '    <files-path name="internal" path="." />\n</paths>\n')
    if not file_paths.exists() or file_paths.read_text() != isi_fp:
        file_paths.write_text(isi_fp)
        print("ok: file_paths.xml")

    # Cek update ke repo kita, aset dipilih sesuai package clone ini
    wd = KT / "data/WebDavSync.kt"
    ganti(wd,
          "    suspend fun fetchLatestRelease(currentVersion: String): ReleaseUpdateInfo = withContext(Dispatchers.IO) {",
          "    suspend fun fetchLatestRelease(currentVersion: String, packageName: String = \"org.museswitcher.android\"): ReleaseUpdateInfo = withContext(Dispatchers.IO) {")
    ganti(wd,
          '.url("https://api.github.com/repos/lucaisgrowing/muse-switcher/releases/latest")',
          '.url("https://api.github.com/repos/codevibe30-hub/muse-switcher-indo/releases/latest")')
    ganti(wd,
          """            val apkAsset = dto.assets.firstOrNull {
                it.name.endsWith(".apk", ignoreCase = true) && isTrustedUrl(it.browserDownloadUrl)
            }""",
          """            val cloneToken = when {
                packageName.endsWith("android3") -> "clone3"
                packageName.endsWith("android2") -> "clone2"
                else -> "clone1"
            }
            val apkAsset = dto.assets.firstOrNull {
                it.name.contains(cloneToken, ignoreCase = true) &&
                    it.name.endsWith(".apk", ignoreCase = true) && isTrustedUrl(it.browserDownloadUrl)
            } ?: dto.assets.firstOrNull {
                it.name.endsWith(".apk", ignoreCase = true) && isTrustedUrl(it.browserDownloadUrl)
            }""")
    ganti(wd,
          '"https://github.com/lucaisgrowing/muse-switcher/releases"',
          '"https://github.com/codevibe30-hub/muse-switcher-indo/releases"')
    ganti(wd,
          "                releaseNotes = extractChineseNotes(dto.body),",
          "                releaseNotes = dto.body.trim().take(1200),")
    ganti(wd,
          """    fun compareSemver(a: String, b: String): Int {
        val pa = a.split('-', '+')[0].split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('-', '+')[0].split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }""",
          """    fun compareSemver(a: String, b: String): Int {
        fun parts(v: String): List<Int> {
            val base = v.split('-', '+')[0].split('.').map { it.toIntOrNull() ?: 0 }
            val indo = Regex("indo\\.(\\d+)").find(v)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            return base + indo
        }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }""")

    # Settings: tautan repo kita + teks tombol update
    ganti(st,
          'onClick = { onOpenUrl("https://github.com/lucaisgrowing/muse-switcher") },',
          'onClick = { onOpenUrl("https://github.com/codevibe30-hub/muse-switcher-indo") },')
    ganti(st,
          'Text(if (updateInfo.apkDownloadUrl != null) "Unduh APK versi baru" else "Ke halaman Release")',
          'Text(if (updateInfo.apkDownloadUrl != null) "Unduh & install versi baru" else "Ke halaman Release")')

    # MainActivity: cek update otomatis + notifikasi + unduh/install
    ganti(ma,
          "        webViewPool.updateSettings(appState.settings)",
          """        webViewPool.updateSettings(appState.settings)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1901)
        }
        runCheckUpdate(manual = false)""")
    ganti(ma,
          """    private fun runCheckUpdate() {
        lifecycleScope.launch {
            busyStatus = "Memeriksa versi terbaru di GitHub…"
            try {
                updateInfo = WebDavSync.fetchLatestRelease(BuildConfig.VERSION_NAME)
            } catch (e: Exception) {
                showMessage(e.message ?: "Pemeriksaan pembaruan gagal")
            } finally {
                busyStatus = null
            }
        }
    }""",
          """    private fun runCheckUpdate(manual: Boolean = true) {
        lifecycleScope.launch {
            if (manual) busyStatus = "Memeriksa versi terbaru di GitHub…"
            try {
                val info = WebDavSync.fetchLatestRelease(BuildConfig.VERSION_NAME, packageName)
                updateInfo = info
                if (info.hasUpdate) notifyUpdate(info)
                else if (manual) showMessage("Sudah versi terbaru (${info.tagName})")
            } catch (e: Exception) {
                if (manual) showMessage(e.message ?: "Pemeriksaan pembaruan gagal")
            } finally {
                if (manual) busyStatus = null
            }
        }
    }

    private fun notifyUpdate(info: ReleaseUpdateInfo) {
        try {
            val nm = getSystemService(android.app.NotificationManager::class.java) ?: return
            val channel = android.app.NotificationChannel(
                "update",
                "Pembaruan aplikasi",
                android.app.NotificationManager.IMPORTANCE_DEFAULT,
            )
            nm.createNotificationChannel(channel)
            val intent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pending = android.app.PendingIntent.getActivity(
                this, 1901, intent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                    android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            val label = applicationInfo.loadLabel(packageManager).toString()
            val notif = android.app.Notification.Builder(this, "update")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("$label: versi baru ${info.tagName}")
                .setContentText("Buka Pengaturan untuk unduh & install pembaruan.")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            nm.notify(1901, notif)
        } catch (_: Exception) {
        }
    }

    /** Unduh APK clone ini dari rilis repo kita, lalu buka installer-nya. */
    private fun downloadAndInstall(url: String) {
        try {
            val dm = getSystemService(android.app.DownloadManager::class.java) ?: return
            val tujuan = java.io.File(
                getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS),
                "muse-switcher-indo-update.apk",
            )
            if (tujuan.exists()) tujuan.delete()
            val req = android.app.DownloadManager.Request(Uri.parse(url))
                .setTitle("Pembaruan Muse Switcher")
                .setMimeType("application/vnd.android.package-archive")
                .setDestinationUri(Uri.fromFile(tujuan))
                .setNotificationVisibility(
                    android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
            val downloadId = dm.enqueue(req)
            showMessage("Mengunduh pembaruan…")
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: Intent) {
                    val id = intent.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                    if (id != downloadId) return
                    try {
                        unregisterReceiver(this)
                    } catch (_: Exception) {
                    }
                    if (!tujuan.exists() || tujuan.length() == 0L) {
                        showMessage("Unduhan pembaruan gagal")
                        return
                    }
                    val apkUri = androidx.core.content.FileProvider.getUriForFile(
                        this@MainActivity,
                        "$packageName.fileprovider",
                        tujuan,
                    )
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(apkUri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(install)
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(
                    receiver,
                    android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                    android.content.Context.RECEIVER_EXPORTED,
                )
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(
                    receiver,
                    android.content.IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                )
            }
        } catch (e: Exception) {
            showMessage("Unduhan pembaruan gagal: ${e.message}")
        }
    }""")
    ganti(ma,
          """    private fun openExternalTrustedUrl(url: String) {
        if (!WebDavSync.isTrustedUrl(url)) {""",
          """    private fun openExternalTrustedUrl(url: String) {
        if (url.endsWith(".apk", ignoreCase = true) && WebDavSync.isTrustedUrl(url)) {
            downloadAndInstall(url)
            return
        }
        if (!WebDavSync.isTrustedUrl(url)) {""")

    # 13. indo.3: status profil jujur + tombol manual "Ambil ulang profil"
    # Laporan HP 2026-12-19 malam: profil tetap tidak keambil di indo.2.
    # Bridge JS sekarang melaporkan berhasil/gagal + sebab; status
    # disimpan per akun dan tampil di Pengaturan, tombol manual memaksa
    # probe jalan lagi di WebView akun aktif.
    ganti(KT / "data/Models.kt",
          "    val installedItems: List<String> = emptyList(),",
          "    val installedItems: List<String> = emptyList(),\n"
          "    /** Status ambil foto profil terakhir: berhasil/gagal/mencoba + sebab. */\n"
          "    val avatarStatus: String? = null,\n"
          "    val avatarStatusAtMs: Long = 0,")
    ganti(b,
          "    private val onInstalledUpdate: (accountId: String, items: List<String>) -> Unit = { _, _ -> },\n)",
          "    private val onInstalledUpdate: (accountId: String, items: List<String>) -> Unit = { _, _ -> },\n"
          "    private val onIdentityStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },\n)")
    ganti(b,
          '''                "autoApproved" -> {''',
          '''                "identityStatus" -> {
                    val state = obj["state"]?.jsonPrimitive?.content
                        ?.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }
                    val reason = obj["reason"]?.jsonPrimitive?.content?.trim()?.take(160).orEmpty()
                    if (state != null) {
                        mainHandler.post { onIdentityStatus(accountId, state, reason) }
                    }
                }
                "autoApproved" -> {''')
    ganti(b,
          """    @JavascriptInterface
    fun reportAutoApproved(label: String) {""",
          """    @JavascriptInterface
    fun reportIdentityStatus(state: String, reason: String) {
        val cleanState = state.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }
            ?: return
        val cleanReason = reason.trim().take(160)
        runIfMuseOrigin { onIdentityStatus(accountId, cleanState, cleanReason) }
    }

    @JavascriptInterface
    fun reportAutoApproved(label: String) {""")
    ganti(p,
          "    private val onInstalledUpdate: (accountId: String, items: List<String>) -> Unit = { _, _ -> },\n)",
          "    private val onInstalledUpdate: (accountId: String, items: List<String>) -> Unit = { _, _ -> },\n"
          "    private val onIdentityStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },\n)")
    ganti(p,
          "            onInstalledUpdate = onInstalledUpdate,\n        ).attachTo(wv)",
          "            onInstalledUpdate = onInstalledUpdate,\n"
          "            onIdentityStatus = onIdentityStatus,\n"
          "        ).attachTo(wv)")
    ganti(p,
          "    fun reloadActive() {",
          '''    /** Paksa ambil ulang foto profil akun aktif sekarang juga. */
    fun ambilProfilPaksa(): Boolean {
        val wv = activeWebView() ?: return false
        // Suntik bridge dulu (kalau halaman belum sempat), lalu paksa probe.
        wv.evaluateJavascript(bridgeScript, null)
        wv.postDelayed({
            wv.evaluateJavascript(
                "window.__museAmbilProfilPaksa && window.__museAmbilProfilPaksa()",
                null,
            )
        }, 400)
        return true
    }

    fun reloadActive() {''')
    ganti(ma,
          "            onPageProgress = { accId, progress ->",
          '''            onIdentityStatus = { accId, state, reason ->
                val current = appState.accounts.firstOrNull { it.id == accId }
                val teks = if (reason.isBlank()) state else "$state: $reason"
                val sekarang = System.currentTimeMillis()
                if (current != null &&
                    (teks != current.avatarStatus || sekarang - current.avatarStatusAtMs > 60000)
                ) {
                    mutateAccount(accId) {
                        it.copy(avatarStatus = teks, avatarStatusAtMs = sekarang)
                    }
                }
            },
            onPageProgress = { accId, progress ->''')
    ganti(ma,
          "                        onCheckUpdate = { runCheckUpdate() },",
          '''                        profilStatusText = run {
                            val aktif = appState.accounts.firstOrNull {
                                it.id == appState.activeAccountId
                            } ?: appState.accounts.firstOrNull()
                            when {
                                aktif == null -> "Belum ada akun."
                                aktif.avatarUrl != null && aktif.avatarStatus == null ->
                                    "Foto profil ${aktif.alias} sudah tersimpan."
                                aktif.avatarStatus != null ->
                                    "Akun ${aktif.alias}: ${aktif.avatarStatus}"
                                else -> "Akun ${aktif.alias}: foto profil belum pernah " +
                                    "berhasil diambil. Buka halaman Muse akun ini, " +
                                    "lalu tap Ambil ulang profil."
                            }
                        },
                        onAmbilProfil = {
                            if (webViewPool.ambilProfilPaksa()) {
                                showMessage("Mengambil ulang profil akun aktif…")
                            } else {
                                showMessage("Buka dulu akunnya, lalu coba lagi")
                            }
                        },
                        onCheckUpdate = { runCheckUpdate() },''')
    s = KT / "ui/SettingsScreen.kt"
    ganti(s,
          "    onCheckUpdate: () -> Unit,",
          "    profilStatusText: String = \"\",\n"
          "    onAmbilProfil: () -> Unit = {},\n"
          "    onCheckUpdate: () -> Unit,")
    ganti(s,
          "            // 4. About & Update Card",
          '''            SettingsSectionCard(
                icon = Icons.Default.Info,
                title = "Foto profil akun aktif",
                subtitle = "Foto avatar sidebar diambil dari halaman Muse akun yang sedang dibuka",
            ) {
                Text(
                    text = profilStatusText.ifBlank { "Status profil belum ada." },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onAmbilProfil,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Ambil ulang profil") }
            }

            // 4. About & Update Card''')

    # indo.5: header tanpa ikon Home + gear Pengaturan (perintah Baginda
    # Raja 2026-12-19 malam). Refresh tetap. Pengaturan diakses dari
    # sidebar: gear atas drawer + tombol berlabel "Pengaturan".
    ms = KT / "ui/MainScreen.kt"
    teks = ms.read_text()
    for potong in (
        "import androidx.compose.material.icons.filled.Home\n",
        "    onGoHome: () -> Unit,\n",
        """                            IconButton(onClick = onGoHome, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.Home, contentDescription = "Beranda", modifier = Modifier.size(20.dp))
                            }
""",
        """                            IconButton(onClick = onOpenSettings, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.Settings, contentDescription = "Pengaturan", modifier = Modifier.size(20.dp))
                            }
""",
    ):
        teks = teks.replace(potong, "")
    tombol_pengaturan = """                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Pengaturan")
                    }
                    Spacer(Modifier.height(8.dp))
"""
    if tombol_pengaturan not in teks:
        lama = """                    OutlinedButton(
                        onClick = { showProxyVpnMenu.value = true },"""
        assert lama in teks
        teks = teks.replace(lama, tombol_pengaturan + lama, 1)
    if teks != ms.read_text():
        ms.write_text(teks)
        print("ok: MainScreen.kt header tanpa home/gear")
    ma2 = KT / "MainActivity.kt"
    teks = ma2.read_text().replace(
        "                        onGoHome = { webViewPool.goHomeActive() },\n", "")
    if teks != ma2.read_text():
        ma2.write_text(teks)
        print("ok: MainActivity.kt tanpa onGoHome")

    # indo.5 usage aktif + tema + UI depth + logo sidebar + gear menu bawah
    ganti(KT / 'data/Models.kt', '    val avatarStatusAtMs: Long = 0,', '    val avatarStatusAtMs: Long = 0,\n    /** Status ambil usage mingguan terakhir: berhasil/gagal/mencoba + sebab. */\n    val usageStatus: String? = null,\n    val usageStatusAtMs: Long = 0,')
    ganti(KT / 'data/Models.kt', '    val darkMode: String = "system", // "system" | "light" | "dark"', '    val darkMode: String = "dark", // "system" | "light" | "dark" (default gelap, indo.5)')
    ganti(KT / 'webview/MuseJsBridge.kt', '    private val onIdentityStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },\n)', '    private val onIdentityStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },\n    private val onUsageStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },\n)')
    ganti(KT / 'webview/MuseJsBridge.kt', '                "autoApproved" -> {', '                "usageStatus" -> {\n                    val state = obj["state"]?.jsonPrimitive?.content\n                        ?.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }\n                    val reason = obj["reason"]?.jsonPrimitive?.content?.trim()?.take(160).orEmpty()\n                    if (state != null) {\n                        mainHandler.post { onUsageStatus(accountId, state, reason) }\n                    }\n                }\n                "autoApproved" -> {')
    ganti(KT / 'webview/MuseJsBridge.kt', '    @JavascriptInterface\n    fun reportAutoApproved(label: String) {', '    @JavascriptInterface\n    fun reportUsageStatus(state: String, reason: String) {\n        val cleanState = state.takeIf { it == "berhasil" || it == "gagal" || it == "mencoba" }\n            ?: return\n        val cleanReason = reason.trim().take(160)\n        runIfMuseOrigin { onUsageStatus(accountId, cleanState, cleanReason) }\n    }\n\n    @JavascriptInterface\n    fun reportAutoApproved(label: String) {')
    ganti(KT / 'webview/ProfileWebViewPool.kt', '    private val onIdentityStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },', '    private val onIdentityStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },\n    private val onUsageStatus: (accountId: String, state: String, reason: String) -> Unit = { _, _, _ -> },')
    ganti(KT / 'webview/ProfileWebViewPool.kt', '            onIdentityStatus = onIdentityStatus,', '            onIdentityStatus = onIdentityStatus,\n            onUsageStatus = onUsageStatus,')
    ganti(KT / 'webview/ProfileWebViewPool.kt', '    fun reloadActive() {', '    /** Paksa ambil ulang usage mingguan akun aktif sekarang juga. */\n    fun ambilUsagePaksa(): Boolean {\n        val wv = activeWebView() ?: return false\n        wv.evaluateJavascript(bridgeScript, null)\n        wv.postDelayed({\n            wv.evaluateJavascript(\n                "window.__museAmbilUsagePaksa && window.__museAmbilUsagePaksa()",\n                null,\n            )\n        }, 400)\n        return true\n    }\n\n    fun reloadActive() {')
    ganti(KT / 'MainActivity.kt', '            onPageProgress = { accId, progress ->', '            onUsageStatus = { accId, state, reason ->\n                val current = appState.accounts.firstOrNull { it.id == accId }\n                val teks = if (reason.isBlank()) state else "$state: $reason"\n                val sekarang = System.currentTimeMillis()\n                if (current != null &&\n                    (teks != current.usageStatus || sekarang - current.usageStatusAtMs > 60000)\n                ) {\n                    mutateAccount(accId) {\n                        it.copy(usageStatus = teks, usageStatusAtMs = sekarang)\n                    }\n                }\n            },\n            onPageProgress = { accId, progress ->')
    ganti(KT / 'MainActivity.kt', '                        onCheckUpdate = { runCheckUpdate() },', '                        usageStatusText = run {\n                            val aktif = appState.accounts.firstOrNull {\n                                it.id == appState.activeAccountId\n                            } ?: appState.accounts.firstOrNull()\n                            when {\n                                aktif == null -> "Belum ada akun."\n                                aktif.quota?.remainingPercent != null ->\n                                    "Usage mingguan ${aktif.alias}: sisa " +\n                                        "${aktif.quota.remainingPercent}%" +\n                                        (aktif.quota.resetText?.let { ", " + it.lowercase() } ?: "") +\n                                        (aktif.usageStatus?.let { " ($it)" } ?: "")\n                                aktif.usageStatus != null ->\n                                    "Akun ${aktif.alias}: ${aktif.usageStatus}"\n                                else -> "Akun ${aktif.alias}: usage mingguan belum pernah " +\n                                    "berhasil diambil. Buka halaman Muse akun ini, " +\n                                    "lalu tap Ambil ulang usage."\n                            }\n                        },\n                        onAmbilUsage = {\n                            if (webViewPool.ambilUsagePaksa()) {\n                                showMessage("Mengambil ulang usage akun aktif…")\n                            } else {\n                                showMessage("Buka dulu akunnya, lalu coba lagi")\n                            }\n                        },\n                        onCheckUpdate = { runCheckUpdate() },')
    ganti(KT / 'MainActivity.kt', '                        onReload = { webViewPool.reloadActive() },', '                        onReload = { webViewPool.reloadActive() },\n                        darkMode = appState.settings.darkMode,\n                        onToggleTheme = { gelap ->\n                            updateSettings(\n                                appState.settings.copy(darkMode = if (gelap) "dark" else "light")\n                            )\n                        },')
    ganti(KT / 'ui/SettingsScreen.kt', '    onCheckUpdate: () -> Unit,', '    usageStatusText: String = "",\n    onAmbilUsage: () -> Unit = {},\n    onCheckUpdate: () -> Unit,')
    ganti(KT / 'ui/SettingsScreen.kt', '            // 4. About & Update Card', '            SettingsSectionCard(\n                icon = Icons.Default.Info,\n                title = "Usage mingguan akun aktif",\n                subtitle = "Sisa kuota mingguan diambil dari halaman Muse akun yang sedang dibuka",\n            ) {\n                Text(\n                    text = usageStatusText.ifBlank { "Status usage belum ada." },\n                    style = MaterialTheme.typography.bodyMedium,\n                )\n                Spacer(Modifier.height(10.dp))\n                Button(\n                    onClick = onAmbilUsage,\n                    shape = RoundedCornerShape(10.dp),\n                    modifier = Modifier.fillMaxWidth(),\n                ) { Text("Ambil ulang usage") }\n            }\n\n            // 4. About & Update Card')
    ganti(KT / 'ui/MainScreen.kt', 'import androidx.compose.foundation.Image', 'import androidx.compose.foundation.Image\nimport androidx.compose.foundation.isSystemInDarkTheme')
    ganti(KT / 'ui/MainScreen.kt', 'import androidx.compose.material.icons.filled.CloudDownload', 'import androidx.compose.material.icons.filled.CloudDownload\nimport androidx.compose.material.icons.filled.DarkMode\nimport androidx.compose.material.icons.filled.LightMode')
    ganti(KT / 'ui/MainScreen.kt', 'import androidx.compose.material3.Button', 'import androidx.compose.material3.Button\nimport androidx.compose.material3.ButtonDefaults')
    ganti(KT / 'ui/MainScreen.kt', 'import androidx.compose.material3.Surface', 'import androidx.compose.material3.Surface\nimport androidx.compose.material3.Switch')
    ganti(KT / 'ui/MainScreen.kt', 'import androidx.compose.ui.draw.clip', 'import androidx.compose.ui.draw.clip\nimport androidx.compose.ui.draw.shadow')
    ganti(KT / 'ui/MainScreen.kt', 'import androidx.compose.ui.graphics.Color', 'import androidx.compose.ui.graphics.Brush\nimport androidx.compose.ui.graphics.Color')
    ganti(KT / 'ui/MainScreen.kt', '    onOpenSettings: () -> Unit,', '    onOpenSettings: () -> Unit,\n    darkMode: String = "dark",\n    onToggleTheme: (Boolean) -> Unit = {},')
    ganti(KT / 'ui/MainScreen.kt', '                Column(\n                    modifier = Modifier\n                        .fillMaxSize()\n                        .statusBarsPadding()', '                Column(\n                    modifier = Modifier\n                        .fillMaxSize()\n                        .background(\n                            Brush.verticalGradient(\n                                listOf(\n                                    MaterialTheme.colorScheme.surfaceContainerHigh,\n                                    MaterialTheme.colorScheme.background,\n                                    MaterialTheme.colorScheme.surfaceContainerLow,\n                                )\n                            )\n                        )\n                        .statusBarsPadding()')
    ganti(KT / 'ui/MainScreen.kt', '                        Column {\n                            Text(\n                                text = "Muse Switcher",\n                                style = MaterialTheme.typography.titleMedium,\n                                fontWeight = FontWeight.Bold,\n                            )\n                            Text(\n                                text = "${accounts.size} akun wadah terpisah",\n                                style = MaterialTheme.typography.bodySmall,\n                                color = MaterialTheme.colorScheme.onSurfaceVariant,\n                            )\n                        }\n                        IconButton(onClick = onOpenSettings) {\n                            Icon(Icons.Default.Settings, contentDescription = "Pengaturan")\n                        }', '                        Row(verticalAlignment = Alignment.CenterVertically) {\n                            Box(\n                                modifier = Modifier\n                                    .size(42.dp)\n                                    .shadow(6.dp, RoundedCornerShape(12.dp))\n                                    .clip(RoundedCornerShape(12.dp))\n                                    .background(\n                                        Brush.linearGradient(\n                                            listOf(\n                                                MaterialTheme.colorScheme.primaryContainer,\n                                                MaterialTheme.colorScheme.surface,\n                                            )\n                                        )\n                                    )\n                                    .border(\n                                        1.dp,\n                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),\n                                        RoundedCornerShape(12.dp),\n                                    ),\n                                contentAlignment = Alignment.Center,\n                            ) {\n                                Image(\n                                    painter = painterResource(id = R.mipmap.ic_launcher_foreground),\n                                    contentDescription = "Logo Muse Switcher",\n                                    modifier = Modifier\n                                        .fillMaxSize()\n                                        .graphicsLayer(scaleX = 1.55f, scaleY = 1.55f),\n                                )\n                            }\n                            Spacer(Modifier.width(10.dp))\n                            Column {\n                                Text(\n                                    text = "Muse Switcher",\n                                    style = MaterialTheme.typography.titleMedium,\n                                    fontWeight = FontWeight.Bold,\n                                )\n                                Text(\n                                    text = "${accounts.size} akun wadah terpisah",\n                                    style = MaterialTheme.typography.bodySmall,\n                                    color = MaterialTheme.colorScheme.onSurfaceVariant,\n                                )\n                            }\n                        }')
    ganti(KT / 'ui/MainScreen.kt', '                        Button(onClick = onAddAccount, modifier = Modifier.weight(1f)) {', '                        Button(\n                            onClick = onAddAccount,\n                            modifier = Modifier.weight(1f).shadow(4.dp, RoundedCornerShape(12.dp)),\n                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),\n                        ) {')
    ganti(KT / 'ui/MainScreen.kt', '                    OutlinedButton(\n                        onClick = onOpenSettings,\n                        modifier = Modifier.fillMaxWidth(),\n                    ) {\n                        Text("Pengaturan")\n                    }\n                    Spacer(Modifier.height(8.dp))\n                    OutlinedButton(\n                        onClick = { showProxyVpnMenu.value = true },\n                        modifier = Modifier.fillMaxWidth(),\n                    ) {\n                        Text("Proxy/VPN")\n                    }\n                    Spacer(Modifier.height(8.dp))\n                    OutlinedButton(\n                        onClick = { showGrupMenu.value = true },\n                        modifier = Modifier.fillMaxWidth(),\n                    ) {\n                        Text("Grup")\n                    }\n                    Spacer(Modifier.height(8.dp))\n                    OutlinedButton(\n                        onClick = { showRepoMenu.value = true },\n                        modifier = Modifier.fillMaxWidth(),\n                    ) {\n                        Text("Repo")\n                    }', '                    val gelapAktif = when (darkMode) {\n                        "dark" -> true\n                        "light" -> false\n                        else -> isSystemInDarkTheme()\n                    }\n                    Row(\n                        modifier = Modifier\n                            .fillMaxWidth()\n                            .shadow(3.dp, RoundedCornerShape(12.dp))\n                            .clip(RoundedCornerShape(12.dp))\n                            .background(\n                                Brush.horizontalGradient(\n                                    listOf(\n                                        MaterialTheme.colorScheme.surfaceContainerHigh,\n                                        MaterialTheme.colorScheme.surface,\n                                    )\n                                )\n                            )\n                            .border(\n                                1.dp,\n                                MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),\n                                RoundedCornerShape(12.dp),\n                            )\n                            .padding(horizontal = 12.dp, vertical = 4.dp),\n                        verticalAlignment = Alignment.CenterVertically,\n                    ) {\n                        Icon(\n                            if (gelapAktif) Icons.Default.DarkMode else Icons.Default.LightMode,\n                            contentDescription = null,\n                            modifier = Modifier.size(18.dp),\n                            tint = MaterialTheme.colorScheme.primary,\n                        )\n                        Spacer(Modifier.width(8.dp))\n                        Text(\n                            if (gelapAktif) "Tema Gelap" else "Tema Terang",\n                            modifier = Modifier.weight(1f),\n                            style = MaterialTheme.typography.bodyMedium,\n                            fontWeight = FontWeight.Medium,\n                        )\n                        Switch(checked = gelapAktif, onCheckedChange = onToggleTheme)\n                    }\n                    Spacer(Modifier.height(8.dp))\n                    OutlinedButton(\n                        onClick = { showProxyVpnMenu.value = true },\n                        modifier = Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(12.dp)),\n                        colors = ButtonDefaults.outlinedButtonColors(\n                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),\n                        ),\n                    ) {\n                        Text("Proxy/VPN")\n                    }\n                    Spacer(Modifier.height(8.dp))\n                    OutlinedButton(\n                        onClick = { showGrupMenu.value = true },\n                        modifier = Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(12.dp)),\n                        colors = ButtonDefaults.outlinedButtonColors(\n                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),\n                        ),\n                    ) {\n                        Text("Grup")\n                    }\n                    Spacer(Modifier.height(8.dp))\n                    OutlinedButton(\n                        onClick = onOpenSettings,\n                        modifier = Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(12.dp)),\n                        colors = ButtonDefaults.outlinedButtonColors(\n                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),\n                        ),\n                    ) {\n                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))\n                        Spacer(Modifier.width(6.dp))\n                        Text("Pengaturan")\n                    }\n                    Spacer(Modifier.height(8.dp))\n                    OutlinedButton(\n                        onClick = { showRepoMenu.value = true },\n                        modifier = Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(12.dp)),\n                        colors = ButtonDefaults.outlinedButtonColors(\n                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),\n                        ),\n                    ) {\n                        Text("Repo")\n                    }')
    ganti(KT / 'ui/MainScreen.kt', '                Surface(\n                    color = MaterialTheme.colorScheme.background,\n                    tonalElevation = 1.dp,\n                ) {\n                    Column(modifier = Modifier.statusBarsPadding()) {', '                Surface(\n                    color = MaterialTheme.colorScheme.background,\n                    tonalElevation = 3.dp,\n                    shadowElevation = 6.dp,\n                ) {\n                    Column(\n                        modifier = Modifier\n                            .background(\n                                Brush.verticalGradient(\n                                    listOf(\n                                        MaterialTheme.colorScheme.surfaceContainerHigh,\n                                        MaterialTheme.colorScheme.background,\n                                    )\n                                )\n                            )\n                            .statusBarsPadding()\n                    ) {')
    ganti(KT / 'ui/MainScreen.kt', '                                        modifier = Modifier\n                                            .clip(RoundedCornerShape(99.dp))\n                                            .background(bg)', '                                        modifier = Modifier\n                                            .shadow(3.dp, RoundedCornerShape(99.dp))\n                                            .clip(RoundedCornerShape(99.dp))\n                                            .background(bg)')
    ganti(KT / 'ui/MainScreen.kt', '    val bg = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surface\n    val border = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline\n    Column(\n        modifier = Modifier\n            .fillMaxWidth()\n            .clip(RoundedCornerShape(12.dp))\n            .background(bg)\n            .border(1.dp, border, RoundedCornerShape(12.dp))', '    val border = if (isActive) MaterialTheme.colorScheme.primary\n        else MaterialTheme.colorScheme.outline.copy(alpha = 0.75f)\n    val gradasi = if (isActive) {\n        Brush.linearGradient(\n            listOf(\n                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),\n                MaterialTheme.colorScheme.surfaceContainerHigh,\n            )\n        )\n    } else {\n        Brush.linearGradient(\n            listOf(\n                MaterialTheme.colorScheme.surfaceContainerHigh,\n                MaterialTheme.colorScheme.surface,\n            )\n        )\n    }\n    Column(\n        modifier = Modifier\n            .fillMaxWidth()\n            .shadow(if (isActive) 7.dp else 4.dp, RoundedCornerShape(14.dp))\n            .clip(RoundedCornerShape(14.dp))\n            .background(gradasi)\n            .border(1.dp, border, RoundedCornerShape(14.dp))')

    ganti(KT / 'ui/MainScreen.kt', '    acc.quota?.remainingPercent?.let { parts.add("Sisa $it%") }', '    acc.quota?.remainingPercent?.let { sisa ->\n        parts.add("Sisa $sisa%" + (acc.quota.resetText?.let { " · " + it } ?: ""))\n    }')
    # indo.5 mode WARP 1.1.1.1 (registrasi anonim ala wgcf + GoBackend)
    (KT / "data/WarpManager.kt").write_text('package org.museswitcher.android.data\n\nimport android.content.Context\nimport android.net.VpnService\nimport com.wireguard.android.backend.Backend\nimport com.wireguard.android.backend.GoBackend\nimport com.wireguard.android.backend.Tunnel\nimport com.wireguard.config.Config\nimport com.wireguard.crypto.KeyPair\nimport kotlinx.serialization.json.Json\nimport kotlinx.serialization.json.JsonObject\nimport kotlinx.serialization.json.jsonArray\nimport kotlinx.serialization.json.jsonObject\nimport kotlinx.serialization.json.jsonPrimitive\nimport okhttp3.MediaType.Companion.toMediaType\nimport okhttp3.OkHttpClient\nimport okhttp3.Request\nimport okhttp3.RequestBody.Companion.toRequestBody\nimport java.io.BufferedReader\nimport java.io.StringReader\nimport java.time.Instant\nimport java.util.UUID\nimport java.util.concurrent.TimeUnit\n\n/**\n * Mode WARP 1.1.1.1 di dalam aplikasi (indo.5, perintah Baginda Raja\n * "coba dulu"). Registrasi perangkat anonim ke API klien Cloudflare\n * dengan cara yang sama seperti klien open-source wgcf: kunci\n * WireGuard dibuat di HP pengguna, tidak ada akun, tidak ada bayar,\n * tidak ada kunci/config siapa pun yang tertanam di aplikasi.\n * Config hasil registrasi disimpan terenkripsi Android KeyStore\n * (WireGuardVault). Tunnel dijalankan library resmi WireGuard\n * (com.wireguard.android:tunnel, GoBackend) lewat VpnService Android;\n * izin VPN diminta sekali dari pengguna.\n *\n * Jujur: API registrasi ini API aplikasi 1.1.1.1, bukan API publik\n * resmi untuk pihak ketiga. Cloudflare bisa menolak (mis. HTTP 429)\n * atau mengubahnya kapan saja; kegagalan dilaporkan apa adanya di UI.\n * Satu VPN aktif di Android: semua akun keluar lewat IP WARP yang sama.\n */\nobject WarpManager {\n    private const val API_BASE = "https://api.cloudflareclient.com/v0a5641"\n    private const val CLIENT_VERSION = "a-6.38.9-5641"\n    private const val USER_AGENT = "1.1.1.1/6.38.9-5641 (Android 16.0.0)"\n\n    @Volatile\n    private var backend: Backend? = null\n\n    @Volatile\n    var tunnelState: Tunnel.State = Tunnel.State.DOWN\n        private set\n\n    private val tunnel = object : Tunnel {\n        override fun getName(): String = "warp"\n        override fun onStateChange(newState: Tunnel.State) {\n            tunnelState = newState\n        }\n    }\n\n    private fun backend(context: Context): Backend =\n        backend ?: GoBackend(context.applicationContext).also { backend = it }\n\n    /** Intent izin VPN bila belum diberikan; null = izin sudah ada. */\n    fun prepareIntent(context: Context) = VpnService.prepare(context)\n\n    fun isUp(): Boolean = tunnelState == Tunnel.State.UP\n\n    /**\n     * Nyalakan WARP. [confTersimpan] = config terenkripsi dari\n     * registrasi sebelumnya (boleh null). Mengembalikan config\n     * terenkripsi yang harus disimpan pemanggil + pesan status.\n     * Lempar IllegalStateException dengan sebab jujur bila gagal.\n     */\n    fun nyalakan(context: Context, confTersimpan: String?): Pair<String, String> {\n        var conf = confTersimpan?.let { WireGuardVault.decrypt(it) }\n        var baruDaftar = false\n        if (conf.isNullOrBlank()) {\n            conf = daftarPerangkat()\n            baruDaftar = true\n        }\n        val config = try {\n            Config.parse(BufferedReader(StringReader(conf)))\n        } catch (e: Exception) {\n            throw IllegalStateException("config WARP tidak terbaca: ${e.message}")\n        }\n        try {\n            backend(context).setState(tunnel, Tunnel.State.UP, config)\n        } catch (e: Exception) {\n            throw IllegalStateException("tunnel WARP gagal nyala: ${e.message}")\n        }\n        val terenkripsi = WireGuardVault.encrypt(conf)\n            ?: throw IllegalStateException("config WARP gagal disimpan terenkripsi")\n        return terenkripsi to if (baruDaftar) {\n            "WARP nyala (perangkat baru terdaftar anonim)"\n        } else {\n            "WARP nyala"\n        }\n    }\n\n    fun matikan(context: Context) {\n        try {\n            backend(context).setState(tunnel, Tunnel.State.DOWN, null)\n        } catch (_: Exception) {\n        }\n        tunnelState = Tunnel.State.DOWN\n    }\n\n    /**\n     * Registrasi perangkat anonim ala wgcf. Kunci dibuat lokal;\n     * yang dikirim ke Cloudflare hanya kunci publik.\n     */\n    private fun daftarPerangkat(): String {\n        val keyPair = KeyPair()\n        val installId = UUID.randomUUID().toString()\n        val body = JsonObject(\n            mapOf(\n                "fcm_token" to kotlinx.serialization.json.JsonPrimitive(""),\n                "install_id" to kotlinx.serialization.json.JsonPrimitive(installId),\n                "key" to kotlinx.serialization.json.JsonPrimitive(keyPair.publicKey.toBase64()),\n                "locale" to kotlinx.serialization.json.JsonPrimitive("id_ID"),\n                "model" to kotlinx.serialization.json.JsonPrimitive(android.os.Build.MODEL ?: "Android"),\n                "tos" to kotlinx.serialization.json.JsonPrimitive(Instant.now().toString()),\n                "serial_number" to kotlinx.serialization.json.JsonPrimitive(installId),\n                "os_version" to kotlinx.serialization.json.JsonPrimitive(\n                    android.os.Build.VERSION.RELEASE ?: ""\n                ),\n                "key_type" to kotlinx.serialization.json.JsonPrimitive("curve25519"),\n                "tunnel_type" to kotlinx.serialization.json.JsonPrimitive("wireguard"),\n            )\n        ).toString()\n        val client = OkHttpClient.Builder()\n            .connectTimeout(15, TimeUnit.SECONDS)\n            .readTimeout(20, TimeUnit.SECONDS)\n            .build()\n        val request = Request.Builder()\n            .url("$API_BASE/reg")\n            .header("User-Agent", USER_AGENT)\n            .header("CF-Client-Version", CLIENT_VERSION)\n            .post(body.toRequestBody("application/json".toMediaType()))\n            .build()\n        val (kode, teks) = try {\n            client.newCall(request).execute().use { res ->\n                res.code to (res.body?.string() ?: "")\n            }\n        } catch (e: Exception) {\n            throw IllegalStateException("registrasi WARP gagal jaringan: ${e.message}")\n        }\n        if (kode !in 200..299) {\n            throw IllegalStateException(\n                if (kode == 429) {\n                    "registrasi WARP ditolak Cloudflare (HTTP 429, dibatasi). " +\n                        "Coba lagi nanti, jangan diulang-ulang."\n                } else {\n                    "registrasi WARP ditolak Cloudflare (HTTP $kode)"\n                }\n            )\n        }\n        val root = try {\n            Json.parseToJsonElement(teks).jsonObject\n        } catch (_: Exception) {\n            throw IllegalStateException("respons registrasi WARP tidak terbaca")\n        }\n        val cfg = root["config"]?.jsonObject\n            ?: throw IllegalStateException("respons registrasi WARP tanpa config")\n        val addresses = cfg["interface"]?.jsonObject?.get("addresses")?.jsonObject\n        val v4 = addresses?.get("v4")?.jsonPrimitive?.content\n        val v6 = addresses?.get("v6")?.jsonPrimitive?.content\n        val peer = cfg["peers"]?.jsonArray?.firstOrNull()?.jsonObject\n            ?: throw IllegalStateException("respons registrasi WARP tanpa peer")\n        val peerKey = peer["public_key"]?.jsonPrimitive?.content\n            ?: throw IllegalStateException("respons registrasi WARP tanpa kunci peer")\n        val endpointHost = peer["endpoint"]?.jsonObject?.get("host")?.jsonPrimitive?.content\n            ?: "engage.cloudflareclient.com:2408"\n        val alamat = listOfNotNull(\n            v4?.let { "$it/32" },\n            v6?.let { "$it/128" },\n        ).joinToString(", ")\n        if (alamat.isBlank()) {\n            throw IllegalStateException("respons registrasi WARP tanpa alamat tunnel")\n        }\n        return """\n            [Interface]\n            PrivateKey = ${keyPair.privateKey.toBase64()}\n            Address = $alamat\n            DNS = 1.1.1.1, 1.0.0.1\n            MTU = 1280\n\n            [Peer]\n            PublicKey = $peerKey\n            AllowedIPs = 0.0.0.0/0, ::/0\n            Endpoint = $endpointHost\n            PersistentKeepalive = 25\n        """.trimIndent()\n    }\n}\n')
    ganti(KT / 'data/Models.kt', '    val darkMode: String = "dark", // "system" | "light" | "dark" (default gelap, indo.5)', '    val darkMode: String = "dark", // "system" | "light" | "dark" (default gelap, indo.5)\n    /** Mode WARP 1.1.1.1 di dalam aplikasi (indo.5). */\n    val warpEnabled: Boolean = false,\n    val warpStatus: String? = null,\n    /** Config WARP hasil registrasi anonim, terenkripsi KeyStore. */\n    val warpConfEncrypted: String? = null,')
    ganti(KT / 'ui/ProxyVpnMenu.kt', '    onOpenWireGuardApp: () -> Unit,\n) {', '    onOpenWireGuardApp: () -> Unit,\n    warpEnabled: Boolean = false,\n    warpStatus: String? = null,\n    onToggleWarp: (Boolean) -> Unit = {},\n) {')
    ganti(KT / 'ui/ProxyVpnMenu.kt', '                Text(\n                    text = "Akun",', '                Text(\n                    text = "Mode WARP 1.1.1.1",\n                    style = MaterialTheme.typography.titleSmall,\n                    fontWeight = FontWeight.SemiBold,\n                )\n                Spacer(Modifier.height(4.dp))\n                Text(\n                    text = "VPN Cloudflare WARP gratis tanpa daftar akun: kunci dibuat " +\n                        "di HP ini, perangkat didaftarkan anonim. Izin VPN Android " +\n                        "diminta sekali. Ingat: Android hanya mengizinkan satu VPN " +\n                        "aktif, jadi semua akun keluar lewat IP WARP yang sama.",\n                    style = MaterialTheme.typography.bodySmall,\n                    color = MaterialTheme.colorScheme.onSurfaceVariant,\n                )\n                Spacer(Modifier.height(6.dp))\n                Row(\n                    modifier = Modifier.fillMaxWidth(),\n                    verticalAlignment = Alignment.CenterVertically,\n                    horizontalArrangement = Arrangement.SpaceBetween,\n                ) {\n                    Text(if (warpEnabled) "WARP nyala" else "WARP mati")\n                    Switch(checked = warpEnabled, onCheckedChange = onToggleWarp)\n                }\n                warpStatus?.let { status ->\n                    Spacer(Modifier.height(4.dp))\n                    Text(\n                        text = "Status: $status",\n                        style = MaterialTheme.typography.bodySmall,\n                        color = MaterialTheme.colorScheme.onSurfaceVariant,\n                    )\n                }\n                Spacer(Modifier.height(14.dp))\n                HorizontalDivider()\n                Spacer(Modifier.height(12.dp))\n\n                Text(\n                    text = "Akun",')
    ganti(KT / 'ui/MainScreen.kt', '    onOpenWireGuardApp: () -> Unit = {},\n) {', '    onOpenWireGuardApp: () -> Unit = {},\n    warpEnabled: Boolean = false,\n    warpStatus: String? = null,\n    onToggleWarp: (Boolean) -> Unit = {},\n) {')
    ganti(KT / 'ui/MainScreen.kt', '                            onOpenWireGuardApp = onOpenWireGuardApp,\n                        )', '                            onOpenWireGuardApp = onOpenWireGuardApp,\n                            warpEnabled = warpEnabled,\n                            warpStatus = warpStatus,\n                            onToggleWarp = onToggleWarp,\n                        )')
    ganti(KT / 'MainActivity.kt', 'import org.museswitcher.android.data.WireGuardVault', 'import org.museswitcher.android.data.WarpManager\nimport org.museswitcher.android.data.WireGuardVault')
    ganti(KT / 'MainActivity.kt', '    override fun onCreate(savedInstanceState: Bundle?) {', '    private var pendingWarpOn = false\n    private val warpPermissionLauncher = registerForActivityResult(\n        ActivityResultContracts.StartActivityForResult()\n    ) { res ->\n        if (pendingWarpOn) {\n            pendingWarpOn = false\n            if (res.resultCode == RESULT_OK) {\n                nyalakanWarp()\n            } else {\n                updateSettings(\n                    appState.settings.copy(\n                        warpEnabled = false,\n                        warpStatus = "gagal: izin VPN Android tidak diberikan",\n                    )\n                )\n                showMessage("Izin VPN tidak diberikan, WARP tetap mati")\n            }\n        }\n    }\n\n    private fun toggleWarp(nyala: Boolean) {\n        if (!nyala) {\n            WarpManager.matikan(this)\n            updateSettings(\n                appState.settings.copy(warpEnabled = false, warpStatus = "WARP mati")\n            )\n            showMessage("WARP mati")\n            return\n        }\n        val intentIzin = WarpManager.prepareIntent(this)\n        if (intentIzin != null) {\n            pendingWarpOn = true\n            updateSettings(\n                appState.settings.copy(warpStatus = "menunggu izin VPN Android…")\n            )\n            warpPermissionLauncher.launch(intentIzin)\n        } else {\n            nyalakanWarp()\n        }\n    }\n\n    private fun nyalakanWarp() {\n        updateSettings(appState.settings.copy(warpStatus = "menyalakan WARP…"))\n        lifecycleScope.launch {\n            try {\n                val (terenkripsi, pesan) = withContext(Dispatchers.IO) {\n                    WarpManager.nyalakan(this@MainActivity, appState.settings.warpConfEncrypted)\n                }\n                updateSettings(\n                    appState.settings.copy(\n                        warpEnabled = true,\n                        warpStatus = pesan,\n                        warpConfEncrypted = terenkripsi,\n                    )\n                )\n                showMessage(pesan)\n            } catch (e: Exception) {\n                updateSettings(\n                    appState.settings.copy(\n                        warpEnabled = false,\n                        warpStatus = "gagal: ${e.message}",\n                    )\n                )\n                showMessage("WARP gagal: ${e.message}")\n            }\n        }\n    }\n\n    override fun onCreate(savedInstanceState: Bundle?) {')
    ganti(KT / 'MainActivity.kt', '                        darkMode = appState.settings.darkMode,', '                        warpEnabled = appState.settings.warpEnabled && WarpManager.isUp(),\n                        warpStatus = appState.settings.warpStatus,\n                        onToggleWarp = { nyala -> toggleWarp(nyala) },\n                        darkMode = appState.settings.darkMode,')
    ganti(ROOT / "android/app/build.gradle.kts", '        sourceCompatibility = JavaVersion.VERSION_17', '        sourceCompatibility = JavaVersion.VERSION_17\n        isCoreLibraryDesugaringEnabled = true')
    ganti(ROOT / "android/app/build.gradle.kts", '    implementation("com.squareup.okhttp3:okhttp:4.12.0")', '    implementation("com.squareup.okhttp3:okhttp:4.12.0")\n    // Tunnel WireGuard resmi untuk mode WARP (indo.5)\n    implementation("com.wireguard.android:tunnel:1.0.20260102")\n    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")')
    ganti(ROOT / "android/app/src/main/AndroidManifest.xml", '        <provider', '        <service\n            android:name="com.wireguard.android.backend.GoBackend$VpnService"\n            android:exported="false"\n            android:permission="android.permission.BIND_VPN_SERVICE">\n            <intent-filter>\n                <action android:name="android.net.VpnService" />\n            </intent-filter>\n        </service>\n\n        <provider')

    print("patch avatar+usage+repo+keyboard+grup+clone-update selesai")


if __name__ == "__main__":
    main()
