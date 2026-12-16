(() => {
  const state = {
    view: "home",
    snap: null,
    chatThreads: [],
    activeThreadId: null,
    chatMessages: [],
    pendingActions: [],
    remoteAgentTyping: false,
    speechState: "idle", // idle | playing | paused
    speakingMsgIdx: null,
    txSearch: "",
    txCategory: "all",
    txSort: "date_desc",
    forecast: null,
    forecastChartMode: "debt_gp", // debt_gp | networth_gp
    forecastParams: {
      years: 5,
      strategy: "avalanche",
      use_budget_model: true,
      gross_annual: 135000,
      est_rent: 1800,
      est_utilities: 175,
      est_food: 650,
      est_other_living: 600,
      est_savings: 400,
      est_invest: 300,
      equity_shares: 0,
      equity_share_price: 0,
      custom_items: [],
      lump_sum: 0,
      expected_return_pct: 8.0,
      inflation_pct: 3.0,
      real_dollars: true,
    },
    addingDebt: false,
    nelnetExpanded: false,
    busy: false,
    expandedToolKey: null,
    replyingTo: null,
    pendingAttachments: [],
  };

  const SLICE_PALETTE = [
    "#6b8aff", "#34d399", "#f472b6", "#fbbf24",
    "#a78bfa", "#38bdf8", "#fb7185", "#94a3b8",
  ];
  const AVATAR_COLORS = [
    "#3b82f6", "#8b5cf6", "#0d9488", "#ea580c",
    "#db2777", "#4f46e5", "#059669", "#64748b",
  ];

  function esc(str) {
    return String(str ?? "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function fmtMoney(v, decimals = 0) {
    const n = Number(v) || 0;
    const sign = n < 0 ? "-$" : "$";
    return sign + Math.abs(n).toLocaleString("en-US", {
      minimumFractionDigits: decimals,
      maximumFractionDigits: decimals,
    });
  }

  function avatarColor(name) {
    let h = 0;
    const s = String(name || "A");
    for (let i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) >>> 0;
    return AVATAR_COLORS[h % AVATAR_COLORS.length];
  }

  function toast(msg) {
    const el = document.getElementById("rm-toast");
    el.textContent = msg;
    el.classList.add("show");
    clearTimeout(toast._t);
    toast._t = setTimeout(() => el.classList.remove("show"), 3200);
  }

  function renderRichBriefing(raw) {
    const lines = String(raw || "")
      .split("\n")
      .map((l) => l.trim())
      .filter((l) => l.length > 0 && !l.startsWith("(Local Summary") && !l.startsWith("*(Local Analytics"));
    if (!lines.length) return `<p class="rm-muted">Click Refresh for today's briefing.</p>`;
    return lines.map((line) => {
      const html = esc(line)
        .replace(/\*\*(.+?)\*\*/g, '<strong style="color:#f8fafc;font-weight:600;">$1</strong>')
        .replace(/^(\d+\.)\s*/, '<span style="display:inline-block;min-width:20px;font-weight:700;color:#6b8aff;">$1</span> ');
      return `<div style="padding:10px 12px;background:#1c2029;border-radius:12px;border:1px solid #282d3a;margin-bottom:8px;font-size:13.5px;line-height:1.55;color:#cbd5e1;">${html}</div>`;
    }).join("");
  }

  function renderChatMarkdown(raw) {
    const cleaned = String(raw || "")
      .replace(/^\*\(Local Analytics Mode[^)]*\)\*\s*/gm, "")
      .replace(/_\(Agent note:[^)]*\)_/g, "")
      .trim();
    if (!cleaned) return "";

    const fmtInline = (s) => esc(s)
      .replace(/`([^`]+)`/g, '<code class="rm-md-code">$1</code>')
      .replace(/\*\*(.+?)\*\*/g, "<strong>$1</strong>")
      .replace(/(^|[^*])\*([^*\n]+)\*(?!\*)/g, "$1<em>$2</em>");

    const lines = cleaned.split("\n");
    const out = [];
    let inUl = false;
    const closeUl = () => { if (inUl) { out.push("</ul>"); inUl = false; } };

    for (const rawLine of lines) {
      const trimmed = rawLine.trim();
      if (!trimmed) {
        closeUl();
        out.push('<div style="height:6px;"></div>');
        continue;
      }
      const mHead = trimmed.match(/^#{1,4}\s+(.+)$/);
      if (mHead) {
        closeUl();
        out.push(`<div class="rm-md-h">${fmtInline(mHead[1])}</div>`);
        continue;
      }
      if (/^---+$/.test(trimmed)) {
        closeUl();
        out.push('<hr style="border:none;border-top:1px solid rgba(255,255,255,0.1);margin:8px 0;"/>');
        continue;
      }
      const mLi = trimmed.match(/^(?:[-*•])\s+(.+)$/);
      if (mLi) {
        if (!inUl) { out.push('<ul class="rm-md-ul">'); inUl = true; }
        out.push(`<li>${fmtInline(mLi[1])}</li>`);
        continue;
      }
      closeUl();
      out.push(`<div>${fmtInline(trimmed)}</div>`);
    }
    closeUl();
    return out.join("");
  }

  function extractClientFallbackViz(rawText) {
    let text = String(rawText || "");
    const extraViz = [];
    const wrapDoc = (frag) => {
      if (/<html|<!doctype/i.test(frag)) return frag;
      return `<!DOCTYPE html><html><head><meta charset="utf-8"><style>*{box-sizing:border-box}html,body{margin:0;padding:0;background:#111317;color:#f8fafc;font-family:system-ui,-apple-system,sans-serif;overflow-x:hidden}svg{max-width:100%;height:auto;display:block}</style></head><body>${frag}</body></html>`;
    };
    text = text.replace(/```(?:html|svg)\s*\n([\s\S]*?)```/gi, (m, code) => {
      if (/<(?:svg|div|canvas|table)/i.test(code)) {
        extraViz.push({ title: "Interactive Chart", html: wrapDoc(code), height: 380 });
        return "";
      }
      return m;
    });
    const divIdx = text.search(/<div\b[^>]*style\s*=/i);
    if (divIdx >= 0 && /<(?:svg|canvas)/i.test(text.slice(divIdx))) {
      const frag = text.slice(divIdx);
      extraViz.push({ title: "Interactive Chart", html: wrapDoc(frag), height: 390 });
      text = text.slice(0, divIdx).trim();
    }
    return { text, extraViz };
  }

  function fmtBytes(n) {
    const b = Number(n) || 0;
    if (b >= 1024 * 1024) return `${(b / (1024 * 1024)).toFixed(1)} MB`;
    if (b >= 1024) return `${Math.round(b / 1024)} KB`;
    return `${b} B`;
  }

  function formatChatTime(raw) {
    if (!raw) return "";
    const d = new Date(String(raw).replace(" ", "T"));
    if (isNaN(d.getTime())) return String(raw).slice(5, 16);
    return d.toLocaleString("en-US", { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
  }

  function splitReplyQuote(raw) {
    const s = String(raw || "");
    if (!s.startsWith("> ")) return { quote: null, body: s };
    const idx = s.indexOf("\n\n");
    if (idx > 2) return { quote: s.slice(2, idx).trim(), body: s.slice(idx + 2).trim() };
    return { quote: null, body: s };
  }

  async function api(path, opts = {}) {
    const token = state.snap && state.snap.settings && state.snap.settings.webhook_token;
    const headers = { "Content-Type": "application/json", ...(opts.headers || {}) };
    if (token) headers["X-Webhook-Token"] = token;
    const res = await fetch(path, {
      ...opts,
      headers,
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || `HTTP ${res.status}`);
    return data;
  }

  async function loadBootstrap() {
    try {
      const [snap, chat] = await Promise.all([
        api("/api/dashboard"),
        api("/api/chat").catch(() => ({ messages: [] })),
      ]);
      state.snap = snap;
      state.chatThreads = chat.threads || [];
      state.activeThreadId = chat.thread_id || (state.chatThreads[0] && state.chatThreads[0].id) || null;
      state.chatMessages = chat.messages || [];
      state.pendingActions = chat.pending_actions || [];
      state.remoteAgentTyping = !!chat.agent_typing;
      if (snap.profile && snap.profile.gross_annual) {
        state.forecastParams.gross_annual = Number(snap.profile.gross_annual);
      }
      if (snap.payoff_plan) {
        const sp = snap.payoff_plan;
        state.forecastParams = {
          ...state.forecastParams,
          strategy: sp.strategy || "avalanche",
          gross_annual: sp.gross_annual ?? state.forecastParams.gross_annual,
          est_rent: sp.est_rent ?? state.forecastParams.est_rent,
          est_utilities: sp.est_utilities ?? state.forecastParams.est_utilities,
          est_food: sp.est_food ?? state.forecastParams.est_food,
          est_other_living: sp.est_other_living ?? state.forecastParams.est_other_living,
          est_savings: sp.est_savings ?? state.forecastParams.est_savings,
          est_invest: sp.est_invest ?? state.forecastParams.est_invest,
          equity_shares: sp.equity_shares ?? state.forecastParams.equity_shares ?? 0,
          equity_share_price: sp.equity_share_price ?? state.forecastParams.equity_share_price ?? 0,
          custom_items: sp.custom_items || [],
          lump_sum: sp.lump_sum ?? 0,
          years: sp.years ?? 5,
        };
      }
      render();
      startLiveCdcStream((snap.settings && snap.settings.webhook_token) || "");
    } catch (err) {
      document.getElementById("stage").innerHTML =
        `<div class="rm-card"><p class="rm-muted">Could not load data: ${esc(err.message)}</p></div>`;
    }
  }

  let cdcSource = null;
  function updateTypingIndicatorInPlace() {
    if (state.view !== "agent") return;
    const slot = document.getElementById("agent-typing-slot");
    const sendBtn = document.getElementById("btn-chat-send");
    const active = !!(state.busy || state.remoteAgentTyping);
    if (slot) {
      slot.innerHTML = active
        ? `<div class="rm-chat-bubble assistant"><div class="rm-typing-dots"><span></span><span></span><span></span></div></div>`
        : "";
      if (active) {
        const list = document.getElementById("chat-list");
        if (list) list.scrollTop = list.scrollHeight;
      }
    }
    if (sendBtn) {
      sendBtn.textContent = active ? "…" : "Send";
    }
  }

  function rerenderAgentPreservingInput() {
    if (state.view !== "agent") return;
    const inp = document.getElementById("chat-input");
    const draft = inp ? inp.value : "";
    const hadFocus = inp && document.activeElement === inp;
    const selStart = inp ? inp.selectionStart : null;
    const selEnd = inp ? inp.selectionEnd : null;
    render();
    const newInp = document.getElementById("chat-input");
    if (newInp && draft) {
      newInp.value = draft;
      newInp.style.height = "auto";
      newInp.style.height = Math.min(140, newInp.scrollHeight) + "px";
    }
    if (newInp && hadFocus) {
      newInp.focus();
      if (selStart !== null && selEnd !== null) {
        try { newInp.setSelectionRange(selStart, selEnd); } catch (_) {}
      }
    }
  }

  function startLiveCdcStream(token) {
    if (cdcSource) { try { cdcSource.close(); } catch (_) {} cdcSource = null; }
    const url = `/api/cdc/stream?since=latest${token ? `&token=${encodeURIComponent(token)}` : ""}`;
    try {
      cdcSource = new EventSource(url);
      cdcSource.addEventListener("ready", (e) => {
        try {
          const d = JSON.parse(e.data);
          if (typeof d.typing === "boolean" && state.remoteAgentTyping !== d.typing) {
            state.remoteAgentTyping = d.typing;
            updateTypingIndicatorInPlace();
          }
        } catch (_) {}
      });
      cdcSource.addEventListener("typing", (e) => {
        try {
          const d = JSON.parse(e.data);
          const next = !!d.typing;
          if (state.remoteAgentTyping !== next) {
            state.remoteAgentTyping = next;
            updateTypingIndicatorInPlace();
          }
        } catch (_) {}
      });
      cdcSource.addEventListener("cdc", async (e) => {
        let ev = null;
        try { ev = JSON.parse(e.data); } catch (_) { return; }
        if (!ev || !ev.table_name) return;

        if (ev.table_name === "chat_messages" || ev.table_name === "pending_actions" || ev.table_name === "chat_threads") {
          try {
            const q = state.activeThreadId ? `?thread_id=${encodeURIComponent(state.activeThreadId)}` : "";
            const chat = await api(`/api/chat${q}`);
            state.chatThreads = chat.threads || state.chatThreads;
            state.activeThreadId = chat.thread_id || state.activeThreadId;
            state.chatMessages = chat.messages || [];
            state.pendingActions = chat.pending_actions || [];
            if (typeof chat.agent_typing === "boolean") state.remoteAgentTyping = chat.agent_typing;
            rerenderAgentPreservingInput();
          } catch (_) {}
        } else if (["transactions", "debts", "debt_payments", "budgets", "investments", "weekly_reports", "payoff_plan", "profile"].includes(ev.table_name)) {
          try {
            state.snap = await api("/api/dashboard");
            if (ev.table_name === "payoff_plan" && state.snap.payoff_plan) {
              const sp = state.snap.payoff_plan;
              state.forecastParams = {
                ...state.forecastParams,
                strategy: sp.strategy || state.forecastParams.strategy,
                gross_annual: sp.gross_annual ?? state.forecastParams.gross_annual,
                est_rent: sp.est_rent ?? state.forecastParams.est_rent,
                est_utilities: sp.est_utilities ?? state.forecastParams.est_utilities,
                est_food: sp.est_food ?? state.forecastParams.est_food,
                est_other_living: sp.est_other_living ?? state.forecastParams.est_other_living,
                est_savings: sp.est_savings ?? state.forecastParams.est_savings,
                est_invest: sp.est_invest ?? state.forecastParams.est_invest,
                equity_shares: sp.equity_shares ?? state.forecastParams.equity_shares ?? 0,
                equity_share_price: sp.equity_share_price ?? state.forecastParams.equity_share_price ?? 0,
                custom_items: sp.custom_items || [],
                lump_sum: sp.lump_sum ?? state.forecastParams.lump_sum,
                years: sp.years ?? state.forecastParams.years,
              };
              if (state.view === "forecast") {
                loadForecast();
                return;
              }
            }
            if (state.view !== "agent") render();
          } catch (_) {}
        }
      });
    } catch (_) {}
  }

  let _forecastTimer = null;
  let _forecastReqSeq = 0;
  function scheduleForecast(delayMs = 80, opts = {}) {
    clearTimeout(_forecastTimer);
    _forecastTimer = setTimeout(() => loadForecast(opts), delayMs);
  }

  async function loadForecast(opts = {}) {
    const seq = ++_forecastReqSeq;
    const patchOnly = !!opts.patchOnly;
    const payload = {
      ...state.forecastParams,
      ...(opts.trials ? { trials: opts.trials } : {}),
    };
    try {
      const fc = await api("/api/analytics/forecast", {
        method: "POST",
        body: JSON.stringify(payload),
      });
      if (seq !== _forecastReqSeq) return; // drop stale out-of-order response
      state.forecast = fc;
      if (state.view === "forecast") {
        if (patchOnly && patchForecastInPlace(fc)) return;
        render();
      }
    } catch (err) {
      if (seq === _forecastReqSeq) toast(`Forecast error: ${err.message}`);
    }
  }

  function greeting() {
    const h = new Date().getHours();
    if (h < 12) return "Good morning, Justin";
    if (h < 18) return "Good afternoon, Justin";
    return "Good evening, Justin";
  }

  // ---------------- CLEAN SVG CHARTS ----------------

  let _cumSpendMeta = null;

  function svgCumulativeSpend(snap) {
    const today = new Date();
    const curPrefix = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, "0")}`;
    const monthLabel = today.toLocaleString("en-US", { month: "short" });
    const curDays = new Array(32).fill(0);
    (snap.recent_transactions || []).forEach((t) => {
      if ((t.tx_type || "expense") !== "expense") return;
      const dStr = String(t.date || "");
      const day = parseInt(dStr.slice(8, 10), 10);
      if (day >= 1 && day <= 31 && dStr.startsWith(curPrefix)) curDays[day] += Number(t.amount || 0);
    });
    const curDay = today.getDate();
    const cum = [];
    let acc = 0;
    for (let d = 1; d <= curDay; d++) {
      acc += curDays[d];
      cum.push({ day: d, daily: curDays[d], cum: acc });
    }
    const anSum = (snap.analytics && snap.analytics.summary) || {};
    const budget = Number(anSum.total_monthly_budget || (snap.analytics && snap.analytics.total_monthly_budget) || 2500);
    const maxY = Math.max(400, budget, acc * 1.15);
    const W = 520, H = 155, padR = 46, plotW = W - padR, plotH = H - 22;
    const xFor = (d) => ((d - 1) / 30) * plotW;
    const yFor = (v) => plotH - (v / maxY) * (plotH - 10);

    const pts = cum.map((p) => `${xFor(p.day).toFixed(1)},${yFor(p.cum).toFixed(1)}`);
    const path = pts.length ? `M ${pts.join(" L ")}` : "";
    const area = pts.length ? `M 0,${plotH} L ${pts.join(" L ")} L ${xFor(cum.length).toFixed(1)},${plotH} Z` : "";
    const lastX = xFor(cum.length || 1);
    const lastY = yFor((cum[cum.length - 1] && cum[cum.length - 1].cum) || 0);
    const yBud = yFor(budget);

    _cumSpendMeta = { cum, budget, monthLabel, W, H, plotW, plotH, maxY };

    return `
      <div class="rm-gp-wrap" id="cum-spend-wrap">
        <svg id="cum-spend-svg" viewBox="0 0 ${W} ${H}" style="width:100%;height:auto;display:block;margin-top:10px;">
          <line x1="0" y1="${yBud}" x2="${plotW}" y2="${yBud}" stroke="#334155" stroke-width="1.2" stroke-dasharray="5 4"/>
          <text x="${plotW + 6}" y="${yBud + 4}" font-size="10.5" fill="#94a3b8">${fmtMoney(budget)}</text>
          <line x1="0" y1="${plotH}" x2="${plotW}" y2="${plotH}" stroke="#242833" stroke-width="1"/>
          ${area ? `<path d="${area}" fill="rgba(107,138,255,0.18)"/>` : ""}
          ${path ? `<path d="${path}" fill="none" stroke="#6b8aff" stroke-width="3" stroke-linecap="round"/>` : ""}
          <circle cx="${lastX}" cy="${lastY}" r="5" fill="#16181e" stroke="#6b8aff" stroke-width="3"/>
          <line id="cum-hover-line" x1="0" y1="6" x2="0" y2="${plotH}" stroke="#94a3b8" stroke-width="1.2" stroke-dasharray="4 3" style="display:none;pointer-events:none;"/>
          <circle id="cum-hover-dot" cx="0" cy="0" r="5.5" fill="#6b8aff" stroke="#f8fafc" stroke-width="2" style="display:none;pointer-events:none;"/>
          <rect id="cum-hover-hit" x="0" y="0" width="${plotW}" height="${plotH}" style="fill:transparent;cursor:crosshair;"/>
          <text x="0" y="${H - 4}" font-size="10.5" fill="#64748b">1st</text>
          <text x="${(plotW * 0.5).toFixed(0)}" y="${H - 4}" font-size="10.5" fill="#64748b">16th</text>
          <text x="${(plotW - 18).toFixed(0)}" y="${H - 4}" font-size="10.5" fill="#64748b">31st</text>
        </svg>
        <div class="rm-gp-tooltip" id="cum-hover-tip" style="display:none;min-width:190px;"></div>
      </div>
    `;
  }

  function bindCumulativeSpendHover() {
    const svg = document.getElementById("cum-spend-svg");
    const hit = document.getElementById("cum-hover-hit");
    const vline = document.getElementById("cum-hover-line");
    const dot = document.getElementById("cum-hover-dot");
    const tip = document.getElementById("cum-hover-tip");
    if (!svg || !hit || !vline || !dot || !tip || !_cumSpendMeta || !_cumSpendMeta.cum.length) return;

    const meta = _cumSpendMeta;
    const showAt = (clientX) => {
      const rect = svg.getBoundingClientRect();
      if (!rect.width) return;
      const svgX = ((clientX - rect.left) / rect.width) * meta.W;
      const rawDay = Math.round(1 + (Math.max(0, Math.min(meta.plotW, svgX)) / meta.plotW) * 30);
      const clampedDay = Math.max(1, Math.min(meta.cum.length, rawDay));
      const pt = meta.cum[clampedDay - 1];
      if (!pt) return;

      const cx = ((pt.day - 1) / 30) * meta.plotW;
      const cy = meta.plotH - (pt.cum / meta.maxY) * (meta.plotH - 10);

      vline.setAttribute("x1", cx.toFixed(1));
      vline.setAttribute("x2", cx.toFixed(1));
      vline.style.display = "";
      dot.setAttribute("cx", cx.toFixed(1));
      dot.setAttribute("cy", cy.toFixed(1));
      dot.style.display = "";

      const rem = meta.budget - pt.cum;
      tip.innerHTML = `
        <div class="rm-gp-tip-head">
          <span>${esc(meta.monthLabel)} ${pt.day}</span>
          <span style="font-size:11px;color:#94a3b8;font-weight:500;">Day ${pt.day}</span>
        </div>
        <div class="rm-gp-tip-row">
          <span style="color:#94a3b8;">Spent that day</span>
          <strong class="num" style="color:#f8fafc;">${fmtMoney(pt.daily, 2)}</strong>
        </div>
        <div class="rm-gp-tip-row">
          <span style="color:#94a3b8;">Month-to-date</span>
          <strong class="num" style="color:#6b8aff;">${fmtMoney(pt.cum, 2)}</strong>
        </div>
        <div class="rm-gp-tip-row">
          <span style="color:#94a3b8;">Budget left</span>
          <strong class="num" style="color:${rem >= 0 ? "#34d399" : "#fb7185"};">${fmtMoney(rem, 0)}</strong>
        </div>
      `;
      tip.style.display = "block";
      const px = (cx / meta.W) * rect.width;
      const tipW = tip.offsetWidth || 200;
      const leftPx = (px + 14 + tipW > rect.width) ? Math.max(4, px - tipW - 12) : (px + 12);
      tip.style.left = `${Math.round(leftPx)}px`;
    };

    hit.addEventListener("mousemove", (e) => showAt(e.clientX));
    hit.addEventListener("touchmove", (e) => {
      if (e.touches && e.touches[0]) showAt(e.touches[0].clientX);
    }, { passive: true });
    hit.addEventListener("mouseleave", () => {
      vline.style.display = "none";
      dot.style.display = "none";
      tip.style.display = "none";
    });
  }

  function svgDonut(slices, centerTop, centerVal, size = 210) {
    const clean = slices.filter((s) => s.value > 0.01).sort((a, b) => b.value - a.value);
    const total = clean.reduce((a, b) => a + b.value, 0);
    if (total <= 0.01) return `<p class="rm-muted">No spending yet this month.</p>`;

    const R = size * 0.37, strokeW = size * 0.14, C = 2 * Math.PI * R, cx = size / 2, cy = size / 2;
    let offset = 0;
    const arcs = clean.map((s, idx) => {
      const len = (s.value / total) * C;
      const gap = clean.length > 1 ? 3 : 0;
      const dash = `${Math.max(1, len - gap)} ${C}`;
      const dashOffset = -offset;
      offset += len;
      return `<circle cx="${cx}" cy="${cy}" r="${R}" fill="none" stroke="${s.color || SLICE_PALETTE[idx % SLICE_PALETTE.length]}" stroke-width="${strokeW}" stroke-dasharray="${dash}" stroke-dashoffset="${dashOffset}" transform="rotate(-90 ${cx} ${cy})"/>`;
    }).join("");

    return `
      <svg viewBox="0 0 ${size} ${size}" style="width:${size}px;height:${size}px;display:block;margin:0 auto;">
        ${arcs}
        <text x="${cx}" y="${cy - 10}" text-anchor="middle" font-size="10.5" font-weight="600" fill="#94a3b8" letter-spacing="0.06em">${esc(centerTop)}</text>
        <text x="${cx}" y="${cy + 16}" text-anchor="middle" font-size="22" font-weight="700" fill="#f8fafc">${esc(centerVal)}</text>
      </svg>
    `;
  }

  function collectForecastEvents(fc, maxM) {
    const byMonth = new Map();
    const pushEv = (m, ev) => {
      if (m == null || isNaN(m) || m < 0 || m > maxM) return;
      const key = Math.round(Number(m));
      if (!byMonth.has(key)) byMonth.set(key, []);
      byMonth.get(key).push(ev);
    };

    for (const a of (fc.account_payoffs || [])) {
      const pm = Number(a.paid_off_month);
      if (!pm || pm > maxM) continue;
      const cat = String(a.category || "").toLowerCase();
      const color = cat === "credit card" ? "#6b8aff" : cat === "student loan" ? "#a78bfa" : "#fbbf24";
      pushEv(pm, {
        kind: "payoff",
        priority: cat === "credit card" ? 2 : 3,
        color,
        label: `${a.name} paid off`,
      });
    }

    const ms = fc.milestones || {};
    if (ms.cards_paid_off && ms.cards_paid_off.reached && ms.cards_paid_off.months <= maxM) {
      pushEv(ms.cards_paid_off.months, { kind: "milestone", priority: 2, color: "#6b8aff", label: "★ All Credit Cards Paid Off" });
    }
    if (ms.net_worth_zero && ms.net_worth_zero.reached && ms.net_worth_zero.months <= maxM) {
      pushEv(ms.net_worth_zero.months, { kind: "milestone", priority: 1, color: "#fbbf24", label: "★ Net Worth Crosses $0" });
    }
    if (ms.debt_free && ms.debt_free.reached && ms.debt_free.months <= maxM) {
      pushEv(ms.debt_free.months, { kind: "milestone", priority: 0, color: "#34d399", label: "★ 100% Debt-Free!" });
    }
    if (ms.net_worth_100k && ms.net_worth_100k.reached && ms.net_worth_100k.months <= maxM) {
      pushEv(ms.net_worth_100k.months, { kind: "milestone", priority: 1, color: "#34d399", label: "★ Net Worth Hits $100k" });
    }

    for (const [, list] of byMonth) {
      list.sort((a, b) => a.priority - b.priority);
    }
    return byMonth;
  }

  let _gpChartMeta = null;

  function svgGpForecastChart(fc) {
    const tl = (fc && fc.timeline) || [];
    if (tl.length < 2) return `<p class="rm-muted">Running Gaussian Process forecast…</p>`;

    const isDebtMode = state.forecastChartMode === "debt_gp";
    const kMean = isDebtMode ? "gp_debt_mean" : "gp_nw_mean";
    const kLo1 = isDebtMode ? "gp_debt_lo1" : "gp_nw_lo1";
    const kHi1 = isDebtMode ? "gp_debt_hi1" : "gp_nw_hi1";
    const kLo2 = isDebtMode ? "gp_debt_lo1" : "gp_nw_lo2";
    const kHi2 = isDebtMode ? "gp_debt_hi2" : "gp_nw_hi2";
    const mainColor = isDebtMode ? "#fb7185" : "#6b8aff";
    const bandFill = isDebtMode ? "#fb7185" : "#6b8aff";

    const allVals = tl.flatMap((p) => [p[kLo2] ?? 0, p[kHi2] ?? 0, 0]);
    const minY = isDebtMode ? 0 : Math.min(...allVals);
    const maxY = Math.max(1000, ...allVals);
    const spanY = Math.max(1000, maxY - minY);
    const maxM = Math.max(1, tl[tl.length - 1].month);

    const W = 620, H = 242, padL = 60, padR = 16, padT = 16, padB = 28;
    const plotW = W - padL - padR, plotH = H - padT - padB;
    const xFor = (m) => padL + (m / maxM) * plotW;
    const yFor = (v) => padT + plotH - ((v - minY) / spanY) * plotH;

    const polyBand = (hiKey, loKey) => {
      const top = tl.map((p) => `${xFor(p.month).toFixed(1)},${yFor(p[hiKey] ?? 0).toFixed(1)}`);
      const bot = [...tl].reverse().map((p) => `${xFor(p.month).toFixed(1)},${yFor(p[loKey] ?? 0).toFixed(1)}`);
      return `M ${top.join(" L ")} L ${bot.join(" L ")} Z`;
    };
    const lineOf = (key) => "M " + tl.map((p) => `${xFor(p.month).toFixed(1)},${yFor(p[key] ?? 0).toFixed(1)}`).join(" L ");

    const yZero = yFor(0);
    const gridTicks = [0, 0.25, 0.5, 0.75, 1].map((f) => {
      const v = minY + f * spanY;
      const y = yFor(v);
      const lbl = Math.abs(v) >= 1000 ? `${v < 0 ? "-" : ""}$${Math.round(Math.abs(v) / 1000)}k` : fmtMoney(v);
      return `<line x1="${padL}" y1="${y}" x2="${W - padR}" y2="${y}" stroke="#242833" stroke-width="1"/>
              <text x="${padL - 8}" y="${y + 4}" text-anchor="end" font-size="10.5" fill="#94a3b8">${lbl}</text>`;
    }).join("");

    const xTicks = tl.filter((p) => p.month % 12 === 0).map((p) =>
      `<text x="${xFor(p.month)}" y="${H - 6}" text-anchor="middle" font-size="11" fill="#94a3b8">${p.month === 0 ? "Now" : `Yr ${p.month / 12}`}</text>`
    ).join("");

    // Default event markers placed directly on the GP curve
    const eventsByMonth = collectForecastEvents(fc, maxM);
    const eventMarkersSvg = [...eventsByMonth.entries()].map(([m, evs]) => {
      const pt = tl[m] || tl.find((p) => p.month === m);
      if (!pt) return "";
      const cx = xFor(pt.month).toFixed(1);
      const cy = yFor(pt[kMean] ?? 0).toFixed(1);
      const topEv = evs[0];
      return `
        <g data-event-month="${m}">
          <circle cx="${cx}" cy="${cy}" r="8" fill="${topEv.color}" opacity="0.22" style="pointer-events:none;"/>
          <circle class="rm-gp-marker" data-marker-m="${m}" cx="${cx}" cy="${cy}" r="4.5" fill="${topEv.color}" stroke="#111317" stroke-width="1.8"/>
        </g>`;
    }).join("");

    // Save chart geometry for interactive hover handler
    _gpChartMeta = { tl, eventsByMonth, isDebtMode, kMean, mainColor, W, H, padL, padR, padT, padB, plotW, plotH, maxM, minY, spanY };

    return `
      <div class="rm-gp-wrap" id="gp-chart-wrap">
        <svg id="gp-chart-svg" viewBox="0 0 ${W} ${H}" style="width:100%;height:auto;display:block;margin-top:8px;">
          ${gridTicks}
          ${!isDebtMode && yZero >= padT && yZero <= padT + plotH ? `<line x1="${padL}" y1="${yZero}" x2="${W - padR}" y2="${yZero}" stroke="#34d399" stroke-width="1.4" stroke-dasharray="6 4"/>` : ""}
          <path d="${polyBand(kHi2, kLo2)}" fill="${bandFill}" opacity="0.12"/>
          <path d="${polyBand(kHi1, kLo1)}" fill="${bandFill}" opacity="0.24"/>
          <path d="${lineOf(kMean)}" fill="none" stroke="${mainColor}" stroke-width="3" stroke-linecap="round"/>
          ${!isDebtMode ? `<path d="${lineOf("inv_p50")}" fill="none" stroke="#34d399" stroke-width="1.8" stroke-dasharray="4 4"/>` : ""}
          ${eventMarkersSvg}
          <line id="gp-hover-line" x1="0" y1="${padT}" x2="0" y2="${padT + plotH}" stroke="#94a3b8" stroke-width="1.2" stroke-dasharray="4 3" style="display:none;pointer-events:none;"/>
          <circle id="gp-hover-dot" cx="0" cy="0" r="6" fill="${mainColor}" stroke="#f8fafc" stroke-width="2.2" style="display:none;pointer-events:none;"/>
          <rect id="gp-hover-hit" x="${padL}" y="${padT}" width="${plotW}" height="${plotH}" style="fill:transparent;cursor:crosshair;"/>
          ${xTicks}
        </svg>
        <div class="rm-gp-tooltip" id="gp-hover-tip" style="display:none;"></div>
      </div>
      <div style="display:flex;flex-wrap:wrap;gap:16px;margin-top:10px;font-size:12px;color:#94a3b8;">
        <span style="display:inline-flex;align-items:center;gap:6px;"><span style="width:12px;height:3px;background:${mainColor};display:inline-block;"></span>GP Posterior Mean μ(t)</span>
        <span style="display:inline-flex;align-items:center;gap:6px;"><span style="width:12px;height:8px;background:${bandFill};opacity:0.35;border-radius:3px;display:inline-block;"></span>±1σ / ±2σ GP Uncertainty</span>
        <span style="display:inline-flex;align-items:center;gap:6px;"><span style="width:8px;height:8px;border-radius:50%;background:#34d399;box-shadow:0 0 0 3px rgba(52,211,153,0.22);display:inline-block;"></span>Payoff / Milestone Events</span>
        ${!isDebtMode ? `<span style="display:inline-flex;align-items:center;gap:6px;"><span style="width:12px;height:2px;background:#34d399;display:inline-block;"></span>Investments (P50)</span>` : ""}
      </div>
    `;
  }

  function bindForecastChartHover() {
    const wrap = document.getElementById("gp-chart-wrap");
    const svg = document.getElementById("gp-chart-svg");
    const hit = document.getElementById("gp-hover-hit");
    const vline = document.getElementById("gp-hover-line");
    const dot = document.getElementById("gp-hover-dot");
    const tip = document.getElementById("gp-hover-tip");
    if (!wrap || !svg || !hit || !vline || !dot || !tip || !_gpChartMeta) return;

    const meta = _gpChartMeta;
    let activeMarkerM = null;

    const showAtClientX = (clientX) => {
      const rect = svg.getBoundingClientRect();
      if (!rect.width) return;
      const svgX = ((clientX - rect.left) / rect.width) * meta.W;
      const frac = Math.max(0, Math.min(1, (svgX - meta.padL) / meta.plotW));
      const targetM = Math.round(frac * meta.maxM);
      const pt = meta.tl[targetM] || meta.tl.reduce((best, p) => Math.abs(p.month - targetM) < Math.abs(best.month - targetM) ? p : best, meta.tl[0]);
      if (!pt) return;

      const cx = meta.padL + (pt.month / meta.maxM) * meta.plotW;
      const val = pt[meta.kMean] ?? 0;
      const cy = meta.padT + meta.plotH - ((val - meta.minY) / meta.spanY) * meta.plotH;

      vline.setAttribute("x1", cx.toFixed(1));
      vline.setAttribute("x2", cx.toFixed(1));
      vline.style.display = "";

      const evs = meta.eventsByMonth.get(pt.month) || [];
      dot.setAttribute("cx", cx.toFixed(1));
      dot.setAttribute("cy", cy.toFixed(1));
      dot.setAttribute("fill", evs.length ? evs[0].color : meta.mainColor);
      dot.style.display = "";

      if (activeMarkerM !== pt.month) {
        if (activeMarkerM !== null) {
          const prev = svg.querySelector(`[data-marker-m="${activeMarkerM}"]`);
          if (prev) prev.setAttribute("r", "4.5");
        }
        const cur = svg.querySelector(`[data-marker-m="${pt.month}"]`);
        if (cur) cur.setAttribute("r", "6.8");
        activeMarkerM = pt.month;
      }

      const debtVal = Number(pt.gp_debt_mean ?? pt.debt_p50 ?? 0);
      const debtSigma = Math.max(0, Math.round(((pt.gp_debt_hi1 ?? debtVal) - (pt.gp_debt_lo1 ?? debtVal)) / 2));
      const nwVal = Number(pt.gp_nw_mean ?? pt.p50 ?? 0);
      const invVal = Number(pt.inv_p50 ?? 0);

      const evHtml = evs.length
        ? `<div class="rm-gp-tip-events">${evs.map((e) =>
            `<div class="rm-gp-tip-ev"><span style="width:8px;height:8px;border-radius:50%;background:${e.color};flex-shrink:0;"></span><span>${esc(e.label)}</span></div>`
          ).join("")}</div>`
        : "";

      tip.innerHTML = `
        <div class="rm-gp-tip-head">
          <span>${esc(pt.date || `Month ${pt.month}`)}</span>
          <span style="font-size:11px;color:#94a3b8;font-weight:500;">${pt.month === 0 ? "Now" : `Mo ${pt.month}`}</span>
        </div>
        <div class="rm-gp-tip-row">
          <span style="color:#94a3b8;">Remaining Debt</span>
          <strong class="num" style="color:#fb7185;">${fmtMoney(debtVal)}${debtSigma > 50 ? ` <span style="font-weight:400;color:#94a3b8;font-size:11px;">±${fmtMoney(debtSigma)}</span>` : ""}</strong>
        </div>
        <div class="rm-gp-tip-row">
          <span style="color:#94a3b8;">Net Worth</span>
          <strong class="num" style="color:${nwVal >= 0 ? "#34d399" : "#e2e8f0"};">${fmtMoney(nwVal)}</strong>
        </div>
        ${invVal > 0 ? `<div class="rm-gp-tip-row"><span style="color:#94a3b8;">Investments</span><strong class="num" style="color:#6b8aff;">${fmtMoney(invVal)}</strong></div>` : ""}
        ${evHtml}
      `;
      tip.style.display = "block";

      // Position tooltip cleanly on right or left of cursor so it never clips
      const px = (cx / meta.W) * rect.width;
      const tipW = tip.offsetWidth || 230;
      const leftPx = (px + 16 + tipW > rect.width) ? Math.max(4, px - tipW - 14) : (px + 14);
      tip.style.left = `${Math.round(leftPx)}px`;
    };

    hit.addEventListener("mousemove", (e) => showAtClientX(e.clientX));
    hit.addEventListener("touchmove", (e) => {
      if (e.touches && e.touches[0]) showAtClientX(e.touches[0].clientX);
    }, { passive: true });
    hit.addEventListener("mouseleave", () => {
      vline.style.display = "none";
      dot.style.display = "none";
      tip.style.display = "none";
      if (activeMarkerM !== null) {
        const prev = svg.querySelector(`[data-marker-m="${activeMarkerM}"]`);
        if (prev) prev.setAttribute("r", "4.5");
        activeMarkerM = null;
      }
    });
  }

  // ---------------- 4 CLEAN VIEWS ----------------

  function renderHome(snap) {
    const an = snap.analytics || {};
    const anSum = an.summary || {};
    const dc = snap.debt_comparison || {};
    const txs = snap.recent_transactions || [];
    const totalInv = (snap.investments || []).reduce((a, b) => a + Number(b.balance || 0), 0);
    const totalDebt = Number(dc.total_debt || 0);
    const totalCards = (snap.debts || []).filter((d) => String(d.category || "").toLowerCase() === "credit card").reduce((a, b) => a + Number(b.balance || 0), 0);
    const totalLoans = (snap.debts || []).filter((d) => String(d.category || "").toLowerCase() === "student loan").reduce((a, b) => a + Number(b.balance || 0), 0);
    const totalMiscDebts = (snap.debts || []).filter((d) => {
      const cat = String(d.category || "").toLowerCase();
      return cat !== "credit card" && cat !== "student loan";
    }).reduce((a, b) => a + Number(b.balance || 0), 0);
    const mtdSpend = Number(anSum.mtd_total_spend ?? an.total_mtd_spend ?? 0);
    const totalBudget = Number(anSum.total_monthly_budget ?? an.total_monthly_budget ?? 1);
    const dailySafe = Number(anSum.daily_safe_to_spend ?? an.daily_safe_to_spend ?? 0);
    const todaySpend = Number(anSum.today_spend ?? an.today_spend ?? 0);
    const pctUsed = Math.min(100, (mtdSpend / Math.max(1, totalBudget)) * 100);
    const latestBrief = (snap.daily_summaries || [])[0];

    const recentRows = txs.slice(0, 5).map((t) => `
      <div style="display:flex;align-items:center;justify-content:space-between;padding:10px 0;border-bottom:1px solid #242833;">
        <div class="rm-merchant-cell">
          <div class="rm-avatar" style="background:${avatarColor(t.merchant)};">${esc((t.merchant || "?")[0].toUpperCase())}</div>
          <div>
            <div style="font-weight:500;">${esc(t.merchant)}</div>
            <div class="rm-muted" style="font-size:12px;">${esc(t.date)} • ${esc(t.category)}</div>
          </div>
        </div>
        <span class="num" style="font-weight:600;">${fmtMoney(t.amount, 2)}</span>
      </div>
    `).join("");

    return `
      <div class="rm-grid-2">
        <div class="rm-stack">
          <!-- 1. Calm Daily Pulse -->
          <div class="rm-card">
            <div class="rm-card-header" style="margin-bottom:6px;">
              <div>
                <div class="rm-muted">Safe to spend today</div>
                <div class="rm-hero-num num" style="margin-top:4px;">${fmtMoney(dailySafe)}</div>
              </div>
              <span class="rm-badge rm-badge-blue">${fmtMoney(todaySpend, 2)} spent today</span>
            </div>
            <div style="display:flex;justify-content:space-between;font-size:12.5px;color:#94a3b8;margin-top:12px;margin-bottom:6px;">
              <span>Month spend: <strong style="color:#f8fafc;">${fmtMoney(mtdSpend)}</strong></span>
              <span>Budget: ${fmtMoney(totalBudget)}</span>
            </div>
            <div class="rm-bar-track"><div class="rm-bar-fill" style="width:${pctUsed.toFixed(1)}%;"></div></div>
            ${svgCumulativeSpend(snap)}
          </div>

          <!-- 2. Daily Briefing -->
          <div class="rm-card">
            <div class="rm-card-header">
              <div>
                <div class="rm-card-title">Daily Briefing</div>
                ${latestBrief && latestBrief.summary_date ? `<div class="rm-muted" style="font-size:12px;">${esc(latestBrief.summary_date)}</div>` : ""}
              </div>
              <button class="rm-btn-pill" id="btn-gen-brief">Refresh</button>
            </div>
            <div>${latestBrief ? renderRichBriefing(latestBrief.content) : `<p class="rm-muted">Click Refresh to generate today's briefing.</p>`}</div>
          </div>
        </div>

        <div class="rm-stack">
          <!-- 3. Accounts Summary -->
          <div class="rm-card">
            <div class="rm-card-header">
              <div class="rm-card-title">Accounts</div>
              <button class="rm-btn-ghost" id="btn-sync-accounts">Sync now</button>
            </div>
            ${(() => {
              const sp = snap.payoff_plan || {};
              const eqShares = Number(sp.equity_shares || 0);
              const eqPrice = Number(sp.equity_share_price || 0);
              const equityVal = Math.max(0, eqShares * eqPrice);
              const pendingPays = snap.pending_debt_payments || [];
              const pendingHtml = pendingPays.length
                ? `<div style="margin-top:10px;padding:8px 10px;border-radius:10px;background:rgba(52,211,153,0.08);border:1px solid rgba(52,211,153,0.28);font-size:12px;color:#34d399;">
                    Pending payment reflected (awaiting Plaid settlement): ${pendingPays.map((pp) => `<strong>-${fmtMoney(pp.amount, 2)}</strong> ${esc(pp.debt_name || pp.card_last4)}`).join(" • ")}
                  </div>`
                : "";
              return `
            <div class="rm-budget-row"><div style="flex:1;font-weight:500;">Credit Cards</div><div class="num" style="font-weight:600;color:#fb7185;">${fmtMoney(totalCards)}</div></div>
            <div class="rm-budget-row"><div style="flex:1;font-weight:500;">Student Loans (Nelnet)</div><div class="num" style="font-weight:600;">${fmtMoney(totalLoans)}</div></div>
            ${totalMiscDebts > 0 ? `<div class="rm-budget-row"><div style="flex:1;font-weight:500;">Miscellaneous</div><div class="num" style="font-weight:600;color:#fbbf24;">${fmtMoney(totalMiscDebts)}</div></div>` : ""}
            <div class="rm-budget-row"><div style="flex:1;font-weight:500;">Investments (Fidelity)</div><div class="num" style="font-weight:600;color:#34d399;">${fmtMoney(totalInv)}</div></div>
            ${equityVal > 0 ? `<div class="rm-budget-row"><div style="flex:1;font-weight:500;">Company Equity <span class="rm-muted" style="font-size:11.5px;">(${eqShares.toLocaleString("en-US")} sh @ $${eqPrice.toFixed(2)})</span></div><div class="num" style="font-weight:600;color:#a78bfa;">${fmtMoney(equityVal)}</div></div>` : ""}
            <div class="rm-budget-row">
              <div style="flex:1;font-weight:600;">Net Worth</div>
              <div class="num" style="font-weight:700;">${fmtMoney(totalInv + equityVal - totalDebt)}</div>
            </div>${pendingHtml}`;
            })()}
          </div>

          <!-- 4. Recent Activity -->
          <div class="rm-card">
            <div class="rm-card-header">
              <div class="rm-card-title">Recent Spending</div>
              <button class="rm-btn-ghost" data-nav="spend">All →</button>
            </div>
            ${recentRows || `<p class="rm-muted">No transactions synced yet.</p>`}
          </div>
        </div>
      </div>
    `;
  }

  function renderWeeklyReportCard(snap) {
    const reports = snap.weekly_reports || [];
    const wr = reports[0];
    if (!wr) {
      return `
        <div class="rm-card">
          <div class="rm-card-header">
            <div>
              <div class="rm-card-title">Weekly Spending &amp; Habit Report</div>
            </div>
            <button class="rm-btn-pill rm-btn-primary" id="btn-refresh-weekly">Generate Report</button>
          </div>
          <p class="rm-muted">Click Generate Report to analyze your last 7 days vs. your 4-week rolling baseline.</p>
        </div>`;
    }

    const st = wr.status || "on_track";
    const badgeCls = st === "off_track" ? "rm-badge-red" : st === "watch" ? "rm-badge-amber" : "rm-badge-green";
    const badgeTxt = st === "off_track" ? "Off Forecast Pace" : st === "watch" ? "Habit Watch" : "On Track";
    const delay = Number(wr.debt_free_delay_months || 0);
    const extraInt = Number(wr.extra_interest_cost || 0);
    const drift = Number(wr.monthly_drift_dollars || 0);
    const anomalies = wr.anomalies || [];
    const cats = (wr.categories || []).slice(0, 6);
    const maxCat = Math.max(1, ...cats.map((c) => Number(c.this_week || 0)));

    const anomalyRows = anomalies.length
      ? anomalies.map((a) => {
          const sev = a.severity || "watch";
          const sevBadge = sev === "high" ? "rm-badge-red" : sev === "medium" ? "rm-badge-amber" : "rm-badge-blue";
          return `
            <div class="rm-anomaly-row ${esc(sev)}">
              <div style="min-width:0;flex:1;">
                <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;">
                  <span class="rm-badge ${sevBadge}" style="font-size:10px;">${esc(sev.toUpperCase())}</span>
                  <strong style="font-size:13.5px;color:#f8fafc;">${esc(a.title)}</strong>
                </div>
                <div class="rm-muted" style="font-size:12.5px;margin-top:4px;">${esc(a.detail)}</div>
              </div>
              ${Number(a.monthly_impact || 0) >= 20 ? `<div class="num" style="font-size:12px;font-weight:700;color:#fb7185;white-space:nowrap;">+${fmtMoney(a.monthly_impact)}/mo</div>` : ""}
            </div>`;
        }).join("")
      : `<div style="padding:10px 12px;background:#1c2029;border:1px solid rgba(52,211,153,0.3);border-radius:10px;color:#34d399;font-size:13px;">✓ No abnormal spending surges or emerging unhealthy habits detected this week.</div>`;

    const catBars = cats.map((c) => {
      const pct = Math.min(100, Math.round((Number(c.this_week || 0) / maxCat) * 100));
      const col = c.status === "abnormal" ? "#fb7185" : c.status === "elevated" ? "#fbbf24" : "#6b8aff";
      return `
        <div style="margin-bottom:8px;">
          <div style="display:flex;justify-content:space-between;font-size:12.5px;margin-bottom:4px;">
            <span style="color:#e2e8f0;font-weight:500;">${esc(c.category)} <span class="rm-muted" style="font-size:11.5px;">(${c.tx_count}x • avg ${fmtMoney(c.baseline_weekly_avg)}/wk)</span></span>
            <strong class="num" style="color:${col};">${fmtMoney(c.this_week, 2)}</strong>
          </div>
          <div class="rm-bar-track"><div class="rm-bar-fill" style="width:${pct}%;background:${col};"></div></div>
        </div>`;
    }).join("");

    return `
      <div class="rm-card">
        <div class="rm-card-header">
          <div>
            <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap;">
              <div class="rm-card-title">Weekly Spending &amp; Habit Report</div>
              <span class="rm-badge ${badgeCls}">${badgeTxt}</span>
            </div>
            <div class="rm-muted" style="font-size:12px;margin-top:2px;">${esc(wr.week_start)} to ${esc(wr.week_end)}</div>
          </div>
          <button class="rm-btn-pill" id="btn-refresh-weekly" style="padding:6px 12px;font-size:12px;">↻ Refresh</button>
        </div>

        <div class="rm-weekly-grid">
          <div class="rm-weekly-kpi">
            <div class="rm-muted" style="font-size:11.5px;">Spent This Week</div>
            <div class="num" style="font-size:21px;font-weight:700;color:#f8fafc;margin-top:3px;">${fmtMoney(wr.total_spent, 2)}</div>
            <div class="rm-muted" style="font-size:11.5px;margin-top:2px;">4-wk avg: ${fmtMoney(wr.baseline_weekly_avg, 0)}/wk</div>
          </div>
          <div class="rm-weekly-kpi">
            <div class="rm-muted" style="font-size:11.5px;">Projected Monthly Drift</div>
            <div class="num" style="font-size:21px;font-weight:700;color:${drift > 50 ? "#fb7185" : "#34d399"};margin-top:3px;">${drift > 0 ? `+${fmtMoney(drift, 0)}/mo` : "$0/mo"}</div>
            <div class="rm-muted" style="font-size:11.5px;margin-top:2px;">If this week's pace continues</div>
          </div>
          <div class="rm-weekly-kpi">
            <div class="rm-muted" style="font-size:11.5px;">Debt Forecast Impact</div>
            <div class="num" style="font-size:21px;font-weight:700;color:${delay > 0 ? "#fbbf24" : "#34d399"};margin-top:3px;">${delay > 0 ? `+${delay} mo delay` : "On Schedule"}</div>
            <div class="rm-muted" style="font-size:11.5px;margin-top:2px;">${extraInt > 0 ? `+${fmtMoney(extraInt, 0)} extra interest` : "0 extra interest cost"}</div>
          </div>
        </div>

        <div class="rm-grid-2" style="gap:16px;margin-bottom:14px;">
          <div>
            <div style="font-size:12px;font-weight:700;letter-spacing:0.04em;color:#94a3b8;text-transform:uppercase;margin-bottom:8px;">Habit &amp; Deviation Alerts (${anomalies.length})</div>
            ${anomalyRows}
          </div>
          <div>
            <div style="font-size:12px;font-weight:700;letter-spacing:0.04em;color:#94a3b8;text-transform:uppercase;margin-bottom:8px;">Where Money Went (7 Days)</div>
            <div style="background:#1c2029;border:1px solid #282d3a;border-radius:12px;padding:12px 14px;">${catBars || `<p class="rm-muted">No spending logged in the last 7 days.</p>`}</div>
          </div>
        </div>

        <div style="background:#1c2029;border:1px solid #282d3a;border-radius:12px;padding:13px 15px;font-size:13.5px;line-height:1.55;color:#cbd5e1;">
          ${renderChatMarkdown(wr.summary_text || "")}
        </div>
      </div>`;
  }

  function renderSpend(snap) {
    const an = snap.analytics || {};
    const cats = an.category_forecasts || [];
    const activeCats = cats.filter((c) => Number(c.actual_mtd) > 0.01);
    const slices = activeCats.map((c, idx) => ({
      label: c.category,
      value: Number(c.actual_mtd),
      color: SLICE_PALETTE[idx % SLICE_PALETTE.length],
    }));
    const totalMtd = slices.reduce((a, b) => a + b.value, 0);

    // Filterable transactions
    let txs = [...(snap.recent_transactions || [])];
    const allCats = [...new Set(txs.map((t) => t.category).filter(Boolean))].sort();
    const q = state.txSearch.trim().toLowerCase();
    if (q) txs = txs.filter((t) => (t.merchant || "").toLowerCase().includes(q) || (t.category || "").toLowerCase().includes(q));
    if (state.txCategory !== "all") txs = txs.filter((t) => t.category === state.txCategory);
    if (state.txSort === "amt_desc") txs.sort((a, b) => Number(b.amount) - Number(a.amount));
    else if (state.txSort === "amt_asc") txs.sort((a, b) => Number(a.amount) - Number(b.amount));
    else txs.sort((a, b) => String(b.date).localeCompare(String(a.date)));

    const budgetRows = cats.filter((c) => Number(c.budget_limit) > 0 || Number(c.actual_mtd) > 0).map((c) => {
      const over = Number(c.actual_mtd) > Number(c.budget_limit) && Number(c.budget_limit) > 0;
      return `
        <tr>
          <td style="font-weight:500;">${esc(c.category)}</td>
          <td class="right"><input class="rm-dotted-input num budget-input" data-cat="${esc(c.category)}" data-kind="${esc(c.kind)}" value="${Math.round(Number(c.budget_limit || 0))}" /></td>
          <td class="right num" style="font-weight:600;color:${over ? "#fb7185" : "#34d399"};">${fmtMoney(c.actual_mtd)}</td>
        </tr>
      `;
    }).join("");

    const txRows = txs.slice(0, 80).map((t) => `
      <tr>
        <td class="rm-muted num" style="width:86px;">${esc(t.date)}</td>
        <td>
          <div class="rm-merchant-cell">
            <div class="rm-avatar" style="background:${avatarColor(t.merchant)};">${esc((t.merchant || "?")[0].toUpperCase())}</div>
            <span style="font-weight:500;">${esc(t.merchant)}</span>
          </div>
        </td>
        <td><span class="rm-badge rm-badge-neutral">${esc(t.category)}</span></td>
        <td class="right num" style="font-weight:600;">${fmtMoney(t.amount, 2)}</td>
        <td class="right" style="width:38px;"><button class="rm-icon-btn btn-del-tx" data-id="${t.id}" title="Delete">✕</button></td>
      </tr>
    `).join("");

    return `
      <div class="rm-stack">
        ${renderWeeklyReportCard(snap)}

        <div class="rm-grid-2">
          <div class="rm-card">
            <div class="rm-card-header">
              <div class="rm-card-title">Where You Spend</div>
              <span class="rm-badge rm-badge-blue">This month</span>
            </div>
            ${svgDonut(slices, "TOTAL SPEND", fmtMoney(totalMtd), 220)}
            <div style="margin-top:16px;">
              ${slices.slice(0, 6).map((s) => `
                <div style="display:flex;justify-content:space-between;padding:7px 0;border-bottom:1px solid #242833;font-size:13px;">
                  <span style="display:inline-flex;align-items:center;gap:8px;"><span style="width:9px;height:9px;border-radius:50%;background:${s.color};display:inline-block;"></span>${esc(s.label)}</span>
                  <strong class="num">${fmtMoney(s.value, 2)}</strong>
                </div>
              `).join("")}
            </div>
          </div>

          <div class="rm-card" style="padding:18px 20px;">
            <div class="rm-card-header">
              <div class="rm-card-title">Monthly Budgets</div>
            </div>
            <table class="rm-table">
              <thead><tr><th>Category</th><th class="right">Limit ($)</th><th class="right">Actual</th></tr></thead>
              <tbody>${budgetRows}</tbody>
            </table>
          </div>
        </div>

        <!-- Clean Searchable Transactions -->
        <div class="rm-card" style="padding:18px 20px;">
          <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin-bottom:14px;">
            <div class="rm-card-title" style="margin-right:auto;">Transactions (${txs.length})</div>
            <input class="rm-search-pill" id="tx-search" placeholder="Search merchant or category…" value="${esc(state.txSearch)}"/>
            <select class="rm-select" id="tx-cat-filter" style="width:auto;min-width:150px;">
              <option value="all">All categories</option>
              ${allCats.map((c) => `<option value="${esc(c)}" ${state.txCategory === c ? "selected" : ""}>${esc(c)}</option>`).join("")}
            </select>
            <select class="rm-select" id="tx-sort" style="width:auto;">
              <option value="date_desc" ${state.txSort === "date_desc" ? "selected" : ""}>Newest</option>
              <option value="amt_desc" ${state.txSort === "amt_desc" ? "selected" : ""}>Highest $</option>
              <option value="amt_asc" ${state.txSort === "amt_asc" ? "selected" : ""}>Lowest $</option>
            </select>
          </div>
          <table class="rm-table">
            <thead><tr><th>Date</th><th>Merchant</th><th>Category</th><th class="right">Amount</th><th></th></tr></thead>
            <tbody>${txRows || `<tr><td colspan="5" class="rm-muted">No matching transactions.</td></tr>`}</tbody>
          </table>
        </div>
      </div>
    `;
  }

  function buildForecastLeftHtml(fc, p, addDebtBox) {
    const opt = fc.optimization || {};
    const ms = fc.milestones || {};
    const end = fc.end || {};
    const acctPayoffs = fc.account_payoffs || [];
    const maxMo = Math.max(1, ...acctPayoffs.map((a) => a.paid_off_month || 1));

    const isNelnetLoan = (a) => {
      const cat = String(a.category || "").toLowerCase();
      const nm = String(a.name || "").toLowerCase();
      return cat === "student loan" || nm.includes("nelnet");
    };
    const nelnetLoans = acctPayoffs.filter(isNelnetLoan);
    const otherAccounts = acctPayoffs.filter((a) => !isNelnetLoan(a));

    const renderSingleAccountRow = (a, isSubRow = false) => {
      const pct = a.paid_off_month != null ? Math.min(100, Math.max(6, Math.round((a.paid_off_month / maxMo) * 100))) : 100;
      const isCard = a.category === "Credit Card";
      const isTarget = Number(a.monthly_pay_now) > Number(a.min_payment) + 1;
      const trStyle = isSubRow ? `style="background:rgba(107,138,255,0.045);"` : "";
      const tdPad = isSubRow ? `style="padding-left:20px;border-left:2px solid rgba(107,138,255,0.5);"` : "";
      return `
        <tr ${trStyle}>
          <td ${tdPad}>
            <div style="font-weight:${isSubRow ? "500" : "600"};color:${isSubRow ? "#e2e8f0" : "#f8fafc"};font-size:${isSubRow ? "13px" : "14px"};">${esc(a.name)}</div>
            <div class="rm-muted" style="font-size:12px;">${fmtMoney(a.balance, 2)} • <span style="color:${a.apr >= 20 ? "#fb7185" : "#94a3b8"};">${a.apr}% APR</span></div>
            <div class="rm-bar-track" style="margin-top:6px;height:5px;">
              <div class="rm-bar-fill" style="width:${pct}%;background:${isCard ? "#fb7185" : "#6b8aff"};"></div>
            </div>
          </td>
          <td class="right num" style="white-space:nowrap;">
            <div style="font-weight:700;color:${isTarget ? "#6b8aff" : "#f8fafc"};">${fmtMoney(a.monthly_pay_now || a.min_payment)}/mo</div>
            <div class="rm-muted" style="font-size:11px;">${isTarget ? "Active target" : "Min payment"}</div>
          </td>
          <td class="right num" style="font-weight:700;color:#34d399;white-space:nowrap;">${esc(a.paid_off_date)}</td>
          <td class="right num rm-muted" style="white-space:nowrap;">${a.paid_off_month != null ? `${a.paid_off_month} mo` : "—"}</td>
          <td class="right num" style="color:#fbbf24;white-space:nowrap;">${fmtMoney(a.interest_paid)}</td>
        </tr>
      `;
    };

    const scheduleEntries = otherAccounts.map((a) => ({
      sortMo: a.paid_off_month != null ? a.paid_off_month : 9999,
      sortApr: Number(a.apr || 0),
      html: renderSingleAccountRow(a, false),
    }));

    if (nelnetLoans.length === 1) {
      const a = nelnetLoans[0];
      scheduleEntries.push({
        sortMo: a.paid_off_month != null ? a.paid_off_month : 9999,
        sortApr: Number(a.apr || 0),
        html: renderSingleAccountRow(a, false),
      });
    } else if (nelnetLoans.length > 1) {
      const totBal = nelnetLoans.reduce((s, a) => s + Number(a.balance || 0), 0);
      const wApr = totBal > 0 ? nelnetLoans.reduce((s, a) => s + Number(a.balance || 0) * Number(a.apr || 0), 0) / totBal : 0;
      const totPay = nelnetLoans.reduce((s, a) => s + Number(a.monthly_pay_now || a.min_payment || 0), 0);
      const totMin = nelnetLoans.reduce((s, a) => s + Number(a.min_payment || 0), 0);
      const totInt = nelnetLoans.reduce((s, a) => s + Number(a.interest_paid || 0), 0);
      const isTarget = totPay > totMin + 1;
      const hasNullMo = nelnetLoans.some((a) => a.paid_off_month == null);
      const lastLoan = nelnetLoans.reduce((best, a) => ((a.paid_off_month ?? 9999) >= (best.paid_off_month ?? 9999) ? a : best), nelnetLoans[0]);
      const finalMo = hasNullMo ? null : lastLoan.paid_off_month;
      const finalDate = hasNullMo ? ">30 yrs" : lastLoan.paid_off_date;
      const pct = finalMo != null ? Math.min(100, Math.max(6, Math.round((finalMo / maxMo) * 100))) : 100;
      const chevron = state.nelnetExpanded ? "▴" : "▾";
      const subRows = state.nelnetExpanded ? nelnetLoans.map((a) => renderSingleAccountRow(a, true)).join("") : "";

      scheduleEntries.push({
        sortMo: finalMo != null ? finalMo : 9999,
        sortApr: wApr,
        html: `
          <tr id="fc-nelnet-group-row" style="cursor:pointer;" title="Click to toggle individual Nelnet loan breakdown">
            <td>
              <div style="display:flex;align-items:center;gap:8px;font-weight:600;color:#f8fafc;">
                <span>Nelnet Student Loans</span>
                <span class="rm-badge" style="font-size:11px;padding:2px 7px;background:#1c2029;color:#94a3b8;">${nelnetLoans.length} loans ${chevron}</span>
              </div>
              <div class="rm-muted" style="font-size:12px;">${fmtMoney(totBal, 2)} • ${wApr.toFixed(2)}% avg APR</div>
              <div class="rm-bar-track" style="margin-top:6px;height:5px;">
                <div class="rm-bar-fill" style="width:${pct}%;background:#6b8aff;"></div>
              </div>
            </td>
            <td class="right num" style="white-space:nowrap;">
              <div style="font-weight:700;color:${isTarget ? "#6b8aff" : "#f8fafc"};">${fmtMoney(totPay)}/mo</div>
              <div class="rm-muted" style="font-size:11px;">${isTarget ? "Combined target" : "Combined min"}</div>
            </td>
            <td class="right num" style="font-weight:700;color:#34d399;white-space:nowrap;">${esc(finalDate)}</td>
            <td class="right num rm-muted" style="white-space:nowrap;">${finalMo != null ? `${finalMo} mo` : "—"}</td>
            <td class="right num" style="color:#fbbf24;white-space:nowrap;">${fmtMoney(totInt)}</td>
          </tr>
          ${subRows}
        `,
      });
    }

    scheduleEntries.sort((a, b) => (a.sortMo - b.sortMo) || (b.sortApr - a.sortApr));
    const accountRows = scheduleEntries.map((e) => e.html).join("");

    return `
            <!-- Gaussian Process Debt & Wealth Optimization Chart -->
            <div class="rm-card">
              <div class="rm-card-header" style="margin-bottom:8px;">
                <div>
                  <div class="rm-muted">
                    ${state.forecastChartMode === "debt_gp"
                      ? `Gaussian Process Debt Payoff (${p.strategy.toUpperCase()})`
                      : `${fc.years}-Year Net Worth GP (${fc.real_dollars ? "Real $" : "Nominal"})`}
                  </div>
                  <div class="rm-hero-num num" style="margin-top:4px;color:${state.forecastChartMode === "debt_gp" ? "#34d399" : "#f8fafc"};">
                    ${state.forecastChartMode === "debt_gp" ? esc(ms.debt_free ? ms.debt_free.date : "—") : fmtMoney(end.gp_nw_mean || end.p50 || 0)}
                  </div>
                  <div class="rm-muted" style="font-size:12.5px;margin-top:4px;">
                    Optimal <strong style="color:#34d399;">${esc((opt.recommended_strategy || "avalanche").toUpperCase())}</strong> saves <strong>${fmtMoney(opt.interest_saved_vs_minimums || 0)}</strong> vs minimums
                    ${opt.interest_saved_vs_snowball > 10 ? ` (+${fmtMoney(opt.interest_saved_vs_snowball)} vs Snowball)` : ""}
                    • Every +$100/mo saves <strong>${fmtMoney(opt.extra_100_interest_saved || 0)}</strong>
                  </div>
                </div>
                <div class="rm-segmented">
                  <button class="rm-seg-btn ${state.forecastChartMode === "debt_gp" ? "active" : ""}" data-gp-mode="debt_gp">Debt GP</button>
                  <button class="rm-seg-btn ${state.forecastChartMode === "networth_gp" ? "active" : ""}" data-gp-mode="networth_gp">Net Worth GP</button>
                </div>
              </div>
              ${svgGpForecastChart(fc)}
              <div style="display:grid;grid-template-columns:repeat(4,1fr);gap:10px;margin-top:16px;">
                <div style="background:#1c2029;border-radius:12px;padding:10px 12px;">
                  <div class="rm-muted" style="font-size:11px;">Cards Paid Off</div>
                  <div style="font-weight:700;color:#6b8aff;margin-top:2px;">${esc(ms.cards_paid_off ? ms.cards_paid_off.date : "—")}</div>
                </div>
                <div style="background:#1c2029;border-radius:12px;padding:10px 12px;">
                  <div class="rm-muted" style="font-size:11px;">100% Debt-Free</div>
                  <div style="font-weight:700;color:#34d399;margin-top:2px;">${esc(ms.debt_free ? ms.debt_free.date : "—")}</div>
                </div>
                <div style="background:#1c2029;border-radius:12px;padding:10px 12px;">
                  <div class="rm-muted" style="font-size:11px;">Net Worth &gt; $0</div>
                  <div style="font-weight:700;color:#f8fafc;margin-top:2px;">${esc(ms.net_worth_zero ? ms.net_worth_zero.date : "—")}</div>
                </div>
                <div style="background:#1c2029;border-radius:12px;padding:10px 12px;">
                  <div class="rm-muted" style="font-size:11px;">Year ${fc.years} Portfolio</div>
                  <div style="font-weight:700;color:#a78bfa;margin-top:2px;">${fmtMoney(end.inv_p50 || 0)}</div>
                </div>
              </div>
            </div>

            ${addDebtBox}

            <!-- Single Unified Payoff Schedule (NO duplicate Accounts card!) -->
            <div class="rm-card" style="padding:18px 20px;">
              <div class="rm-card-header">
                <div>
                  <div class="rm-card-title">Payoff Schedule (${acctPayoffs.length} accounts • ${fmtMoney(fc.start.debt)})</div>
                </div>
                <button class="rm-btn-pill" id="btn-open-add-debt" style="padding:6px 12px;font-size:12px;">+ Add</button>
              </div>
              <table class="rm-table">
                <thead>
                  <tr>
                    <th>Account</th>
                    <th class="right">Monthly Pay</th>
                    <th class="right">Payoff Date</th>
                    <th class="right">Months</th>
                    <th class="right">Total Interest</th>
                  </tr>
                </thead>
                <tbody>${accountRows || `<tr><td colspan="5" class="rm-muted">No active debt accounts.</td></tr>`}</tbody>
              </table>
            </div>`;
  }

  function patchForecastInPlace(fc) {
    const leftEl = document.getElementById("fc-left-col");
    const badgeEl = document.getElementById("fc-budget-badge");
    const netEl = document.getElementById("fc-netpay-line");
    if (!leftEl) return false;

    const fp = fc.params || {};
    const deficit = Number(fp.cashflow_surplus || 0) < 0;
    leftEl.innerHTML = buildForecastLeftHtml(fc, state.forecastParams, "");
    if (badgeEl) {
      badgeEl.className = `rm-badge ${deficit ? "rm-badge-coral" : "rm-badge-green"}`;
      badgeEl.textContent = deficit ? `Deficit ${fmtMoney(fp.cashflow_surplus)}` : `${fmtMoney(fp.monthly_debt_budget || 0)}/mo debt`;
    }
    if (netEl) {
      netEl.innerHTML = `Net pay <strong style="color:#f8fafc;">${fmtMoney(fp.monthly_net_pay || 0)}/mo</strong> − estimates = <strong style="color:#34d399;">${fmtMoney(fp.extra_monthly || 0)}/mo extra</strong>`;
    }
    bindForecastChartHover();
    leftEl.querySelectorAll("[data-gp-mode]").forEach((b) => b.addEventListener("click", () => {
      state.forecastChartMode = b.dataset.gpMode;
      patchForecastInPlace(state.forecast);
    }));
    document.getElementById("fc-nelnet-group-row")?.addEventListener("click", () => {
      state.nelnetExpanded = !state.nelnetExpanded;
      patchForecastInPlace(state.forecast);
    });
    document.getElementById("btn-open-add-debt")?.addEventListener("click", () => { state.addingDebt = !state.addingDebt; render(); });
    return true;
  }

  function renderForecast(snap) {
    const fc = state.forecast;
    const p = state.forecastParams;
    const savedPlan = snap.payoff_plan || null;

    if (!fc) {
      setTimeout(() => loadForecast(), 10);
      return `<div class="rm-card"><p class="rm-muted">Running Gaussian Process debt &amp; wealth optimization…</p></div>`;
    }

    const fp = fc.params || {};
    const deficit = Number(fp.cashflow_surplus || 0) < 0;

    const customRows = (p.custom_items || []).map((ci, idx) => `
      <div style="display:flex;align-items:center;justify-content:space-between;background:#1c2029;border:1px solid #282d3a;border-radius:10px;padding:7px 10px;font-size:12.5px;">
        <span>${esc(ci.name)}</span>
        <div style="display:flex;align-items:center;gap:8px;">
          <strong class="num">${fmtMoney(ci.amount)}/mo</strong>
          <button class="rm-icon-btn btn-del-custom" data-cidx="${idx}" style="width:22px;height:22px;font-size:11px;">✕</button>
        </div>
      </div>
    `).join("");

    const addDebtBox = state.addingDebt ? `
      <div class="rm-card" style="margin-bottom:14px;">
        <div class="rm-card-title" style="margin-bottom:10px;">Add Debt Account</div>
        <div class="rm-form-grid">
          <div class="rm-field"><label>Name</label><input class="rm-input" id="nd-name" placeholder="Account name"/></div>
          <div class="rm-field"><label>Category</label><select class="rm-select" id="nd-cat"><option>Credit Card</option><option>Student Loan</option><option>Personal Loan</option></select></div>
          <div class="rm-field"><label>Balance ($)</label><input class="rm-input" id="nd-bal" type="number" step="0.01"/></div>
          <div class="rm-field"><label>APR (%)</label><input class="rm-input" id="nd-apr" type="number" step="0.01"/></div>
          <div class="rm-field"><label>Min/mo ($)</label><input class="rm-input" id="nd-min" type="number" step="0.01"/></div>
        </div>
        <div style="margin-top:12px;display:flex;gap:8px;">
          <button class="rm-btn-pill rm-btn-primary" id="btn-save-debt">Save</button>
          <button class="rm-btn-pill" id="btn-cancel-debt">Cancel</button>
        </div>
      </div>
    ` : "";

    return `
      <div class="rm-stack">
        ${savedPlan ? `
          <div class="rm-card" style="border-color:rgba(52,211,153,0.38);background:rgba(52,211,153,0.06);padding:14px 20px;">
            <div style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;font-size:13.5px;">
              <div>
                <span class="rm-badge rm-badge-green" style="margin-right:8px;">Saved Payoff Plan</span>
                <strong>${esc(savedPlan.strategy.toUpperCase())}</strong> • Debt Budget <strong>${fmtMoney(savedPlan.monthly_debt_budget || 0)}/mo</strong> → Debt-Free <strong style="color:#34d399;">${esc(savedPlan.debt_free_date)}</strong>
              </div>
              <span class="rm-muted" style="font-size:12px;">Saved ${esc(savedPlan.saved_at || "")}</span>
            </div>
          </div>
        ` : ""}

        <div class="rm-grid-2-wide">
          <div class="rm-stack" id="fc-left-col">
            ${buildForecastLeftHtml(fc, p, addDebtBox)}
          </div>

          <!-- Right Column: Monthly Estimates & Payoff Plan -->
          <div class="rm-card">
            <div class="rm-card-header">
              <div class="rm-card-title">Monthly Estimates</div>
              <span class="rm-badge ${deficit ? "rm-badge-coral" : "rm-badge-green"}" id="fc-budget-badge">
                ${deficit ? `Deficit ${fmtMoney(fp.cashflow_surplus)}` : `${fmtMoney(fp.monthly_debt_budget || 0)}/mo debt`}
              </span>
            </div>
            <div class="rm-muted" id="fc-netpay-line" style="margin-bottom:14px;font-size:12.5px;">
              Net pay <strong style="color:#f8fafc;">${fmtMoney(fp.monthly_net_pay || 0)}/mo</strong> − estimates = <strong style="color:#34d399;">${fmtMoney(fp.extra_monthly || 0)}/mo extra</strong>
            </div>
            <div class="rm-stack" style="gap:12px;">
              <div class="rm-segmented" style="width:100%;">
                <button class="rm-seg-btn ${p.strategy === "avalanche" ? "active" : ""}" style="flex:1;" data-fc-strat="avalanche">Avalanche (Optimal)</button>
                <button class="rm-seg-btn ${p.strategy === "snowball" ? "active" : ""}" style="flex:1;" data-fc-strat="snowball">Snowball</button>
              </div>
              <div>
                <div style="display:flex;justify-content:space-between;font-size:13px;"><span>Base Salary / Year</span><strong class="num" id="fc-salary-lbl" style="color:#34d399;">${fmtMoney(p.gross_annual || 135000)}/yr</strong></div>
                <input type="range" class="rm-slider" id="fc-salary" min="50000" max="400000" step="2500" value="${p.gross_annual || 135000}"/>
              </div>
              <div>
                <div style="display:flex;justify-content:space-between;font-size:13px;"><span>Rent / Housing</span><strong class="num" id="fc-rent-lbl">${fmtMoney(p.est_rent)}/mo</strong></div>
                <input type="range" class="rm-slider" id="fc-rent" min="0" max="4500" step="50" value="${p.est_rent}"/>
              </div>
              <div>
                <div style="display:flex;justify-content:space-between;font-size:13px;"><span>Food &amp; Groceries</span><strong class="num" id="fc-food-lbl">${fmtMoney(p.est_food)}/mo</strong></div>
                <input type="range" class="rm-slider" id="fc-food" min="0" max="2000" step="25" value="${p.est_food}"/>
              </div>
              <div>
                <div style="display:flex;justify-content:space-between;font-size:13px;"><span>Utilities &amp; Bills</span><strong class="num" id="fc-util-lbl">${fmtMoney(p.est_utilities)}/mo</strong></div>
                <input type="range" class="rm-slider" id="fc-util" min="0" max="600" step="25" value="${p.est_utilities}"/>
              </div>
              <div>
                <div style="display:flex;justify-content:space-between;font-size:13px;"><span>Other Living</span><strong class="num" id="fc-other-lbl">${fmtMoney(p.est_other_living)}/mo</strong></div>
                <input type="range" class="rm-slider" id="fc-other" min="0" max="2000" step="50" value="${p.est_other_living}"/>
              </div>
              <div>
                <div style="display:flex;justify-content:space-between;font-size:13px;"><span>Cash Savings (4% HYSA)</span><strong class="num" id="fc-sav-lbl">${fmtMoney(p.est_savings)}/mo</strong></div>
                <input type="range" class="rm-slider" id="fc-sav" min="0" max="2500" step="50" value="${p.est_savings}"/>
              </div>
              <div>
                <div style="display:flex;justify-content:space-between;font-size:13px;"><span>Monthly Investing</span><strong class="num" id="fc-inv-lbl">${fmtMoney(p.est_invest)}/mo</strong></div>
                <input type="range" class="rm-slider" id="fc-inv" min="0" max="2500" step="50" value="${p.est_invest}"/>
              </div>
              <div>
                <div style="display:flex;justify-content:space-between;font-size:13px;"><span>One-Time Lump Sum</span><strong class="num" id="fc-lump-lbl">${fmtMoney(p.lump_sum || 0)}</strong></div>
                <input type="range" class="rm-slider" id="fc-lump" min="0" max="15000" step="500" value="${p.lump_sum || 0}"/>
              </div>

              <div style="border-top:1px solid #242833;padding-top:12px;">
                ${(() => {
                  const curEqVal = (Number(p.equity_shares) || 0) * (Number(p.equity_share_price) || 0);
                  const savedEqVal = savedPlan ? (Number(savedPlan.equity_shares || 0) * Number(savedPlan.equity_share_price || 0)) : 0;
                  const eqDelta = curEqVal - savedEqVal;
                  const deltaColor = eqDelta > 0 ? "#34d399" : eqDelta < 0 ? "#fb7185" : "#94a3b8";
                  const deltaText = Math.abs(eqDelta) >= 1 ? `${eqDelta > 0 ? "+" : ""}${fmtMoney(eqDelta)}` : "$0";
                  return `
                <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:8px;">
                  <span style="font-size:12.5px;font-weight:600;color:#f8fafc;">Company Equity</span>
                  <strong class="num" id="fc-eq-total-lbl" style="font-size:13px;color:${deltaColor};">${deltaText}</strong>
                </div>
                <div style="display:flex;align-items:center;gap:8px;margin-bottom:8px;">
                  <span class="rm-muted" style="font-size:12.5px;white-space:nowrap;">Total Shares</span>
                  <input class="rm-input" id="fc-eq-shares" type="number" min="0" step="1" placeholder="e.g. 10000" value="${p.equity_shares || ""}" style="padding:6px 10px;font-size:13px;"/>
                </div>
                <div>
                  <div style="display:flex;justify-content:space-between;font-size:13px;"><span>Value / Share</span><strong class="num" id="fc-eq-price-lbl" style="color:#a78bfa;">$${Number(p.equity_share_price || 0).toFixed(2)}/sh = ${fmtMoney(curEqVal)}</strong></div>
                  <input type="range" class="rm-slider" id="fc-eq-price" min="0" max="250" step="0.5" value="${p.equity_share_price || 0}"/>
                </div>`;
                })()}
              </div>

              <div style="border-top:1px solid #242833;padding-top:10px;">
                <div style="font-size:12px;color:#94a3b8;margin-bottom:6px;">Custom Estimates</div>
                <div class="rm-stack" style="gap:6px;margin-bottom:8px;">${customRows}</div>
                <div style="display:flex;gap:6px;">
                  <input class="rm-input" id="fc-custom-name" placeholder="Label" style="padding:7px 10px;font-size:12.5px;"/>
                  <input class="rm-input" id="fc-custom-amt" type="number" placeholder="$/mo" style="width:88px;padding:7px 10px;font-size:12.5px;"/>
                  <button class="rm-btn-pill" id="btn-add-custom" style="padding:7px 12px;">Add</button>
                </div>
              </div>

              <div style="display:flex;justify-content:space-between;align-items:center;padding-top:4px;">
                <span class="rm-muted" style="font-size:12px;">Return ${p.expected_return_pct}% • CPI ${p.inflation_pct}%</span>
                <button class="rm-btn-pill" id="fc-real-toggle" style="padding:6px 12px;font-size:12px;">${p.real_dollars ? "Real $" : "Nominal $"}</button>
              </div>

              <button class="rm-btn-pill rm-btn-primary" id="btn-save-payoff-plan" style="width:100%;">
                Save
              </button>
            </div>
          </div>
        </div>
      </div>
    `;
  }

  // Desktop Web Speech Synthesis with Pause / Resume / Stop
  function speakDesktopText(rawText, msgIdx) {
    if (!("speechSynthesis" in window)) {
      toast("Browser speech synthesis unavailable");
      return;
    }
    if (state.speakingMsgIdx === msgIdx && state.speechState !== "idle") {
      togglePauseDesktopSpeech();
      return;
    }
    window.speechSynthesis.cancel();
    const cleaned = String(rawText || "")
      .replace(/\*\(Local Analytics Mode[^)]*\)\*/g, "")
      .replace(/_\(Agent note:[^)]*\)_/g, "")
      .replace(/[*`#]/g, "")
      .trim();
    if (!cleaned) return;
    const utt = new SpeechSynthesisUtterance(cleaned);
    utt.onend = () => { state.speechState = "idle"; state.speakingMsgIdx = null; if (state.view === "agent") render(); };
    utt.onerror = () => { state.speechState = "idle"; state.speakingMsgIdx = null; if (state.view === "agent") render(); };
    state.speechState = "playing";
    state.speakingMsgIdx = msgIdx;
    window.speechSynthesis.speak(utt);
    if (state.view === "agent") render();
  }

  function togglePauseDesktopSpeech() {
    if (!("speechSynthesis" in window)) return;
    if (state.speechState === "playing") {
      window.speechSynthesis.pause();
      state.speechState = "paused";
    } else if (state.speechState === "paused") {
      window.speechSynthesis.resume();
      state.speechState = "playing";
    }
    if (state.view === "agent") render();
  }

  function stopDesktopSpeech() {
    if ("speechSynthesis" in window) window.speechSynthesis.cancel();
    state.speechState = "idle";
    state.speakingMsgIdx = null;
    if (state.view === "agent") render();
  }

  function renderAgent() {
    const actionMap = new Map((state.pendingActions || []).map((a) => [Number(a.id), a]));

    const renderResolvedPill = (a) => {
      const live = actionMap.get(Number(a.id)) || a;
      const status = live.status || "pending";
      if (status === "pending") return "";
      const color = status === "confirmed" ? "#34d399" : status === "failed" ? "#fb7185" : "#94a3b8";
      const icon = status === "confirmed" ? "✓ Confirmed" : status === "failed" ? "✕ Failed" : "✕ Cancelled";
      return `<div style="margin-top:6px;font-size:11.5px;color:${color};opacity:0.9;">${icon}: ${esc(live.summary)}</div>`;
    };

    const openPending = (state.pendingActions || [])
      .filter((a) => a.status === "pending")
      .sort((a, b) => Number(a.id) - Number(b.id));

    const groupedPendingCard = openPending.length ? (() => {
      const n = openPending.length;
      const idsAttr = openPending.map((a) => a.id).join(",");
      const rows = openPending.map((a) => `
        <div style="display:flex;align-items:flex-start;justify-content:space-between;gap:10px;padding:6px 0;${n > 1 ? "border-bottom:1px solid rgba(255,255,255,0.06);" : ""}">
          <div>
            <div style="font-size:13px;font-weight:600;color:#f8fafc;">${n > 1 ? "• " : ""}${esc(a.summary)}</div>
            <div class="rm-muted" style="font-size:11px;margin-top:2px;">${esc(a.action)} • #${a.id}</div>
          </div>
          ${n > 1 ? `<button class="rm-icon-btn btn-cancel-action" data-action-id="${a.id}" title="Skip this change" style="width:24px;height:24px;font-size:12px;">✕</button>` : ""}
        </div>`).join("");
      const busyDis = (state.busy || state.remoteAgentTyping) ? "disabled" : "";
      return `
        <div class="rm-confirm-card pending" style="max-width:78%;align-self:flex-start;width:100%;">
          <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:4px;">
            <span style="font-size:11px;font-weight:700;letter-spacing:0.06em;color:#fbbf24;">${n > 1 ? `CONFIRM ${n} CHANGES` : "CONFIRM CHANGE"}</span>
            <span class="rm-badge rm-badge-amber">Review Required</span>
          </div>
          ${rows}
          <div style="display:flex;gap:8px;margin-top:10px;">
            <button class="rm-btn-pill rm-btn-primary" id="btn-confirm-all-actions" data-action-ids="${idsAttr}" ${busyDis} style="padding:7px 14px;font-size:12px;">${n > 1 ? `Confirm All (${n})` : "Confirm &amp; Apply"}</button>
            <button class="rm-btn-pill" id="btn-cancel-all-actions" data-action-ids="${idsAttr}" ${busyDis} style="padding:7px 14px;font-size:12px;">${n > 1 ? "Cancel All" : "Cancel"}</button>
          </div>
        </div>`;
    })() : "";

    const bubbles = (state.chatMessages || []).map((m, idx) => {
      let artifacts = { tool_steps: [], visualizations: [], pending_actions: [], attachments: [] };
      try { if (m.artifacts_json) artifacts = JSON.parse(m.artifacts_json); } catch (_) {}
      const steps = artifacts.tool_steps || [];
      const staged = artifacts.pending_actions || [];
      const atts = artifacts.attachments || [];
      const { quote, body: rawBody } = splitReplyQuote(m.content);
      const { text: body, extraViz } = m.role === "assistant" ? extractClientFallbackViz(rawBody) : { text: rawBody, extraViz: [] };
      const vizs = [...(artifacts.visualizations || []), ...extraViz];
      const ts = formatChatTime(m.created_at);

      const attHtml = atts.length ? `
        <div class="rm-msg-attachments">
          ${atts.map((a) => {
            const isImg = String(a.mime_type || "").startsWith("image/");
            const href = a.url || a.previewUrl || "#";
            if (isImg && href !== "#") {
              return `<a href="${esc(href)}" target="_blank" rel="noopener"><img class="rm-msg-att-img" src="${esc(href)}" alt="${esc(a.name)}"/></a>`;
            }
            const icon = String(a.mime_type || "").includes("pdf") ? "📄" : "📎";
            return `<a class="rm-msg-att-pill" href="${esc(href)}" target="_blank" rel="noopener">${icon} <span>${esc(a.name)}</span> <span style="opacity:0.7;">${fmtBytes(a.size)}</span></a>`;
          }).join("")}
        </div>` : "";

      const quoteBlock = quote
        ? `<div style="background:rgba(0,0,0,0.22);border-left:3px solid rgba(255,255,255,0.45);padding:4px 8px;border-radius:7px;margin-bottom:6px;font-size:11.5px;opacity:0.9;">↩ ${esc(quote)}</div>`
        : "";
      const isThisSpeaking = state.speakingMsgIdx === idx && state.speechState !== "idle";
      const listenBtn = m.role === "assistant"
        ? `<button class="btn-speak-msg" data-speak-idx="${idx}">${isThisSpeaking ? (state.speechState === "paused" ? "▶ Resume" : "⏸ Pause") : "🔊 Listen"}</button>`
        : "";
      const metaRow = `<div class="rm-msg-meta"><span>${esc(ts)}</span><span style="display:inline-flex;gap:10px;align-items:center;">${listenBtn}<button class="btn-reply-msg" data-reply-idx="${idx}">↩ Reply</button></span></div>`;
      const chipsHtml = steps.length
        ? `<div class="rm-tool-chips">${steps.map((s, si) =>
            `<button class="rm-tool-chip" data-tool-key="${idx}-${si}">⚙ ${esc(s.summary || s.tool)}</button>`
          ).join("")}</div>` +
          steps.map((s, si) => state.expandedToolKey === `${idx}-${si}`
            ? `<div class="rm-tool-detail"><strong>${esc(s.tool)}</strong>\n${esc(s.input || "")}\n\n--- Output ---\n${esc(s.output || "")}</div>`
            : ""
          ).join("")
        : "";
      const vizHtml = vizs.map((v) => `
        <div class="rm-viz-frame-card">
          <div class="rm-viz-frame-head">
            <span>${esc(v.title || "Visualization")}</span>
            <span class="rm-badge rm-badge-blue">Live Artifact</span>
          </div>
          <iframe class="rm-viz-iframe" sandbox="allow-scripts" style="height:${Math.max(240, Math.min(680, Number(v.height) || 380))}px;" srcdoc="${esc(v.html)}"></iframe>
        </div>
      `).join("");
      const resolvedHtml = staged.map(renderResolvedPill).join("");

      if (m.role === "user") {
        return `<div class="rm-chat-bubble user">${quoteBlock}${attHtml}${renderChatMarkdown(body)}${metaRow}</div>`;
      }
      return `<div style="align-self:flex-start;max-width:${vizs.length ? "96%" : "78%"};width:${vizs.length ? "100%" : "auto"};">${chipsHtml}<div class="rm-chat-bubble assistant" style="max-width:100%;">${quoteBlock}${renderChatMarkdown(body)}${metaRow}</div>${resolvedHtml}${vizHtml}</div>`;
    }).join("");

    const audioBar = state.speechState !== "idle" ? `
      <div class="rm-audio-bar">
        <span style="color:#c7d2fe;font-weight:600;">${state.speechState === "paused" ? "⏸ Audio paused" : "🔊 Speaking response…"}</span>
        <div style="display:flex;gap:8px;">
          <button class="rm-btn-pill" id="btn-audio-pause" style="padding:5px 11px;font-size:12px;">${state.speechState === "paused" ? "▶ Resume" : "⏸ Pause"}</button>
          <button class="rm-btn-pill" id="btn-audio-stop" style="padding:5px 11px;font-size:12px;">⏹ Stop</button>
        </div>
      </div>` : "";

    const replyBanner = state.replyingTo ? `
      <div style="display:flex;align-items:center;justify-content:space-between;background:#1c2029;border:1px solid #2e3444;border-left:3px solid #6b8aff;border-radius:10px;padding:8px 12px;margin-bottom:10px;">
        <div style="min-width:0;">
          <div style="font-size:11.5px;font-weight:600;color:#6b8aff;">Replying to ${state.replyingTo.role === "user" ? "You" : "Agent"}</div>
          <div class="rm-muted" style="font-size:12px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:540px;">${esc(splitReplyQuote(state.replyingTo.content).body)}</div>
        </div>
        <button class="rm-icon-btn" id="btn-cancel-reply" title="Cancel">✕</button>
      </div>
    ` : "";

    const attachStrip = (state.pendingAttachments || []).length ? `
      <div class="rm-attach-strip">
        ${state.pendingAttachments.map((a, idx) => `
          <div class="rm-attach-chip">
            ${a.previewUrl ? `<img src="${esc(a.previewUrl)}" alt=""/>` : `<span>${String(a.mime_type || "").includes("pdf") ? "📄" : "📎"}</span>`}
            <span class="rm-attach-chip-name" title="${esc(a.name)}">${esc(a.name)}</span>
            <span class="rm-muted" style="font-size:11px;">${fmtBytes(a.size)}</span>
            <button type="button" class="rm-icon-btn btn-remove-att" data-att-idx="${idx}" style="width:20px;height:20px;font-size:11px;" title="Remove">✕</button>
          </div>`).join("")}
      </div>` : "";

    const threads = state.chatThreads || [];
    const threadBar = `
      <div class="rm-thread-bar">
        <button type="button" class="rm-btn-pill rm-btn-primary" id="btn-new-chat" style="padding:5px 11px;font-size:12px;flex-shrink:0;">+ New Chat</button>
        ${threads.map((t) => {
          const isActive = Number(t.id) === Number(state.activeThreadId);
          return `
            <div class="rm-thread-pill ${isActive ? "active" : ""}" data-select-thread="${t.id}">
              <span>${esc(t.title || "New Chat")}</span>
              <span style="opacity:0.55;font-size:11px;">(${Number(t.message_count || 0)})</span>
              <button type="button" class="rm-thread-act btn-rename-thread" data-thread-id="${t.id}" data-thread-title="${esc(t.title || "New Chat")}" title="Rename chat">✎</button>
              <button type="button" class="rm-thread-act btn-delete-thread" data-thread-id="${t.id}" title="Delete chat">✕</button>
            </div>`;
        }).join("")}
      </div>`;

    return `
      <div class="rm-card" id="agent-chat-card" style="display:flex;flex-direction:column;">
        <div class="rm-card-header" style="margin-bottom:10px;">
          <div class="rm-card-title">AI Financial Agent</div>
          <button class="rm-btn-pill" id="btn-clear-chat" style="padding:6px 12px;font-size:12px;">Clear Thread</button>
        </div>

        ${threadBar}

        <div class="rm-chat-list" id="chat-list">
          ${bubbles || `<div class="rm-muted">Start a conversation.</div>`}
          ${groupedPendingCard}
          <div id="agent-typing-slot">${(state.busy || state.remoteAgentTyping) ? `<div class="rm-chat-bubble assistant"><div class="rm-typing-dots"><span></span><span></span><span></span></div></div>` : ""}</div>
        </div>

        ${audioBar}
        ${replyBanner}
        ${attachStrip}
        <form id="chat-form" style="display:flex;gap:8px;align-items:flex-end;">
          <input type="file" id="chat-file-input" multiple accept="image/*,application/pdf,.txt,.md,.csv,.tsv,.json,.xml,.yaml,.yml,.log,.py,.js,.ts,.sql,.html,.css,.rtf,text/*" style="display:none;"/>
          <button type="button" class="rm-btn-pill" id="btn-attach-file" title="Attach image, PDF, CSV, or text file" style="height:40px;padding:0 12px;">📎</button>
          <textarea class="rm-input rm-chat-textarea" id="chat-input" rows="1" placeholder="Ask anything or drop/paste files… (Shift+Enter for newline)"></textarea>
          <button class="rm-btn-pill rm-btn-primary" id="btn-chat-send" type="submit" style="height:40px;">${(state.busy || state.remoteAgentTyping) ? "…" : "Send"}</button>
        </form>
      </div>
    `;
  }

  function renderSettings(snap) {
    const s = snap.settings || {};
    const p = snap.profile || {};
    const items = snap.plaid_items || [];
    const token = s.webhook_token || "";

    return `
      <div class="rm-grid-2">
        <div class="rm-stack">
          <div class="rm-card">
            <div class="rm-card-header">
              <div class="rm-card-title">Plaid Institutions</div>
              <button class="rm-btn-pill rm-btn-primary" id="btn-plaid-sync">Sync All</button>
            </div>
            ${items.map((i) => `
              <div class="rm-budget-row">
                <div style="flex:1;"><div style="font-weight:600;">${esc(i.institution_name)}</div><div class="rm-muted" style="font-size:12px;">${esc(i.item_type)} • ${esc(i.last_synced || "synced")}</div></div>
                <span class="rm-badge rm-badge-green">Linked</span>
              </div>
            `).join("") || `<p class="rm-muted">No institutions linked.</p>`}
          </div>

          <div class="rm-card">
            <div class="rm-card-title" style="margin-bottom:6px;">Live Server CDC Sync (Phone)</div>
            <p class="rm-muted" style="margin-bottom:12px;">Webhook Token for Android Settings → Live Server CDC Sync.</p>
            <div style="display:flex;gap:8px;">
              <input class="rm-input" id="cdc-token-display" value="${esc(token)}" readonly/>
              <button class="rm-btn-pill" id="btn-copy-token">Copy</button>
            </div>
          </div>

          <div class="rm-card">
            <div class="rm-card-header" style="margin-bottom:6px;">
              <div class="rm-card-title">Backup</div>
              <button class="rm-btn-pill" id="btn-export-json">Export backup (JSON)</button>
            </div>
          </div>
        </div>

        <div class="rm-stack">
          <div class="rm-card">
            <div class="rm-card-title" style="margin-bottom:12px;">Income &amp; Tax Profile</div>
            <div class="rm-form-grid">
              <div class="rm-field"><label>Gross Annual ($)</label><input class="rm-input" id="pr-gross" type="number" value="${p.gross_annual || 135000}"/></div>
              <div class="rm-field"><label>State</label><input class="rm-input" id="pr-state" value="${esc(p.state || "CA")}"/></div>
            </div>
            <div style="margin-top:12px;"><button class="rm-btn-pill rm-btn-primary" id="btn-save-profile">Save Income</button></div>
          </div>

          <div class="rm-card">
            <div class="rm-card-title" style="margin-bottom:12px;">Gemini AI</div>
            <div class="rm-stack" style="gap:10px;">
              <div class="rm-field">
                <label>Gemini API Key</label>
                <input class="rm-input" id="set-gemini-key" type="password" placeholder="${s.gemini_api_key_set ? "Saved (enter to replace)" : "AIza…"}"/>
              </div>
              <div class="rm-field">
                <label>Model</label>
                <select class="rm-select" id="set-gemini-model">
                  ${["gemini-3-flash-preview", "gemini-3.5-flash-lite", "gemini-4-hydrogen", "gemini-4-neon", "gemini-4-carbon"].map((m) =>
                    `<option value="${m}" ${s.gemini_model === m ? "selected" : ""}>${m === "gemini-3-flash-preview" ? `${m} (Fast Default)` : m}</option>`
                  ).join("")}
                </select>
              </div>
              <div><button class="rm-btn-pill rm-btn-primary" id="btn-save-settings">Save AI Settings</button></div>
            </div>
          </div>
        </div>
      </div>
    `;
  }

  // ---------------- RENDER & EVENTS ----------------

  function renderTopbar() {
    const titleEl = document.getElementById("topbar-title");
    const centerEl = document.getElementById("topbar-center");
    const rightEl = document.getElementById("topbar-right");
    centerEl.innerHTML = "";
    rightEl.innerHTML = "";

    const titles = {
      home: greeting(),
      spend: "Spending",
      forecast: "Forecast & Payoff Plan",
      agent: "AI Agent",
      settings: "Settings",
    };
    titleEl.textContent = titles[state.view] || "Daikoku";

    if (state.view === "forecast") {
      centerEl.innerHTML = `
        <div class="rm-segmented">
          ${[3, 5, 10].map((y) => `<button class="rm-seg-btn ${state.forecastParams.years === y ? "active" : ""}" data-fc-yr="${y}">${y}Y</button>`).join("")}
        </div>
      `;
    }
  }

  function render() {
    if (!state.snap) return;
    document.querySelectorAll(".rm-nav-item").forEach((b) => {
      b.classList.toggle("active", b.dataset.nav === state.view);
    });
    renderTopbar();

    const stage = document.getElementById("stage");
    const views = {
      home: renderHome,
      spend: renderSpend,
      forecast: renderForecast,
      agent: renderAgent,
      settings: renderSettings,
    };
    stage.innerHTML = (views[state.view] || renderHome)(state.snap);
    bindViewEvents();
  }

  function bindViewEvents() {
    document.querySelectorAll("#stage [data-nav]").forEach((el) => {
      el.addEventListener("click", () => { state.view = el.dataset.nav; render(); });
    });

    const syncBtn = document.getElementById("btn-sync-accounts") || document.getElementById("btn-plaid-sync");
    if (syncBtn) syncBtn.addEventListener("click", triggerPlaidSync);

    const genBrief = document.getElementById("btn-gen-brief");
    if (genBrief) {
      genBrief.addEventListener("click", async () => {
        toast("Generating daily briefing…");
        try {
          const res = await api("/api/summaries/generate", { method: "POST", body: JSON.stringify({}) });
          if (res.daily_summaries && state.snap) state.snap.daily_summaries = res.daily_summaries;
          else await loadBootstrap();
          toast("Briefing updated");
          render();
        } catch (err) { toast(err.message); }
      });
    }

    // Spend controls
    const txSearch = document.getElementById("tx-search");
    if (txSearch) {
      txSearch.addEventListener("input", (e) => {
        state.txSearch = e.target.value;
        render();
        const el = document.getElementById("tx-search");
        if (el) { el.focus(); el.setSelectionRange(el.value.length, el.value.length); }
      });
    }
    document.getElementById("tx-cat-filter")?.addEventListener("change", (e) => { state.txCategory = e.target.value; render(); });
    document.getElementById("tx-sort")?.addEventListener("change", (e) => { state.txSort = e.target.value; render(); });
    document.querySelectorAll(".btn-del-tx").forEach((b) => {
      b.addEventListener("click", async () => {
        const res = await api(`/api/transactions/${b.dataset.id}`, { method: "DELETE" });
        state.snap = res.snapshot;
        toast("Transaction removed");
        render();
      });
    });
    document.querySelectorAll(".budget-input").forEach((inp) => {
      inp.addEventListener("change", async () => {
        const val = parseFloat(inp.value);
        if (isNaN(val) || val < 0) return;
        const res = await api("/api/budgets", {
          method: "POST",
          body: JSON.stringify({ category: inp.dataset.cat, monthly_limit: val, kind: inp.dataset.kind }),
        });
        state.snap = res.snapshot;
        toast(`Updated ${inp.dataset.cat}`);
        render();
      });
    });

    // Forecast & Home controls
    bindCumulativeSpendHover();
    bindForecastChartHover();
    document.querySelectorAll("[data-fc-yr]").forEach((b) => b.addEventListener("click", () => {
      state.forecastParams.years = Number(b.dataset.fcYr);
      loadForecast();
    }));
    document.querySelectorAll("[data-gp-mode]").forEach((b) => b.addEventListener("click", () => {
      state.forecastChartMode = b.dataset.gpMode;
      render();
    }));
    document.querySelectorAll("[data-fc-strat]").forEach((b) => b.addEventListener("click", () => {
      state.forecastParams.strategy = b.dataset.fcStrat;
      loadForecast();
    }));
    const bindSlider = (id, lblId, key, fmt) => {
      const el = document.getElementById(id);
      if (!el) return;
      el.addEventListener("input", (e) => {
        const v = Number(e.target.value);
        const l = document.getElementById(lblId);
        if (l) l.textContent = fmt(v);
        state.forecastParams[key] = v;
        // Live-reactive update while dragging (fast 120-trial in-place patch — never interrupts drag!)
        scheduleForecast(60, { patchOnly: true, trials: 120 });
      });
      el.addEventListener("change", (e) => {
        state.forecastParams[key] = Number(e.target.value);
        // High-precision 400-trial pass on slider release
        scheduleForecast(20, { patchOnly: true, trials: 400 });
      });
    };
    bindSlider("fc-salary", "fc-salary-lbl", "gross_annual", (v) => `${fmtMoney(v)}/yr`);
    bindSlider("fc-rent", "fc-rent-lbl", "est_rent", (v) => `${fmtMoney(v)}/mo`);
    bindSlider("fc-food", "fc-food-lbl", "est_food", (v) => `${fmtMoney(v)}/mo`);
    bindSlider("fc-util", "fc-util-lbl", "est_utilities", (v) => `${fmtMoney(v)}/mo`);
    bindSlider("fc-other", "fc-other-lbl", "est_other_living", (v) => `${fmtMoney(v)}/mo`);
    bindSlider("fc-sav", "fc-sav-lbl", "est_savings", (v) => `${fmtMoney(v)}/mo`);
    bindSlider("fc-inv", "fc-inv-lbl", "est_invest", (v) => `${fmtMoney(v)}/mo`);
    bindSlider("fc-lump", "fc-lump-lbl", "lump_sum", (v) => fmtMoney(v));

    const updateEquityLabels = () => {
      const shares = Number(state.forecastParams.equity_shares) || 0;
      const price = Number(state.forecastParams.equity_share_price) || 0;
      const curVal = shares * price;
      const sp = (state.snap && state.snap.payoff_plan) || null;
      const savedVal = sp ? (Number(sp.equity_shares || 0) * Number(sp.equity_share_price || 0)) : 0;
      const delta = curVal - savedVal;
      const totEl = document.getElementById("fc-eq-total-lbl");
      if (totEl) {
        totEl.style.color = delta > 0 ? "#34d399" : delta < 0 ? "#fb7185" : "#94a3b8";
        totEl.textContent = Math.abs(delta) >= 1 ? `${delta > 0 ? "+" : ""}${fmtMoney(delta)}` : "$0";
      }
      const priceLbl = document.getElementById("fc-eq-price-lbl");
      if (priceLbl) {
        priceLbl.textContent = `$${price.toFixed(2)}/sh = ${fmtMoney(curVal)}`;
      }
    };
    const eqSharesEl = document.getElementById("fc-eq-shares");
    if (eqSharesEl) {
      eqSharesEl.addEventListener("input", () => {
        state.forecastParams.equity_shares = Math.max(0, parseFloat(eqSharesEl.value) || 0);
        updateEquityLabels();
        scheduleForecast(120, { patchOnly: true, trials: 120 });
      });
      eqSharesEl.addEventListener("change", () => {
        state.forecastParams.equity_shares = Math.max(0, parseFloat(eqSharesEl.value) || 0);
        updateEquityLabels();
        scheduleForecast(10, { patchOnly: true, trials: 400 });
      });
    }
    const eqPriceEl = document.getElementById("fc-eq-price");
    if (eqPriceEl) {
      eqPriceEl.addEventListener("input", () => {
        const v = Math.max(0, parseFloat(eqPriceEl.value) || 0);
        state.forecastParams.equity_share_price = v;
        updateEquityLabels();
        scheduleForecast(45, { patchOnly: true, trials: 120 });
      });
      eqPriceEl.addEventListener("change", () => {
        const v = Math.max(0, parseFloat(eqPriceEl.value) || 0);
        state.forecastParams.equity_share_price = v;
        updateEquityLabels();
        scheduleForecast(10, { patchOnly: true, trials: 400 });
      });
    }

    document.getElementById("fc-real-toggle")?.addEventListener("click", () => {
      state.forecastParams.real_dollars = !state.forecastParams.real_dollars;
      loadForecast();
    });
    document.getElementById("btn-add-custom")?.addEventListener("click", () => {
      const name = (document.getElementById("fc-custom-name")?.value || "").trim();
      const amount = parseFloat(document.getElementById("fc-custom-amt")?.value || "");
      if (!name || isNaN(amount)) return toast("Enter label & $/mo");
      state.forecastParams.custom_items = [...(state.forecastParams.custom_items || []), { name, amount }];
      loadForecast();
    });
    document.querySelectorAll(".btn-del-custom").forEach((b) => b.addEventListener("click", () => {
      const idx = Number(b.dataset.cidx);
      state.forecastParams.custom_items = (state.forecastParams.custom_items || []).filter((_, i) => i !== idx);
      loadForecast();
    }));
    document.getElementById("btn-save-payoff-plan")?.addEventListener("click", async () => {
      try {
        const res = await api("/api/payoff-plan", { method: "POST", body: JSON.stringify(state.forecastParams) });
        if (res.snapshot) state.snap = res.snapshot;
        if (res.forecast) state.forecast = res.forecast;
        toast(`Payoff plan saved! Debt-free ${res.payoff_plan.debt_free_date}`);
        render();
      } catch (err) { toast(err.message); }
    });
    document.getElementById("fc-nelnet-group-row")?.addEventListener("click", () => {
      state.nelnetExpanded = !state.nelnetExpanded;
      if (!patchForecastInPlace(state.forecast)) render();
    });
    document.getElementById("btn-open-add-debt")?.addEventListener("click", () => { state.addingDebt = !state.addingDebt; render(); });
    document.getElementById("btn-cancel-debt")?.addEventListener("click", () => { state.addingDebt = false; render(); });
    document.getElementById("btn-save-debt")?.addEventListener("click", async () => {
      const name = document.getElementById("nd-name").value.trim();
      const category = document.getElementById("nd-cat").value;
      const balance = parseFloat(document.getElementById("nd-bal").value);
      const apr = parseFloat(document.getElementById("nd-apr").value) || 0;
      const min_payment = parseFloat(document.getElementById("nd-min").value) || 25;
      if (!name || isNaN(balance) || balance <= 0) return toast("Enter name & balance");
      const res = await api("/api/debts", { method: "POST", body: JSON.stringify({ name, category, balance, apr, min_payment }) });
      state.snap = res.snapshot;
      state.addingDebt = false;
      loadForecast();
    });

    // Weekly Spending Report refresh
    document.getElementById("btn-refresh-weekly")?.addEventListener("click", async (e) => {
      const btn = e.currentTarget;
      btn.disabled = true;
      btn.textContent = "Analyzing…";
      try {
        const res = await api("/api/reports/weekly/generate", { method: "POST", body: "{}" });
        if (res.snapshot) state.snap = res.snapshot;
        toast("Weekly spending & habit report updated!");
        render();
      } catch (err) {
        toast(err.message);
        btn.disabled = false;
        btn.textContent = "↻ Refresh";
      }
    });

    // Agent Chat
    const addFilesToChat = async (fileList) => {
      const files = Array.from(fileList || []);
      if (!files.length) return;
      for (const f of files) {
        if (state.pendingAttachments.length >= 6) {
          toast("Max 6 files per message");
          break;
        }
        if (f.size > 12 * 1024 * 1024) {
          toast(`${f.name} exceeds 12 MB limit`);
          continue;
        }
        const dataUrl = await new Promise((resolve, reject) => {
          const r = new FileReader();
          r.onload = () => resolve(String(r.result || ""));
          r.onerror = () => reject(new Error("Read failed"));
          r.readAsDataURL(f);
        }).catch(() => "");
        if (!dataUrl) continue;
        const comma = dataUrl.indexOf(",");
        const b64 = comma >= 0 ? dataUrl.slice(comma + 1) : dataUrl;
        const mime = f.type || (f.name.toLowerCase().endsWith(".pdf") ? "application/pdf" : "application/octet-stream");
        state.pendingAttachments.push({
          name: f.name,
          mime_type: mime,
          size: f.size,
          data_base64: b64,
          previewUrl: mime.startsWith("image/") ? dataUrl : "",
        });
      }
      rerenderAgentPreservingInput();
    };

    const fileInput = document.getElementById("chat-file-input");
    document.getElementById("btn-attach-file")?.addEventListener("click", () => fileInput?.click());
    fileInput?.addEventListener("change", async (e) => {
      await addFilesToChat(e.target.files);
      e.target.value = "";
    });
    document.querySelectorAll(".btn-remove-att").forEach((b) => b.addEventListener("click", () => {
      const idx = Number(b.dataset.attIdx);
      state.pendingAttachments = state.pendingAttachments.filter((_, i) => i !== idx);
      rerenderAgentPreservingInput();
    }));

    const chatCard = document.getElementById("agent-chat-card");
    if (chatCard) {
      chatCard.addEventListener("dragover", (e) => { e.preventDefault(); chatCard.classList.add("rm-drop-active"); });
      chatCard.addEventListener("dragleave", () => chatCard.classList.remove("rm-drop-active"));
      chatCard.addEventListener("drop", async (e) => {
        e.preventDefault();
        chatCard.classList.remove("rm-drop-active");
        if (e.dataTransfer?.files?.length) await addFilesToChat(e.dataTransfer.files);
      });
    }

    const chatForm = document.getElementById("chat-form");
    if (chatForm) {
      const list = document.getElementById("chat-list");
      if (list) list.scrollTop = list.scrollHeight;
      const chatInp = document.getElementById("chat-input");
      if (chatInp) {
        chatInp.addEventListener("input", () => {
          chatInp.style.height = "auto";
          chatInp.style.height = Math.min(140, chatInp.scrollHeight) + "px";
        });
        chatInp.addEventListener("paste", async (e) => {
          const items = Array.from(e.clipboardData?.items || []);
          const files = items.filter((it) => it.kind === "file").map((it) => it.getAsFile()).filter(Boolean);
          if (files.length) {
            e.preventDefault();
            await addFilesToChat(files);
          }
        });
        chatInp.addEventListener("keydown", (e) => {
          if (e.key === "Enter" && !e.shiftKey) {
            e.preventDefault();
            chatForm.requestSubmit();
          }
        });
      }
      chatForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        const inp = document.getElementById("chat-input");
        const clean = inp.value.trim();
        const attsToSend = [...(state.pendingAttachments || [])];
        if ((!clean && !attsToSend.length) || state.busy) return;
        let finalMsg = clean || `Please analyze the attached file(s): ${attsToSend.map((a) => a.name).join(", ")}`;
        if (state.replyingTo) {
          const who = state.replyingTo.role === "user" ? "You" : "Agent";
          const snippet = splitReplyQuote(state.replyingTo.content).body.replace(/\s+/g, " ").slice(0, 110);
          finalMsg = `> ${who}: ${snippet}\n\n${finalMsg}`;
          state.replyingTo = null;
        }
        state.busy = true;
        state.pendingAttachments = [];
        state.chatMessages.push({
          role: "user",
          content: finalMsg,
          created_at: new Date().toISOString(),
          artifacts_json: attsToSend.length ? JSON.stringify({ attachments: attsToSend.map((a) => ({ name: a.name, mime_type: a.mime_type, size: a.size, previewUrl: a.previewUrl })) }) : "",
        });
        inp.value = "";
        render();
        const clientMsgId = (crypto && crypto.randomUUID) ? crypto.randomUUID() : `web-${Date.now()}-${Math.random().toString(36).slice(2)}`;
        try {
          const res = await api("/api/chat", {
            method: "POST",
            body: JSON.stringify({
              message: finalMsg,
              thread_id: state.activeThreadId,
              client_msg_id: clientMsgId,
              attachments: attsToSend.map((a) => ({ name: a.name, mime_type: a.mime_type, data_base64: a.data_base64 })),
            }),
          });
          if (res.threads) state.chatThreads = res.threads;
          if (res.thread_id) state.activeThreadId = res.thread_id;
          state.chatMessages = res.messages || state.chatMessages;
          if (res.pending_actions) state.pendingActions = res.pending_actions;
          if (res.snapshot) state.snap = res.snapshot;
        } catch (err) { toast(err.message); }
        finally { state.busy = false; render(); }
      });
    }
    document.querySelectorAll(".btn-speak-msg").forEach((b) => b.addEventListener("click", () => {
      const idx = Number(b.dataset.speakIdx);
      const m = state.chatMessages[idx];
      if (m) speakDesktopText(splitReplyQuote(m.content).body, idx);
    }));
    document.getElementById("btn-audio-pause")?.addEventListener("click", togglePauseDesktopSpeech);
    document.getElementById("btn-audio-stop")?.addEventListener("click", stopDesktopSpeech);
    document.getElementById("btn-confirm-all-actions")?.addEventListener("click", async (e) => {
      const btn = e.currentTarget;
      const ids = String(btn.dataset.actionIds || "").split(",").map(Number).filter((x) => x > 0);
      btn.disabled = true;
      try {
        const res = await api("/api/agent/actions/confirm-all", { method: "POST", body: JSON.stringify({ ids }) });
        if (res.pending_actions) state.pendingActions = res.pending_actions;
        if (res.snapshot) {
          state.snap = res.snapshot;
          if (res.snapshot.profile) {
            state.forecastParams.est_rent = res.snapshot.profile.candidate_rent ?? state.forecastParams.est_rent;
            state.forecastParams.est_utilities = res.snapshot.profile.utilities_monthly ?? state.forecastParams.est_utilities;
            state.forecastParams.strategy = res.snapshot.profile.debt_strategy || state.forecastParams.strategy;
          }
        }
        toast(ids.length > 1 ? `Confirmed & applied ${res.confirmed_count || ids.length} changes!` : "Change confirmed and applied!");
        render();
      } catch (err) { toast(err.message); btn.disabled = false; }
    });
    document.getElementById("btn-cancel-all-actions")?.addEventListener("click", async (e) => {
      const btn = e.currentTarget;
      const ids = String(btn.dataset.actionIds || "").split(",").map(Number).filter((x) => x > 0);
      btn.disabled = true;
      try {
        const res = await api("/api/agent/actions/cancel-all", { method: "POST", body: JSON.stringify({ ids }) });
        if (res.pending_actions) state.pendingActions = res.pending_actions;
        toast(ids.length > 1 ? "Cancelled proposed changes" : "Proposed change cancelled");
        render();
      } catch (err) { toast(err.message); btn.disabled = false; }
    });
    document.querySelectorAll(".btn-cancel-action").forEach((b) => b.addEventListener("click", async () => {
      const aid = Number(b.dataset.actionId);
      b.disabled = true;
      try {
        const res = await api(`/api/agent/actions/${aid}/cancel`, { method: "POST", body: "{}" });
        if (res.pending_actions) state.pendingActions = res.pending_actions;
        toast("Skipped proposed change");
        render();
      } catch (err) { toast(err.message); b.disabled = false; }
    }));
    document.querySelectorAll(".btn-reply-msg").forEach((b) => b.addEventListener("click", () => {
      state.replyingTo = state.chatMessages[Number(b.dataset.replyIdx)] || null;
      render();
      document.getElementById("chat-input")?.focus();
    }));
    document.getElementById("btn-cancel-reply")?.addEventListener("click", () => { state.replyingTo = null; render(); });
    document.querySelectorAll("[data-tool-key]").forEach((b) => b.addEventListener("click", () => {
      state.expandedToolKey = state.expandedToolKey === b.dataset.toolKey ? null : b.dataset.toolKey;
      render();
    }));
    document.getElementById("btn-new-chat")?.addEventListener("click", async () => {
      try {
        const res = await api("/api/chats", { method: "POST", body: JSON.stringify({ title: "New Chat" }) });
        state.chatThreads = res.threads || state.chatThreads;
        state.activeThreadId = res.thread_id;
        state.chatMessages = [];
        state.replyingTo = null;
        state.pendingAttachments = [];
        render();
        document.getElementById("chat-input")?.focus();
      } catch (err) { toast(err.message); }
    });
    document.querySelectorAll("[data-select-thread]").forEach((el) => el.addEventListener("click", async (e) => {
      if (e.target.closest(".btn-rename-thread") || e.target.closest(".btn-delete-thread")) return;
      const tid = Number(el.dataset.selectThread);
      if (!tid || tid === Number(state.activeThreadId)) return;
      try {
        const chat = await api(`/api/chat?thread_id=${tid}`);
        state.activeThreadId = chat.thread_id || tid;
        state.chatThreads = chat.threads || state.chatThreads;
        state.chatMessages = chat.messages || [];
        state.pendingActions = chat.pending_actions || state.pendingActions;
        state.replyingTo = null;
        render();
      } catch (err) { toast(err.message); }
    }));
    document.querySelectorAll(".btn-rename-thread").forEach((b) => b.addEventListener("click", async (e) => {
      e.stopPropagation();
      const tid = Number(b.dataset.threadId);
      const cur = b.dataset.threadTitle || "New Chat";
      const next = window.prompt("Rename chat:", cur);
      if (!next || !next.trim() || next.trim() === cur) return;
      try {
        const res = await api(`/api/chats/${tid}`, { method: "PUT", body: JSON.stringify({ title: next.trim() }) });
        state.chatThreads = res.threads || state.chatThreads;
        toast("Chat renamed");
        render();
      } catch (err) { toast(err.message); }
    }));
    document.querySelectorAll(".btn-delete-thread").forEach((b) => b.addEventListener("click", async (e) => {
      e.stopPropagation();
      const tid = Number(b.dataset.threadId);
      if (!window.confirm("Delete this chat and its messages?")) return;
      try {
        const res = await api(`/api/chats/${tid}`, { method: "DELETE" });
        state.chatThreads = res.threads || [];
        state.activeThreadId = res.active_thread_id || (state.chatThreads[0] && state.chatThreads[0].id) || null;
        state.chatMessages = res.messages || [];
        toast("Chat deleted");
        render();
      } catch (err) { toast(err.message); }
    }));
    document.getElementById("btn-clear-chat")?.addEventListener("click", async () => {
      const q = state.activeThreadId ? `?thread_id=${state.activeThreadId}` : "";
      await api(`/api/chat${q}`, { method: "DELETE" });
      state.chatMessages = [];
      render();
    });

    // Settings
    document.getElementById("btn-export-json")?.addEventListener("click", () => {
      window.location.href = "/api/data/export";
    });
    document.getElementById("btn-copy-token")?.addEventListener("click", () => {
      navigator.clipboard?.writeText(document.getElementById("cdc-token-display").value);
      toast("Token copied!");
    });
    document.getElementById("btn-save-profile")?.addEventListener("click", async () => {
      state.snap = await api("/api/profile", {
        method: "POST",
        body: JSON.stringify({
          gross_annual: parseFloat(document.getElementById("pr-gross").value) || 135000,
          state: document.getElementById("pr-state").value.trim().toUpperCase() || "CA",
        }),
      });
      toast("Income profile saved");
      render();
    });
    document.getElementById("btn-save-settings")?.addEventListener("click", async () => {
      const body = { gemini_model: document.getElementById("set-gemini-model").value };
      const key = document.getElementById("set-gemini-key").value.trim();
      if (key) body.gemini_api_key = key;
      await api("/api/settings", { method: "POST", body: JSON.stringify(body) });
      toast("AI settings saved");
      await loadBootstrap();
    });
  }

  async function triggerPlaidSync() {
    try {
      toast("Syncing Plaid institutions…");
      const res = await api("/api/plaid/sync", { method: "POST", body: JSON.stringify({}) });
      if (res.snapshot) state.snap = res.snapshot;
      else await loadBootstrap();
      toast(res.message || "Plaid synced!");
      render();
    } catch (err) { toast(err.message); }
  }

  document.querySelectorAll(".rm-sidebar [data-nav]").forEach((el) => {
    el.addEventListener("click", () => { state.view = el.dataset.nav; render(); });
  });
  document.getElementById("btn-sync-top").addEventListener("click", triggerPlaidSync);

  loadBootstrap();
})();
