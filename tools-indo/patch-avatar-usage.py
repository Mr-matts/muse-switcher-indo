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

    print("patch avatar+usage+repo+keyboard+grup+clone-update selesai")


if __name__ == "__main__":
    main()
