"use strict";
// Browser UI: sessions, turn-based history, live updates, and messaging.
(() => {
  const I18N = {
    "en": {
      "justNow": "Just now",
      "minutesAgo": "{n} min ago",
      "hoursAgo": "{n} hr ago",
      "daysAgo": "{n} days ago",
      "locale": "en",
      "connectTimeout": "Connection timed out; reconnecting",
      "disconnected": "Connection lost",
      "notConnected": "Not connected to the server yet",
      "serverTimeout": "The server did not reply",
      "probeTimeout": "Connection is not responding; reconnecting",
      "failed": "Failed",
      "agentOnline": "Computer agent online",
      "agentOffline": "Computer agent offline",
      "noSessions": "No running sessions",
      "waitAgent": "Waiting for the computer agent…",
      "session": "Session",
      "sessionEnded": "Session ended",
      "exitOffline": "The computer agent is offline. Reconnect before exiting the session.",
      "exitHint": "Exit this AI agent session, as you would in the terminal",
      "working": "Working",
      "idle": "Idle",
      "offlineQueue": "Computer agent offline: new messages stay here and are sent after reconnecting",
      "sessionStopped": "This session is no longer running",
      "tmuxHint": "Sent into the terminal through tmux, exactly as if you typed it.",
      "viewOnly": "View only: this session is not running inside tmux, so the console cannot type into it. Start the agent inside tmux to send messages from here.",
      "loading": "Loading…",
      "connecting": "Connecting to the server…",
      "collapse": "Collapse",
      "you": "You",
      "claude": "Claude",
      "antigravity": "Antigravity",
      "noOutput": "(No output)",
      "expandText": "Show full text ↓",
      "collapseText": "Collapse ↑",
      "emptySession": "No messages in this session yet.",
      "collapseAll": "Collapse all",
      "expandAll": "Expand all",
      "readFileError": "Could not read this file",
      "readImageError": "Could not read this image",
      "attachmentTotal": "Attachments would exceed 30 MB; split them into separate messages",
      "exitFull": "Exit full-screen editor",
      "lostHeld": "The computer agent restarted; this message was not sent",
      "lostSending": "The computer agent restarted; check the transcript before resending",
      "submitting": "Submitting…",
      "recall": "Recall",
      "recalling": "Recalling…",
      "flush": "Send now",
      "sending": "Typing into the terminal…",
      "sentWaiting": "Typed into the terminal, waiting for the agent to read it",
      "sentBusy": "Typed into the terminal; the agent will read it after the current step",
      "dismiss": "Hide",
      "force": "Interrupt & send",
      "usageAria": "Usage of this session's account",
      "untitledSession": "New session",
      "usageTip": "{label}: {pct}% used",
      "usageReset": ", resets in {d}",
      "usageStale": " (cached more than an hour ago)",
      "usageCtx": "Context: {pct}% of this session's window used",
      "usageCtxLeft": "{pct}% left",
      "usageCtxDetail": "Context: {used}% used · {left}% remaining",
      "usageCtxTokens": " ({rem} tokens)",
      "forceTitle": "Interrupt and send now?",
      "forceBody": "Claude stops the current step and reads your waiting message right away. A command that is still running keeps going in the background.",
      "forceGo": "Interrupt and send",
      "forcing": "Interrupting…",
      "forceIdle": "The session is not busy; Claude will read the message in a moment.",
      "forceError": "Could not interrupt: {error}",
      "queuedBusy": "Queued in the session; Claude will read it after the current step",
      "queuedReady": "Received by the session; processing shortly",
      "retry": "Retry",
      "restore": "Restore to composer",
      "forget": "Delete",
      "resend": "Resend",
      "notSent": "Not sent",
      "pending": "Pending",
      "sendingNow": "Sending…",
      "start": "Start",
      "starting": "Starting… (about 10 seconds)",
      "cannotExit": "This session cannot be exited here",
      "alreadyEnded": "The session has ended.",
      "gotIt": "Got it",
      "exit": "Exit",
      "cancel": "Cancel",
      "exiting": "Exiting…",
      "exited": "This session has exited.",
      "tryAgain": "Try again",
      "loginFailed": "Login failed",
      "backgroundHint": "Background session started from the console",
      "background": "Background",
      "historyError": "Could not load history: {error}",
      "connectionDiag": "Connection {seconds}s",
      "historyDiag": "Initial history {seconds}s / {size}",
      "fromPeer": "From {from}",
      "expandReply": "Expand ({n} reply segments)",
      "listSeparator": ", ",
      "toolCall": "1 tool call: {names}",
      "thisComputer": "This computer",
      "more": "More",
      "abSessions": "{n} sessions",
      "abSessionsOne": "1 session",
      "abNoSessions": "No sessions",
      "abOffline": "Offline",
      "abPillAria": "{s}. Open the session list",
      "thisPhone": "This phone",
      "phoneRunning": "Running",
      "phoneStopped": "Stopped",
      "phoneNoPath": "no way in",
      "pathLan": "LAN",
      "pathTailnet": "Tailscale",
      "pathTunnel": "own server",
      "phoneAlerts": "{n} new alerts",
      "phoneAlertsOne": "1 new alert",
      "phoneUpdate": "{v} available",
      "pillStopped": "The phone's service has stopped ›",
      "pillOffline": "The phone has no way in for the computer ›",
      "pillAlerts": "{n} alerts from the computer ›",
      "pillAlertsOne": "1 alert from the computer ›",
      "pillUpdate": "Tentacle {v} is available ›",
      "phoneAttention": "Something on this phone needs you",
      "agentsRunning": "{n} sub-agents running",
      "agentsRunningOne": "1 sub-agent running",
      "agentsNone": "No sub-agents running",
      "agentsFinished": "{n} finished",
      "agentsFinishedList": "Finished ({n})",
      "agentRan": "ran {d}",
      "agentFor": "{d}",
      "toolCalls": "{n} tool calls: {names}",
      "toolErrors": " ({n} failed)",
      "collapseTurn": "Collapse this turn ↑",
      "detailError": "Could not load: {error}",
      "fileTooLarge": "Too large ({size}; limit 25 MB)",
      "attachmentCount": "Attach up to {n} images or files per message",
      "fileError": "{name}: {error}",
      "remove": "Remove",
      "imageCount": "{n} images",
      "fileCount": "{n} files",
      "localRetry": "Not sent yet: {error}. Will retry after reconnecting",
      "sendError": "Not sent: {error}",
      "attached": "Attached",
      "holdCountdown": "Sending in {n}s; recall before then",
      "actionError": "{action} failed: {error}",
      "recallRetry": "Recall not sent yet: {error}. Will retry after reconnecting",
      "recallError": "Recall failed: {error}",
      "dirsError": "Could not load directory suggestions: {error}",
      "spawnError": "Could not start: {error}",
      "exitTitle": "Exit “{title}”?",
      "exitDetails": "{account} · {cwd} · pid {pid}. ",
      "exitBusy": "It is working right now; exiting interrupts the current step. ",
      "exitNote": "Ends the agent process and keeps its transcript. Resume later with codex resume or claude --resume. Background sessions close together with their tmux session.",
      "exitNoteAg": "Antigravity shuts down normally (like quitting it in the terminal). Background sessions are closed together with their tmux session. The conversation is kept.",
      "exitError": "Could not exit: {error}",
      "kilobytes": "{n} KB",
      "megabytes": "{n} MB",
      "imageName": "image",
      "fileName": "file",
      "pageTitle": "AI Console",
      "productName": "AI Console",
      "resumeLabel": "Resume session ID (optional)",
      "passwordPlaceholder": "Password",
      "login": "Log in",
      "newSession": "+ New session",
      "newSessionTitle": "Start a new AI agent session, in the background or on the computer's screen",
      "localAgent": "Local agent",
      "agentOfflineBanner": "The local agent is offline: the computer may be off, asleep, or disconnected.",
      "logout": "Log out",
      "selectSession": "☰ Select session",
      "selectSessionAria": "Select session",
      "chooseSession": "Choose a session",
      "collapseAllTitle": "Collapse all replies",
      "loadEarlier": "Load 20 earlier turns",
      "emptyWide": "Choose an active session on the left.",
      "emptyNarrow": "Tap the sessions button in the top left, then choose an active session.",
      "newMessages": "New messages ↓",
      "addAttachmentTitle": "Add an image or file; you can also paste or drop one",
      "addAttachmentAria": "Add an image or file",
      "image": "Image",
      "file": "File",
      "messagePlaceholder": "Message this session",
      "fullscreenEditor": "Full-screen editor",
      "sendTitle": "Send (Ctrl+Enter)",
      "send": "Send",
      "newBackgroundSession": "New background session",
      "newSession": "New session",
      "modeBackground": "Background",
      "modeWindow": "Foreground (on the computer's screen)",
      "newWindowNote": "Opens a terminal (a new tab or window, as the computer is set up) on the computer's screen running the command in this directory, so you can continue at the keyboard. If the command runs Claude Code inside tmux, you can send messages to it from here too.",
      "newSessionNote": "Starts Claude Code in the background on the computer (its own tmux server, not shown in any terminal window). Messages you send are typed into it as your own input.",
      "command": "Command",
      "workingDirectory": "Working directory (an existing absolute path on the computer)",
      "workingDirectoryPlaceholder": "~/projects/…",
      "firstMessage": "First message (optional)",
      "firstMessagePlaceholder": "Send when the session starts",
      "exitSessionQuestion": "Exit this session?",
      "expandIcon": "⤢",
      "sessionMeta": "{background}{account} · {cwd} · {status} · pid {pid}",
      "computer": "Computer",
      "computers": "{n} computers",
      "computer": "Computer", "os_linux": "Linux", "os_macos": "macOS", "os_windows": "Windows", "os_wsl": "WSL (Linux on Windows)",
      "computerOfflineQueue": "{name} is offline: new messages stay here and are sent after it reconnects",
      "computerExitOffline": "{name} is offline. Reconnect before exiting the session."
    },
    "zh": {
      "justNow": "刚刚",
      "minutesAgo": "{n} 分钟前",
      "hoursAgo": "{n} 小时前",
      "daysAgo": "{n} 天前",
      "locale": "zh-CN",
      "connectTimeout": "连接超时，重连中",
      "disconnected": "连接断开",
      "notConnected": "还没连上服务器",
      "serverTimeout": "服务器没有回应",
      "probeTimeout": "连接没有回应，重连中",
      "failed": "失败",
      "agentOnline": "本机代理在线",
      "agentOffline": "本机代理不在线",
      "noSessions": "没有活着的会话",
      "waitAgent": "等本机代理上线…",
      "session": "会话",
      "sessionEnded": "会话已结束",
      "exitOffline": "本机代理暂时不在线，连上后才能退出会话。",
      "exitHint": "退出这个 AI agent 会话（相当于在终端里退出它）",
      "working": "正在工作",
      "idle": "空闲",
      "offlineQueue": "本机代理暂时不在线：现在发的消息先留在本页，连上后自动发出",
      "sessionStopped": "这个会话已经不在运行",
      "tmuxHint": "经 tmux 送进终端：等同你本人打字。",
      "viewOnly": "仅供查看：这个会话未在 tmux 中运行，控制台无法向它输入。请在 tmux 中启动 agent，即可从这里发送消息。",
      "loading": "加载中…",
      "connecting": "连接服务器…",
      "collapse": "收起",
      "you": "你",
      "claude": "Claude",
      "antigravity": "Antigravity",
      "noOutput": "（无输出）",
      "expandText": "展开全文 ↓",
      "collapseText": "收起 ↑",
      "emptySession": "这个会话还没有消息。",
      "collapseAll": "全部收起",
      "expandAll": "全部展开",
      "readFileError": "读不出这个文件",
      "readImageError": "读不出这张图",
      "attachmentTotal": "加上它总共超过 30 MB，分几条发",
      "exitFull": "退出全屏编辑",
      "lostHeld": "本机代理重启过，这条没有发出去",
      "lostSending": "本机代理重启过，不确定这条发出去没有，先看看会话记录",
      "submitting": "正在提交…",
      "recall": "撤回",
      "recalling": "正在撤回…",
      "flush": "立即发送",
      "sending": "正在送进终端…",
      "sentWaiting": "已送进终端，等 agent 读到",
      "sentBusy": "已送进终端，Agent 这一步结束后读到",
      "dismiss": "隐藏",
      "force": "打断并发送",
      "usageAria": "这个会话所用账号的额度",
      "untitledSession": "新会话",
      "usageTip": "{label}：已用 {pct}%",
      "usageReset": "，{d} 后重置",
      "usageStale": "（一小时前的缓存）",
      "usageCtx": "上下文：本会话已用 {pct}%",
      "usageCtxLeft": "余{pct}%",
      "usageCtxDetail": "上下文：已用 {used}% · 剩余 {left}%",
      "usageCtxTokens": "（余 {rem} tokens）",
      "forceTitle": "打断并立即发送？",
      "forceBody": "Claude 会停下当前这一步，马上读你排队的消息。还在跑的命令会转到后台继续。",
      "forceGo": "打断并发送",
      "forcing": "正在打断…",
      "forceIdle": "会话现在不忙，Claude 马上会读到这条消息。",
      "forceError": "没能打断：{error}",
      "queuedBusy": "已进入会话的待处理队列，Claude 这一步结束后读到",
      "queuedReady": "会话已收到，马上处理",
      "retry": "重试",
      "restore": "放回输入框",
      "forget": "删掉",
      "resend": "重发",
      "notSent": "未发出",
      "pending": "待送达",
      "sendingNow": "正在发出…",
      "start": "开始",
      "starting": "启动中…（约 10 秒）",
      "cannotExit": "这个会话不能从这里退出",
      "alreadyEnded": "会话已经结束。",
      "gotIt": "知道了",
      "exit": "退出",
      "cancel": "取消",
      "exiting": "退出中…",
      "exited": "已退出这个会话。",
      "tryAgain": "再试一次",
      "loginFailed": "登录失败",
      "backgroundHint": "网页开的后台会话",
      "background": "后台",
      "historyError": "取不到历史：{error}",
      "connectionDiag": "连接 {seconds}s",
      "historyDiag": "首屏历史 {seconds}s / {size}",
      "fromPeer": "来自 {from}",
      "expandReply": "展开（{n} 段回复）",
      "listSeparator": "、",
      "toolCall": "1 个工具调用：{names}",
      "thisComputer": "这台电脑",
      "more": "更多",
      "abSessions": "{n} 个会话",
      "abSessionsOne": "1 个会话",
      "abNoSessions": "没有会话",
      "abOffline": "电脑离线",
      "abPillAria": "{s}，打开会话列表",
      "thisPhone": "这台手机",
      "phoneRunning": "运行中",
      "phoneStopped": "已停止",
      "phoneNoPath": "没有可用连接",
      "pathLan": "局域网",
      "pathTailnet": "Tailscale",
      "pathTunnel": "自有服务器",
      "phoneAlerts": "{n} 条新提醒",
      "phoneAlertsOne": "1 条新提醒",
      "phoneUpdate": "{v} 可更新",
      "pillStopped": "手机服务停了 ›",
      "pillOffline": "手机这边没有可用连接 ›",
      "pillAlerts": "电脑发来 {n} 条提醒 ›",
      "pillAlertsOne": "电脑发来 1 条提醒 ›",
      "pillUpdate": "Tentacle {v} 可更新 ›",
      "phoneAttention": "这台手机有事需要你看一下",
      "agentsRunning": "{n} 个子代理在跑",
      "agentsRunningOne": "1 个子代理在跑",
      "agentsNone": "没有子代理在跑",
      "agentsFinished": "{n} 个已结束",
      "agentsFinishedList": "已结束（{n}）",
      "agentRan": "跑了 {d}",
      "agentFor": "{d}",
      "toolCalls": "{n} 个工具调用：{names}",
      "toolErrors": "（{n} 个出错）",
      "collapseTurn": "收起这一轮 ↑",
      "detailError": "取不到：{error}",
      "fileTooLarge": "太大了（{size}，上限 25 MB）",
      "attachmentCount": "一条消息最多附 {n} 个图片或文件",
      "fileError": "{name}：{error}",
      "remove": "去掉",
      "imageCount": "{n} 张图",
      "fileCount": "{n} 个文件",
      "localRetry": "还没送出去：{error}。连上后自动重发",
      "sendError": "没发出去：{error}",
      "attached": "附",
      "holdCountdown": "{n} 秒后发出，之前可以撤回",
      "actionError": "{action}没成功：{error}",
      "recallRetry": "撤回请求还没送到：{error}。连上后接着撤回",
      "recallError": "撤回没成功：{error}",
      "dirsError": "取不到目录候选：{error}",
      "spawnError": "没开起来：{error}",
      "exitTitle": "退出「{title}」？",
      "exitDetails": "{account} · {cwd} · pid {pid}。",
      "exitBusy": "它正在工作，退出会立即打断当前这一步。",
      "exitNote": "结束 agent 进程并保留会话记录，之后可用 codex resume 或 claude --resume 继续。后台会话会连同其 tmux 会话一起关闭。",
      "exitNoteAg": "Antigravity 会正常关闭（相当于在终端里退出）。后台会话会连同其 tmux 会话一起关闭，对话记录保留。",
      "exitError": "没退出：{error}",
      "kilobytes": "{n} KB",
      "megabytes": "{n} MB",
      "imageName": "图片",
      "fileName": "文件",
      "pageTitle": "AI Console",
      "productName": "AI Console",
      "resumeLabel": "继续会话 ID（可选）",
      "passwordPlaceholder": "口令",
      "login": "登录",
      "newSession": "＋ 新会话",
      "newSessionTitle": "启动新的 AI agent 会话（后台，或显示在电脑屏幕上）",
      "localAgent": "本机代理",
      "agentOfflineBanner": "本机代理不在线：电脑可能已关机、睡眠或断网。",
      "logout": "退出登录",
      "selectSession": "☰ 选择会话",
      "selectSessionAria": "选择会话",
      "chooseSession": "选择会话",
      "collapseAllTitle": "收起所有回复",
      "loadEarlier": "加载更早的 20 轮",
      "emptyWide": "在左侧选择一个正在运行的会话。",
      "emptyNarrow": "点左上角的会话按钮，再选择一个正在运行的会话。",
      "newMessages": "有新消息 ↓",
      "addAttachmentTitle": "添加图片或文件（也可粘贴或拖入）",
      "addAttachmentAria": "添加图片或文件",
      "image": "图片",
      "file": "文件",
      "messagePlaceholder": "给这个会话发消息",
      "fullscreenEditor": "全屏编辑",
      "sendTitle": "发送（Ctrl+Enter）",
      "send": "发送",
      "newBackgroundSession": "新建后台会话",
      "newSession": "新建会话",
      "modeBackground": "后台",
      "modeWindow": "前台（显示在电脑屏幕上）",
      "newWindowNote": "在电脑屏幕上打开终端（新标签页或新窗口，取决于电脑上的设置），在这个目录里运行所选命令，回到电脑前可以直接接着用。如果它在 tmux 里运行 Claude Code，也可以从这里给它发消息。",
      "newSessionNote": "在电脑上后台启动 Claude Code（使用独立的 tmux 服务器，不显示在任何终端窗口中）。你发送的消息会作为你自己的输入键入其中。",
      "command": "启动命令",
      "workingDirectory": "工作目录（电脑上已存在的绝对路径）",
      "workingDirectoryPlaceholder": "~/projects/…",
      "firstMessage": "首条消息（可不填）",
      "firstMessagePlaceholder": "会话启动后立即发送",
      "exitSessionQuestion": "退出这个会话？",
      "expandIcon": "⤢",
      "sessionMeta": "{background}{account} · {cwd} · {status} · pid {pid}",
      "computer": "电脑",
      "computers": "{n} 台电脑",
      "computer": "电脑", "os_linux": "Linux", "os_macos": "macOS", "os_windows": "Windows", "os_wsl": "WSL（Windows 上的 Linux）",
      "computerOfflineQueue": "{name} 暂时不在线：现在发的消息先留在本页，连上后自动发出",
      "computerExitOffline": "{name} 暂时不在线，连上后才能退出会话。"
    }
  };
  const language = (navigator.languages || [navigator.language || ""]).some((lang) => /^zh/i.test(lang)) ? "zh" : "en";
  function t(key, vars = {}) {
    return I18N[language][key].replace(/\{(\w+)\}/g, (match, name) => String(vars[name] ?? match));
  }
  document.documentElement.lang = language === "zh" ? "zh-CN" : "en";
  function localize() {
    for (const [attribute, target] of [["data-i18n", null], ["data-i18n-placeholder", "placeholder"], ["data-i18n-title", "title"], ["data-i18n-aria", "aria-label"]]) {
      document.querySelectorAll(`[${attribute}]`).forEach((el) => {
        if (target) el.setAttribute(target, t(el.getAttribute(attribute)));
        else el.textContent = t(el.getAttribute(attribute));
      });
    }
  }
  const $ = (s) => document.querySelector(s);
  const BASE = location.pathname.replace(/\/[^/]*$/, "/"); // Preserve the relay path prefix.
  const FIRST_TURNS = 8;    // Fetch the latest eight turns first; paginate when scrolling up.
  const PAGE_TURNS = 20;

  // ---------- Markdown and math ----------
  function tex(src, display) {
    try {
      return katex.renderToString(src, { displayMode: display, throwOnError: false, output: "htmlAndMathml", strict: "ignore" });
    } catch (e) {
      return `<code>${esc(src)}</code>`;
    }
  }
  function setupMarked() {
    marked.use({
      gfm: true,
      breaks: false,
      extensions: [
        {
          name: "mathBlock", level: "block",
          start(src) { const m = src.match(/\$\$|\\\[/); return m ? m.index : undefined; },
          tokenizer(src) {
            const m = src.match(/^\$\$([\s\S]+?)\$\$[ \t]*(?:\n|$)/) || src.match(/^\\\[([\s\S]+?)\\\][ \t]*(?:\n|$)/);
            if (m) return { type: "mathBlock", raw: m[0], text: m[1].trim() };
          },
          renderer(t) { return `<div class="math-block">${tex(t.text, true)}</div>\n`; },
        },
        {
          name: "mathInline", level: "inline",
          start(src) { const m = src.match(/\$|\\\(/); return m ? m.index : undefined; },
          tokenizer(src) {
            let m = src.match(/^\$\$([\s\S]+?)\$\$/);
            if (m) return { type: "mathInline", raw: m[0], text: m[1].trim(), display: true };
            m = src.match(/^\\\(([\s\S]+?)\\\)/);
            if (m) return { type: "mathInline", raw: m[0], text: m[1], display: false };
            // Require non-space boundaries and no trailing digit to avoid treating prices as math.
            m = src.match(/^\$(?=\S)((?:\\.|[^\\$\n])+?)(?<=\S)\$(?!\d)/);
            if (m) return { type: "mathInline", raw: m[0], text: m[1], display: false };
          },
          renderer(t) { return tex(t.text, t.display); },
        },
      ],
    });
  }
  function md(text) {
    const html = marked.parse(text || "");
    const clean = DOMPurify.sanitize(html, { ADD_ATTR: ["target"], FORBID_TAGS: ["style", "form", "input", "button"] });
    return clean;
  }
  function esc(s) {
    return String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
  }
  function fixLinks(root) {
    root.querySelectorAll("a[href]").forEach((a) => { a.target = "_blank"; a.rel = "noopener noreferrer"; });
  }

  // ---------- Time ----------
  function ago(timestamp) {
    if (!timestamp) return "";
    const ms = typeof timestamp === "number" ? timestamp : Date.parse(timestamp);
    const s = Math.max(0, (Date.now() - ms) / 1000);
    if (s < 60) return t("justNow");
    if (s < 3600) return t("minutesAgo", { n: Math.floor(s / 60) });
    if (s < 86400) return t("hoursAgo", { n: Math.floor(s / 3600) });
    return t("daysAgo", { n: Math.floor(s / 86400) });
  }
  function clock(timestamp) {
    if (!timestamp) return "";
    const d = new Date(timestamp);
    const today = new Date();
    const hm = d.toLocaleTimeString(t("locale"), { hour: "2-digit", minute: "2-digit", hour12: false });
    return d.toDateString() === today.toDateString() ? hm : `${d.toLocaleDateString(t("locale"), { month: "numeric", day: "numeric" })} ${hm}`;
  }

  // ---------- State ----------
  const S = {
    ws: null, rid: 0, waits: new Map(), agentOnline: false,
    machines: [],         // connected computers {id, name, since}; session keys are "<machine id>:<key>"
    hostNames: new Map(), // machine id -> last known name, kept while that computer is offline
    sessions: [], cur: null, sessionVia: new Map(),
    ev: new Map(),        // Current session: seq -> event.
    minSeq: null, more: false, loading: false,
    foldedTurns: new Set(), foldedMsgs: new Set(), unfoldedMsgs: new Set(), openTools: new Set(),
    drafts: {}, dom: new Map(), details: new Map(), diag: { conn: null, hist: null, histLen: 0, bytes: 0 },
    items: new Map(),     // Browser messages not yet in the transcript: cid -> item.
  };
  const store = {
    get(k) { try { return localStorage.getItem(k); } catch { return null; } },
    set(k, v) { try { localStorage.setItem(k, v); } catch {} },
  };

  // ---------- WebSocket ----------
  function connect() {
    const ws = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}${BASE}ws`);
    S.ws = ws;
    const t0 = performance.now();
    // Retry a WebSocket handshake that stalls for ten seconds on mobile networks.
    const guard = setTimeout(() => { if (ws.readyState === 0) { diag(t("connectTimeout")); drop(ws); } }, 10000);
    ws.onopen = () => {
      clearTimeout(guard);
      S.diag.conn = Math.round(performance.now() - t0);
      diag();
      if (S.cur) { subscribe(); loadHistory(true); }
    };
    ws.onmessage = (e) => { S.diag.bytes += e.data.length; onMessage(JSON.parse(e.data)); };
    ws.onclose = (e) => { clearTimeout(guard); closed(ws, e.code); };
  }
  // Handle a dropped connection immediately; a dead socket may never finish closing.
  function drop(ws) {
    ws.onclose = null;
    try { ws.close(); } catch {}
    closed(ws, 0);
  }
  function closed(ws, code) {
    if (S.ws !== ws) return;
    S.ws = null;
    for (const [, w] of S.waits) w.reject(transientErr(t("disconnected")));
    S.waits.clear();
    setAgent(false);
    if (code === 1008 || code === 4401) return checkAuth();
    setTimeout(() => fetch(`${BASE}api/me`).then((r) => r.json()).then((j) => (j.authed ? connect() : checkAuth())).catch(() => setTimeout(connect, 3000)), 1500);
  }
  // Transport failures are transient so requests can be retried unchanged.
  function transientErr(msg) { return Object.assign(new Error(msg), { transient: true }); }
  function req(op, payload, ms) {
    return new Promise((resolve, reject) => {
      if (!S.ws || S.ws.readyState !== 1) return reject(transientErr(t("notConnected")));
      const rid = ++S.rid;
      const timer = ms && setTimeout(() => { if (S.waits.delete(rid)) { reject(transientErr(t("serverTimeout"))); probe(); } }, ms);
      S.waits.set(rid, { resolve: (d) => { clearTimeout(timer); resolve(d); }, reject: (e) => { clearTimeout(timer); reject(e); } });
      S.ws.send(JSON.stringify(op === "ping" ? { t: "ping", rid } : { t: "req", op, rid, ...payload }));
    });
  }
  // After screen lock, backgrounding, or network changes, a socket may appear open but be dead.
  // Probe on return, network recovery, or timeout; reconnect after four seconds without a reply.
  let probing = false;
  async function probe() {
    if (probing || !S.ws || S.ws.readyState !== 1) return;
    probing = true;
    const ws = S.ws;
    try { await req("ping", {}, 4000); } catch { if (S.ws === ws) { diag(t("probeTimeout")); drop(ws); } } finally { probing = false; }
  }
  document.addEventListener("visibilitychange", () => { if (document.visibilityState === "visible") probe(); });
  window.addEventListener("online", probe);
  window.addEventListener("pageshow", (e) => { if (e.persisted) probe(); });
  function subscribe() {
    if (S.ws && S.ws.readyState === 1) S.ws.send(JSON.stringify({ t: "sub", keys: S.cur ? [S.cur] : [] }));
  }
  function onMessage(m) {
    if (m.t === "agent") { setMachines(m); setAgent(m.online); setComputer(m.name); renderSessions(); checkWeb(m.web); }
    else if (m.t === "sessions") {
      S.sessions = m.list || [];
      for (const session of S.sessions) S.sessionVia.set(session.key, session.via);
      renderSessions(); renderHead();
      if (S.agentOnline) flushLocal();
    }
    else if (m.t === "events") { if (m.key === S.cur) addEvents(m.events, "live"); }
    else if (m.t === "pending") applyList(m.key, m.items);
    else if (m.t === "agents") { if (m.key === S.cur) setAgents(m.agents, m.now); }
    else if (m.t === "usage") { if (m.key === S.cur) setUsage(m.usage); }
    else if (m.t === "reply") {
      const w = S.waits.get(m.rid);
      if (!w) return;
      S.waits.delete(m.rid);
      m.ok ? w.resolve(m.data) : w.reject(Object.assign(new Error(m.error || t("failed")), { transient: !!m.transient }));
    }
  }
  // Several computers can share one relay; `machines` lists the connected ones (offline ones are simply absent).
  function setMachines(m) {
    const before = new Set(S.machines.map((x) => x.id));
    S.machines = Array.isArray(m.machines) ? m.machines : [];
    for (const x of S.machines) S.hostNames.set(x.id, x.name || x.id);
    // Retry local messages when a computer comes (back) online.
    if (S.machines.some((x) => !before.has(x.id))) setTimeout(flushLocal, 0);
  }
  const machineOf = (key) => { const k = String(key || ""), i = k.indexOf(":"); return i < 0 ? "" : k.slice(0, i); };
  const machineOnline = (id) => S.machines.some((x) => x.id === id);
  const machineName = (id) => S.hostNames.get(id) || "";
  const multiMachine = () => S.machines.length > 1;
  function setAgent(on) {
    setTimeout(renderAppBar, 0);
    S.agentOnline = on;
    $("#agent-dot").classList.toggle("on", on);
    $("#agent-dot").title = on ? t("agentOnline") : t("agentOffline");
    $("#agent-banner").hidden = on;
    renderHead();
  }

  // ---------- Sessions ----------
  function lastActive(s) { return Math.max(s.statusAt || 0, s.lastTs ? Date.parse(s.lastTs) : 0); }
  function shortCwd(c) { return (c || "").replace(/^(?:\/(?:home|Users)\/[^/]+|\/root)(?=\/|$)/, "~"); }
  function sessTitle(s) { return s.displayTitle || (s.titleSource === "pending" ? t("untitledSession") : s.title || s.name || shortCwd(s.cwd)); }
  // In-app top bar (same skeleton as the phone face's): one pill says how many sessions there are
  // and opens their list; the computer's name sits right of the app's flip ball.
  function renderAppBar() {
    if (!phone) return;
    const n = S.sessions.length;
    const text = !S.agentOnline ? t("abOffline") : n === 1 ? t("abSessionsOne") : n ? t("abSessions", { n }) : t("abNoSessions");
    const pill = $("#ab-sessions");
    $("#ab-status").textContent = text;
    pill.classList.toggle("off", !S.agentOnline);
    pill.setAttribute("aria-label", t("abPillAria", { s: text }));
  }
  function renderSessions() {
    renderAppBar();
    const ul = $("#sessions");
    const list = [...S.sessions].sort((a, b) => lastActive(b) - lastActive(a));
    // With several computers connected, sessions are grouped under their computer's name, icon and session count;
    // tapping a heading folds that computer's sessions away (remembered per computer).
    if (multiMachine()) {
      const folded = foldedHosts();
      ul.innerHTML = S.machines.map((mc) => {
        const mine = list.filter((s) => machineOf(s.key) === mc.id), shut = folded.has(mc.id);
        return `<li class="host${shut ? " shut" : ""}"><button type="button" class="host-btn" data-mid="${esc(mc.id)}" aria-expanded="${!shut}">`
          + `${osIcon(mc.os)}<span class="host-name">${esc(mc.name || mc.id)}</span><span class="host-n">· ${mine.length}</span>`
          + `<svg class="host-chev" viewBox="0 0 24 24" width="18" height="18" aria-hidden="true"><path d="M6 9l6 6 6-6" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>`
          + `</button></li>` + (shut ? "" : mine.map(sessItem).join(""));
      }).join("");
      return;
    }
    ul.innerHTML = list.map(sessItem).join("") || `<li class="note" style="padding:16px">${S.agentOnline ? t("noSessions") : t("waitAgent")}</li>`;
  }
  function sessItem(s) {
    return `
      <li class="sess${s.key === S.cur ? " active" : ""}" data-key="${esc(s.key)}">
        <div class="sess-top"><span class="dot ${esc(s.status)}"></span><span class="sess-name">${esc(sessTitle(s))}</span>${s.bg ? `<span class="badge bg" title="${t("backgroundHint")}">${t("background")}</span>` : ""}<span class="badge">${esc(s.account)}</span></div>
        <div class="sess-sub">${esc(shortCwd(s.cwd))} · ${esc(s.name || "")} · ${ago(lastActive(s))}</div>
        ${s.lastPrompt ? `<div class="sess-last">${esc(s.lastPrompt)}</div>` : ""}
      </li>`;
  }
  $("#sessions").addEventListener("click", (e) => {
    const host = e.target.closest(".host-btn");
    if (host) { foldHost(host.dataset.mid); return; }
    const li = e.target.closest(".sess");
    if (li) select(li.dataset.key);
  });
  function foldedHosts() {
    try { const v = JSON.parse(store.get("console.foldedHosts") || "[]"); return new Set(Array.isArray(v) ? v : []); } catch { return new Set(); }
  }
  function foldHost(mid) {
    const folded = foldedHosts();
    folded.has(mid) ? folded.delete(mid) : folded.add(mid);
    store.set("console.foldedHosts", JSON.stringify([...folded]));
    renderSessions();
  }
  // Each computer's heading carries an icon for its operating system (the agent's `os`; older agents send none and
  // get a plain computer). Inline SVG, no fetch. Linux (Tux) and Apple paths: Simple Icons 13.21.0, CC0-1.0
  // (simpleicons.org). Windows: four plain panes, drawn here. WSL: the four panes with Tux in a hole in the middle
  // (Microsoft's WSL logo is a trademark its repository does not license for reuse).
  const TUX = "M12.504 0c-.155 0-.315.008-.48.021-4.226.333-3.105 4.807-3.17 6.298-.076 1.092-.3 1.953-1.05 3.02-.885 1.051-2.127 2.75-2.716 4.521-.278.832-.41 1.684-.287 2.489a.424.424 0 00-.11.135c-.26.268-.45.6-.663.839-.199.199-.485.267-.797.4-.313.136-.658.269-.864.68-.09.189-.136.394-.132.602 0 .199.027.4.055.536.058.399.116.728.04.97-.249.68-.28 1.145-.106 1.484.174.334.535.47.94.601.81.2 1.91.135 2.774.6.926.466 1.866.67 2.616.47.526-.116.97-.464 1.208-.946.587-.003 1.23-.269 2.26-.334.699-.058 1.574.267 2.577.2.025.134.063.198.114.333l.003.003c.391.778 1.113 1.132 1.884 1.071.771-.06 1.592-.536 2.257-1.306.631-.765 1.683-1.084 2.378-1.503.348-.199.629-.469.649-.853.023-.4-.2-.811-.714-1.376v-.097l-.003-.003c-.17-.2-.25-.535-.338-.926-.085-.401-.182-.786-.492-1.046h-.003c-.059-.054-.123-.067-.188-.135a.357.357 0 00-.19-.064c.431-1.278.264-2.55-.173-3.694-.533-1.41-1.465-2.638-2.175-3.483-.796-1.005-1.576-1.957-1.56-3.368.026-2.152.236-6.133-3.544-6.139zm.529 3.405h.013c.213 0 .396.062.584.198.19.135.33.332.438.533.105.259.158.459.166.724 0-.02.006-.04.006-.06v.105a.086.086 0 01-.004-.021l-.004-.024a1.807 1.807 0 01-.15.706.953.953 0 01-.213.335.71.71 0 00-.088-.042c-.104-.045-.198-.064-.284-.133a1.312 1.312 0 00-.22-.066c.05-.06.146-.133.183-.198.053-.128.082-.264.088-.402v-.02a1.21 1.21 0 00-.061-.4c-.045-.134-.101-.2-.183-.333-.084-.066-.167-.132-.267-.132h-.016c-.093 0-.176.03-.262.132a.8.8 0 00-.205.334 1.18 1.18 0 00-.09.4v.019c.002.089.008.179.02.267-.193-.067-.438-.135-.607-.202a1.635 1.635 0 01-.018-.2v-.02a1.772 1.772 0 01.15-.768c.082-.22.232-.406.43-.533a.985.985 0 01.594-.2zm-2.962.059h.036c.142 0 .27.048.399.135.146.129.264.288.344.465.09.199.14.4.153.667v.004c.007.134.006.2-.002.266v.08c-.03.007-.056.018-.083.024-.152.055-.274.135-.393.2.012-.09.013-.18.003-.267v-.015c-.012-.133-.04-.2-.082-.333a.613.613 0 00-.166-.267.248.248 0 00-.183-.064h-.021c-.071.006-.13.04-.186.132a.552.552 0 00-.12.27.944.944 0 00-.023.33v.015c.012.135.037.2.08.334.046.134.098.2.166.268.01.009.02.018.034.024-.07.057-.117.07-.176.136a.304.304 0 01-.131.068 2.62 2.62 0 01-.275-.402 1.772 1.772 0 01-.155-.667 1.759 1.759 0 01.08-.668 1.43 1.43 0 01.283-.535c.128-.133.26-.2.418-.2zm1.37 1.706c.332 0 .733.065 1.216.399.293.2.523.269 1.052.468h.003c.255.136.405.266.478.399v-.131a.571.571 0 01.016.47c-.123.31-.516.643-1.063.842v.002c-.268.135-.501.333-.775.465-.276.135-.588.292-1.012.267a1.139 1.139 0 01-.448-.067 3.566 3.566 0 01-.322-.198c-.195-.135-.363-.332-.612-.465v-.005h-.005c-.4-.246-.616-.512-.686-.71-.07-.268-.005-.47.193-.6.224-.135.38-.271.483-.336.104-.074.143-.102.176-.131h.002v-.003c.169-.202.436-.47.839-.601.139-.036.294-.065.466-.065zm2.8 2.142c.358 1.417 1.196 3.475 1.735 4.473.286.534.855 1.659 1.102 3.024.156-.005.33.018.513.064.646-1.671-.546-3.467-1.089-3.966-.22-.2-.232-.335-.123-.335.59.534 1.365 1.572 1.646 2.757.13.535.16 1.104.021 1.67.067.028.135.06.205.067 1.032.534 1.413.938 1.23 1.537v-.043c-.06-.003-.12 0-.18 0h-.016c.151-.467-.182-.825-1.065-1.224-.915-.4-1.646-.336-1.77.465-.008.043-.013.066-.018.135-.068.023-.139.053-.209.064-.43.268-.662.669-.793 1.187-.13.533-.17 1.156-.205 1.869v.003c-.02.334-.17.838-.319 1.35-1.5 1.072-3.58 1.538-5.348.334a2.645 2.645 0 00-.402-.533 1.45 1.45 0 00-.275-.333c.182 0 .338-.03.465-.067a.615.615 0 00.314-.334c.108-.267 0-.697-.345-1.163-.345-.467-.931-.995-1.788-1.521-.63-.4-.986-.87-1.15-1.396-.165-.534-.143-1.085-.015-1.645.245-1.07.873-2.11 1.274-2.763.107-.065.037.135-.408.974-.396.751-1.14 2.497-.122 3.854a8.123 8.123 0 01.647-2.876c.564-1.278 1.743-3.504 1.836-5.268.048.036.217.135.289.202.218.133.38.333.59.465.21.201.477.335.876.335.039.003.075.006.11.006.412 0 .73-.134.997-.268.29-.134.52-.334.74-.4h.005c.467-.135.835-.402 1.044-.7zm2.185 8.958c.037.6.343 1.245.882 1.377.588.134 1.434-.333 1.791-.765l.211-.01c.315-.007.577.01.847.268l.003.003c.208.199.305.53.391.876.085.4.154.78.409 1.066.486.527.645.906.636 1.14l.003-.007v.018l-.003-.012c-.015.262-.185.396-.498.595-.63.401-1.746.712-2.457 1.57-.618.737-1.37 1.14-2.036 1.191-.664.053-1.237-.2-1.574-.898l-.005-.003c-.21-.4-.12-1.025.056-1.69.176-.668.428-1.344.463-1.897.037-.714.076-1.335.195-1.814.12-.465.308-.797.641-.984l.045-.022zm-10.814.049h.01c.053 0 .105.005.157.014.376.055.706.333 1.023.752l.91 1.664.003.003c.243.533.754 1.064 1.189 1.637.434.598.77 1.131.729 1.57v.006c-.057.744-.48 1.148-1.125 1.294-.645.135-1.52.002-2.395-.464-.968-.536-2.118-.469-2.857-.602-.369-.066-.61-.2-.723-.4-.11-.2-.113-.602.123-1.23v-.004l.002-.003c.117-.334.03-.752-.027-1.118-.055-.401-.083-.71.043-.94.16-.334.396-.4.69-.533.294-.135.64-.202.915-.47h.002v-.002c.256-.268.445-.601.668-.838.19-.201.38-.336.663-.336zm7.159-9.074c-.435.201-.945.535-1.488.535-.542 0-.97-.267-1.28-.466-.154-.134-.28-.268-.373-.335-.164-.134-.144-.333-.074-.333.109.016.129.134.199.2.096.066.215.2.36.333.292.2.68.467 1.167.467.485 0 1.053-.267 1.398-.466.195-.135.445-.334.648-.467.156-.136.149-.267.279-.267.128.016.034.134-.147.332a8.097 8.097 0 01-.69.468zm-1.082-1.583V5.64c-.006-.02.013-.042.029-.05.074-.043.18-.027.26.004.063 0 .16.067.15.135-.006.049-.085.066-.135.066-.055 0-.092-.043-.141-.068-.052-.018-.146-.008-.163-.065zm-.551 0c-.02.058-.113.049-.166.066-.047.025-.086.068-.14.068-.05 0-.13-.02-.136-.068-.01-.066.088-.133.15-.133.08-.031.184-.047.259-.005.019.009.036.03.03.05v.02h.003z";
  const APPLE = "M12.152 6.896c-.948 0-2.415-1.078-3.96-1.04-2.04.027-3.91 1.183-4.961 3.014-2.117 3.675-.546 9.103 1.519 12.09 1.013 1.454 2.208 3.09 3.792 3.039 1.52-.065 2.09-.987 3.935-.987 1.831 0 2.35.987 3.96.948 1.637-.026 2.676-1.48 3.676-2.948 1.156-1.688 1.636-3.325 1.662-3.415-.039-.013-3.182-1.221-3.22-4.857-.026-3.04 2.48-4.494 2.597-4.559-1.429-2.09-3.623-2.324-4.39-2.376-2-.156-3.675 1.09-4.61 1.09zM15.53 3.83c.843-1.012 1.4-2.427 1.245-3.83-1.207.052-2.662.805-3.532 1.818-.78.896-1.454 2.338-1.273 3.714 1.338.104 2.715-.688 3.559-1.701";
  const PANES = '<rect x="2.5" y="2.5" width="9" height="9" rx="1"/><rect x="12.5" y="2.5" width="9" height="9" rx="1"/>'
    + '<rect x="2.5" y="12.5" width="9" height="9" rx="1"/><rect x="12.5" y="12.5" width="9" height="9" rx="1"/>';
  const OS_ICONS = {
    linux: `<path class="os-ink" d="${TUX}"/>`,
    macos: `<path class="os-ink" d="${APPLE}"/>`,
    windows: `<g class="os-win">${PANES}</g>`,
    wsl: `<g class="os-win">${PANES}</g><rect class="os-hole" x="6" y="6" width="12" height="12" rx="2.6"/>`
      + `<path class="os-ink" transform="translate(7.3 7.3) scale(.39)" d="${TUX}"/>`,
  };
  const COMPUTER = '<rect x="2" y="3" width="20" height="14" rx="2.2" fill="none" stroke="currentColor" stroke-width="1.8"/>'
    + '<path d="M8 21h8M12 17v4" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/>';
  function osIcon(os) {
    const kind = Object.hasOwn(OS_ICONS, os) ? os : "";
    return `<svg class="os-ico" viewBox="0 0 24 24" role="img" aria-label="${esc(t(kind ? "os_" + kind : "computer"))}">${OS_ICONS[kind] || COMPUTER}</svg>`;
  }
  function curSess() { return S.sessions.find((s) => s.key === S.cur); }
  // Retain confirmed tmux support during agent outages so local queuing still works.
  function canSend(key = S.cur) {
    const session = S.sessions.find((s) => s.key === key);
    return session ? session.via === "tmux" : !machineOnline(machineOf(key)) && S.sessionVia.get(key) === "tmux";
  }
  function renderHead() {
    const s = curSess();
    if (!S.cur) return;
    // An offline agent clears the session list; remember the last confirmed sending capability.
    const mid = machineOf(S.cur), unknown = !s && !machineOnline(mid);
    if (s) S.lastName = sessTitle(s);
    $("#conv-name").textContent = s ? sessTitle(s) : unknown ? (S.lastName || t("session")) : t("sessionEnded");
    // Explain blocked exits in a dialog and hide the action for ended sessions.
    const host = machineName(mid);
    const ex = $("#exit-sess"), why = s ? s.exitWhy : unknown ? (host ? t("computerExitOffline", { name: host }) : t("exitOffline")) : null;
    ex.hidden = !s && !unknown;
    ex.classList.toggle("off", !!why);
    ex.dataset.why = why || "";
    ex.title = why || t("exitHint");
    $("#conv-meta").textContent = s ? (multiMachine() ? host + " · " : "") + t("sessionMeta", { background: s.bg ? t("background") + " · " : "", account: s.account, cwd: shortCwd(s.cwd), status: s.status === "busy" ? t("working") : t("idle"), pid: s.pid })
      : unknown ? (host ? t("computerOfflineQueue", { name: host }) : t("offlineQueue")) : t("sessionStopped");
    const via = $("#via"), writable = canSend();
    if (!writable || !via.classList.contains("err")) {
      if (!writable) via.classList.remove("err");
      if (writable && S.usage) { via.innerHTML = usageHTML(S.usage); fitUsage(); }
      else via.textContent = writable ? t("tmuxHint") : s || unknown ? t("viewOnly") : "";
    }
    for (const id of ["input", "attach", "send", "expand", "file-img", "file-any"]) $("#" + id).disabled = !writable;
    if (!writable) { attachMenu(false); if ($("#composer").classList.contains("full")) setFull(false); }
  }

  function select(key, fromHash) {
    if (S.cur !== null) S.drafts[S.cur] = $("#input").value;
    S.usage = null;
    S.cur = key; S.lastName = "";
    S.ev = new Map(); S.minSeq = null; S.more = false; S.details = new Map(); S.dom = new Map();
    S.agents = []; S.agentsOpen = false; renderAgents();
    S.foldedTurns = new Set(); S.foldedMsgs = new Set(); S.unfoldedMsgs = new Set(); S.openTools = new Set();
    store.set("console.cur", key);
    drawer(false);
    if (!fromHash) afterHistory(() => history.replaceState(history.state, "", `#s/${key}`));
    $("#composer").hidden = false;
    $("#input").value = S.drafts[key] || "";
    autosize();
    S.atts = []; renderThumbs(); attachMenu(false);
    setFull(false);
    $("#via").classList.remove("err");
    renderSessions(); renderHead(); renderComputer();
    $("#turns").innerHTML = ""; $("#empty").hidden = false; $("#empty").textContent = t("loading");
    renderPending();
    subscribe();
    loadHistory(true);
  }
  // On narrow screens, swipe right to open the drawer, ignoring horizontal scrollers. A browser keeps its screen
  // edges for its own back/forward swipes, so there the swipe must start in the middle 80%; the app's WebView has no
  // such gestures, and its left edge is exactly where people start this swipe, so in the app it may start anywhere.
  const NARROW_Q = "(max-width: 860px), (pointer: coarse) and (max-width: 1366px)"; // Keep this query aligned with the mobile breakpoint in app.css.
  const narrow = () => window.matchMedia(NARROW_Q).matches;
  function drawer(open, viaHistory) {
    const on = !!open && narrow();
    $("#app").classList.toggle("drawer", on);
    if (on) layerOpen("drawer", () => drawer(false, true));
    else if (!viaHistory) layerShut("drawer");
  }
  $("#menu").addEventListener("click", () => drawer(!$("#app").classList.contains("drawer")));
  $("#backdrop").addEventListener("click", () => drawer(false));
  let tx = null, ty = null, txScroll = false;
  const inHScroll = (el) => {
    for (; el && el !== document.body; el = el.parentElement) {
      if (el.scrollWidth > el.clientWidth + 1 && /(auto|scroll)/.test(getComputedStyle(el).overflowX)) return true;
    }
    return false;
  };
  document.addEventListener("touchstart", (e) => { const t = e.touches[0]; tx = t.clientX; ty = t.clientY; txScroll = inHScroll(e.target); }, { passive: true });
  document.addEventListener("touchend", (e) => {
    if (tx === null || !narrow()) return;
    const t = e.changedTouches[0], dx = t.clientX - tx, dy = t.clientY - ty;
    const open = $("#app").classList.contains("drawer");
    if (Math.abs(dx) > 60 && Math.abs(dx) > 2 * Math.abs(dy)) {
      const w = window.innerWidth;
      const fromOk = phone ? tx < 0.9 * w : tx > 0.1 * w && tx < 0.9 * w;
      if (!open && dx > 0 && fromOk && !txScroll) drawer(true);
      else if (open && dx < 0) drawer(false);
    }
    tx = null;
  }, { passive: true });

  // Pull to refresh, in the app only (a phone browser has its own): pulling down where nothing can scroll further up
  // (a list at its top, the bars, an empty page) reloads the page once pulled far enough.
  const PULL = { y0: null, x0: 0, d: 0, el: null, on: false };
  const PULL_AT = 64;   // px the indicator must travel (half the finger's travel) before release reloads
  const ptr = () => PULL.el || (PULL.el = Object.assign(document.body.appendChild(document.createElement("div")), {
    className: "ptr", innerHTML: '<svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" aria-hidden="true"><path d="M20 12a8 8 0 1 1-2.34-5.66"/><path d="M20 4v4.5h-4.5"/></svg>',
  }));
  function scrollsUp(el) {
    for (; el && el !== document.body && el !== document.documentElement; el = el.parentElement) {
      if (el.scrollTop > 0 && /(auto|scroll)/.test(getComputedStyle(el).overflowY)) return true;
    }
    return false;
  }
  function pullShow(d, release) {
    const el = ptr();
    el.style.transition = release ? "transform .2s ease, opacity .2s ease" : "none";
    el.style.transform = `translateY(${Math.min(d, PULL_AT * 1.4)}px) rotate(${d * 4}deg)`;
    el.style.opacity = String(Math.min(1, d / PULL_AT));
    el.classList.toggle("armed", d >= PULL_AT);
  }
  function setupPull() {   // called once the app's bridge is known (see "This phone" below)
    document.addEventListener("touchstart", (e) => {
      const target = e.target;
      PULL.y0 = null;
      if (e.touches.length !== 1 || document.querySelector("dialog[open]") || target.closest("textarea, input, select, .ab-menu") || scrollsUp(target)) return;
      PULL.y0 = e.touches[0].clientY; PULL.x0 = e.touches[0].clientX; PULL.d = 0; PULL.on = false;
    }, { passive: true });
    document.addEventListener("touchmove", (e) => {
      if (PULL.y0 === null) return;
      const t = e.touches[0], dy = t.clientY - PULL.y0, dx = t.clientX - PULL.x0;
      if (!PULL.on) {
        if (Math.abs(dx) > 12 && Math.abs(dx) > Math.abs(dy)) { PULL.y0 = null; return; }   // a sideways swipe
        if (dy < 10) { if (dy < -10) PULL.y0 = null; return; }
        if (scrollsUp(e.target)) { PULL.y0 = null; return; }
        PULL.on = true;
      }
      PULL.d = Math.max(0, dy / 2);
      pullShow(PULL.d, false);
    }, { passive: true });
    const pullEnd = (e) => {
      if (PULL.y0 === null) return;
      PULL.y0 = null;
      if (!PULL.on) return;
      PULL.on = false;
      if (e.type === "touchend" && PULL.d >= PULL_AT) {
        ptr().classList.add("spin");
        pullShow(PULL_AT, true);
        setTimeout(() => location.reload(), 150);
      } else pullShow(0, true);
    };
    document.addEventListener("touchend", pullEnd, { passive: true });
    document.addEventListener("touchcancel", pullEnd, { passive: true });
  }

  // ---------- History and live updates ----------
  async function loadHistory(initial) {
    if (!S.cur || S.loading) return;
    if (!S.ws || S.ws.readyState !== 1) { if (initial) $("#empty").textContent = t("connecting"); return; } // The open handler retries the initial history request.
    S.loading = true;
    const key = S.cur;
    const t0 = performance.now();
    try {
      const d = await req("history", { key, before: initial ? null : S.minSeq, turns: initial ? FIRST_TURNS : PAGE_TURNS });
      if (key !== S.cur) return;
      if (initial) { S.diag.hist = Math.round(performance.now() - t0); S.diag.histLen = JSON.stringify(d.events).length; diag(); }
      S.more = d.more;
      addEvents(d.events, initial ? "initial" : "older");
      if (initial) applyList(key, d.pending || []);
      if (initial) { setAgents(d.agents || [], d.now); setUsage(d.usage || null); }
    } catch (e) {
      if (key === S.cur) { $("#empty").hidden = false; $("#empty").textContent = t("historyError", { error: e.message }); }
    } finally {
      S.loading = false;
    }
  }
  $("#more-btn").addEventListener("click", () => loadHistory(false));
  // Fetch older turns automatically near the top.
  new IntersectionObserver((es) => { if (es[0].isIntersecting && S.more && !S.loading) loadHistory(false); },
    { root: $("#scroller"), rootMargin: "300px 0px 0px 0px" }).observe($("#more"));
  // Show connection latency, initial history latency, and history size for diagnostics.
  function diag(msg) {
    const d = S.diag, kb = (n) => t("kilobytes", { n: Math.round(n / 1024) });
    const parts = [];
    if (d.conn !== null) parts.push(t("connectionDiag", { seconds: (d.conn / 1000).toFixed(1) }));
    if (d.hist !== null) parts.push(t("historyDiag", { seconds: (d.hist / 1000).toFixed(1), size: kb(d.histLen) }));
    $("#diag").textContent = msg || parts.join(" · ");
  }

  function addEvents(events, mode) {
    if (!events || !events.length) { if (mode !== "live") render(mode); return; }
    for (const e of events) {
      S.ev.set(e.seq, e);
      if (mode !== "live" && (S.minSeq === null || e.seq < S.minSeq)) S.minSeq = e.seq;
    }
    if (S.minSeq === null) S.minSeq = Math.min(...S.ev.keys());
    render(mode);
  }

  // Group events into turns.
  function buildTurns() {
    const seqs = [...S.ev.keys()].sort((a, b) => a - b);
    const turns = [];
    let cur = null, tools = new Map();
    for (const q of seqs) {
      const e = S.ev.get(q);
      if (e.k === "prompt" || e.k === "peer") {
        cur = { head: e, items: [], n: 1, last: e.seq };
        turns.push(cur);
        tools = new Map();
        continue;
      }
      if (!cur) { cur = { head: null, items: [], n: 0, last: -1 }; turns.push(cur); }
      cur.n++; cur.last = e.seq;
      const last = cur.items[cur.items.length - 1];
      if (e.k === "tool") {
        const pair = { call: e, res: null };
        if (last && last.k === "tools") last.list.push(pair);
        else cur.items.push({ k: "tools", seq: e.seq, list: [pair] });
        tools.set(e.id, pair);
      } else if (e.k === "result") {
        const pair = tools.get(e.id);
        if (pair) pair.res = e;
      } else {
        cur.items.push(e);
      }
    }
    return turns;
  }

  const FOLD_PX = 320;   // Fold tall message bodies by default.
  function foldTop(id) { return `<button class="link fold fold-top" data-fold="${esc(id)}">${t("collapse")}</button>`; }
  function foldBar(id) { return `<div class="fold-bar"><button class="fold-btn" data-fold="${esc(id)}"></button></div>`; }
  const markdownByEvent = new WeakMap();
  function eventMarkdown(e) {
    const old = markdownByEvent.get(e);
    if (old && old.text === e.text) return old.html;
    const html = md(e.text);
    markdownByEvent.set(e, { text: e.text, html });
    return html;
  }
  function renderTurn(turn, idx) {
    const tid = turn.head ? `t${turn.head.seq}` : `t0-${idx}`;
    const tf = S.foldedTurns.has(tid);
    let h = `<section class="turn" data-tid="${tid}">`;
    if (turn.head) {
      const e = turn.head;
      const mid = `m${e.seq}`;
      const cls = e.k === "prompt" ? "me" : "peer";
      const who = e.k === "prompt" ? t("you") : t("fromPeer", { from: e.frm });
      const body = e.k === "prompt" ? esc(e.text) : md(e.text);
      h += `<div class="msg ${cls}" data-mid="${mid}"><div class="msg-head"><span class="who">${esc(who)}</span><span>${clock(e.ts)}</span>${foldTop(mid)}</div><div class="body${e.k === "prompt" ? "" : " md"}">${body}</div>${foldBar(mid)}</div>`;
    }
    if (!turn.items.length) return h + `</section>`;
    const texts = turn.items.filter((x) => x.k === "text");
    // A tool group has no timestamp of its own: use its first call's.
    const itemTs = (x) => x.ts ?? (x.list && x.list[0] && x.list[0].call.ts);
    const t0 = itemTs(turn.items[0]), t1 = itemTs(turn.items[turn.items.length - 1]);
    const aiWho = curSess()?.kind === "antigravity" ? t("antigravity") : curSess()?.agent === "codex" ? "Codex" : t("claude");
    h += `<div class="msg ai${tf ? " collapsed" : ""}"><div class="msg-head"><span class="who">${esc(aiWho)}</span><span>${clock(t0)}${t1 && clock(t1) !== clock(t0) ? " – " + clock(t1) : ""}</span>`;
    h += `<button class="link fold" data-turn="${tid}">${tf ? t("expandReply", { n: texts.length }) : t("collapse")}</button></div>`;
    if (tf) {
      const last = texts[texts.length - 1];
      h += last ? `<div class="body peek">${esc(last.text.replace(/\s+/g, " ").slice(0, 140))}</div>` : "";
      return h + `</div></section>`;
    }
    h += `<div class="reply">`;
    for (const it of turn.items) {
      if (it.k === "text") {
        const mid = `m${it.seq}`;
        h += `<div class="seg" data-mid="${mid}"><div class="seg-head">${foldTop(mid)}</div><div class="body md">${eventMarkdown(it)}</div>${foldBar(mid)}</div>`;
      } else if (it.k === "tools") {
        const gid = `g${it.seq}`;
        const names = [...new Set(it.list.map((x) => x.call.name))].join(t("listSeparator"));
        const errs = it.list.filter((x) => x.res && x.res.err).length;
        h += `<details class="tools" data-gid="${gid}"${S.openTools.has(gid) ? " open" : ""}><summary>${t(it.list.length === 1 ? "toolCall" : "toolCalls", { n: it.list.length, names: esc(names) })}${errs ? t("toolErrors", { n: errs }) : ""}</summary>`;
        for (const x of it.list) {
          const c = x.call;
          const tid2 = `x${c.seq}`;
          h += `<details class="tool${x.res && x.res.err ? " err" : ""}" data-gid="${tid2}"${S.openTools.has(tid2) ? " open" : ""}><summary><span class="tname">${esc(c.name)}</span> ${esc(c.summary || "")}${x.res ? "" : " …"}</summary>`;
          const ci = c.input ?? S.details.get(c.seq)?.input;
          h += ci === undefined ? `<pre class="lazy" data-q="${c.seq}">${t("loading")}</pre>` : `<pre>${esc(ci)}</pre>`;
          if (x.res) {
            const rt = x.res.text ?? S.details.get(x.res.seq)?.text;
            h += rt === undefined ? `<pre class="lazy" data-q="${x.res.seq}">${t("loading")}</pre>` : `<pre>${esc(rt || t("noOutput"))}</pre>`;
          }
          h += `</details>`;
        }
        h += `</details>`;
      } else if (it.k === "task") {
        h += `<p class="note task">${esc(it.text)}</p>`;
      } else if (it.k === "notice") {
        h += `<p class="note">${esc(it.text)}</p>`;
      }
    }
    h += `</div><div class="fold-bar turn-bar"><button class="fold-btn" data-turn="${tid}">${t("collapseTurn")}</button></div></div></section>`;
    return h;
  }

  // Measure bodies before folding; retain explicit choices and keep the latest segment open.
  function applyFolds(root) {
    const boxes = [...root.querySelectorAll("[data-mid]")];
    const lastSeg = [...document.querySelectorAll("#turns .seg")].pop();
    const heights = boxes.map((box) => box.querySelector(":scope > .body").scrollHeight);
    boxes.forEach((box, i) => {
      if (box === lastSeg) S.unfoldedMsgs.add(box.dataset.mid);
      const id = box.dataset.mid, long = heights[i] > FOLD_PX;
      box.classList.toggle("long", long);
      const folded = long && (S.foldedMsgs.has(id) || (!S.unfoldedMsgs.has(id) && box !== lastSeg));
      setFold(box, folded);
    });
  }
  function setFold(box, folded) {
    box.classList.toggle("folded", folded);
    const b = box.querySelector(":scope > .fold-bar .fold-btn");
    if (b) b.textContent = folded ? t("expandText") : t("collapseText");
  }
  function render(mode) {
    const sc = $("#scroller");
    const nearBottom = sc.scrollHeight - sc.scrollTop - sc.clientHeight < 120;
    const prevH = sc.scrollHeight, prevTop = sc.scrollTop;
    const turns = buildTurns();
    // Only rebuild changed turns to keep frequent live tool updates responsive on phones.
    const old = S.dom, next = new Map(), fresh = [];
    turns.forEach((t, i) => {
      const tid = t.head ? `t${t.head.seq}` : `t0-${i}`;
      const sig = `${S.foldedTurns.has(tid)}|${t.n}|${t.last}`;
      let node = old.get(tid);
      if (!node || node.sig !== sig) {
        const tmp = document.createElement("div");
        tmp.innerHTML = renderTurn(t, i);
        node = { el: tmp.firstElementChild, sig };
        fresh.push(node.el);
      }
      next.set(tid, node);
    });
    const container = $("#turns");
    for (const [id, node] of old) if (!next.has(id) || next.get(id).el !== node.el) node.el.remove();
    let cursor = container.firstElementChild;
    for (const node of next.values()) {
      if (node.el === cursor) cursor = cursor.nextElementSibling;
      else container.insertBefore(node.el, cursor);
    }
    S.dom = next;
    for (const el of fresh) { fixLinks(el); applyFolds(el); }
    $("#empty").hidden = turns.length > 0 || !$("#pending").hidden;
    if (!turns.length) $("#empty").textContent = t("emptySession");
    $("#more").hidden = !S.more;
    if (mode === "initial") sc.scrollTop = sc.scrollHeight;
    else if (mode === "older") sc.scrollTop = prevTop + (sc.scrollHeight - prevH);
    else if (mode === "live") {
      if (nearBottom) sc.scrollTop = sc.scrollHeight;
      else $("#new-pill").hidden = false;
    }
  }
  $("#scroller").addEventListener("scroll", () => {
    const sc = $("#scroller");
    if (sc.scrollHeight - sc.scrollTop - sc.clientHeight < 120) $("#new-pill").hidden = true;
  });
  $("#new-pill").addEventListener("click", () => { const sc = $("#scroller"); sc.scrollTop = sc.scrollHeight; $("#new-pill").hidden = true; });

  // Preserve message, turn, and tool folding choices during live updates.
  $("#turns").addEventListener("click", (e) => {
    const tb = e.target.closest("[data-turn]");
    if (tb) {
      const tid = tb.dataset.turn;
      S.foldedTurns.has(tid) ? S.foldedTurns.delete(tid) : S.foldedTurns.add(tid);
      render("keep");
      const again = document.querySelector(`.turn[data-tid="${tid}"]`);
      if (again && S.foldedTurns.has(tid)) keepInView(again);
      return;
    }
    const f = e.target.closest("[data-fold]");
    if (f) {
      const box = f.closest("[data-mid]");
      const id = box.dataset.mid;
      const folding = !box.classList.contains("folded");
      if (folding) { S.foldedMsgs.add(id); S.unfoldedMsgs.delete(id); } else { S.foldedMsgs.delete(id); S.unfoldedMsgs.add(id); }
      setFold(box, folding);
      if (folding) keepInView(box);
    }
  });
  // Keep a collapsed message header in view.
  function keepInView(el) {
    const sc = $("#scroller");
    const d = el.getBoundingClientRect().top - sc.getBoundingClientRect().top;
    if (d < 0) sc.scrollTop += d - 8;
  }
  $("#turns").addEventListener("toggle", (e) => {
    const d = e.target;
    if (!d.dataset || !d.dataset.gid) return;
    d.open ? S.openTools.add(d.dataset.gid) : S.openTools.delete(d.dataset.gid);
    if (d.open && d.classList.contains("tool")) loadDetails(d);
  }, true);
  // Fetch tool inputs and results lazily when expanded.
  async function loadDetails(d) {
    const pres = [...d.querySelectorAll(":scope > pre.lazy")];
    if (!pres.length) return;
    const key = S.cur;
    try {
      const r = await req("detail", { key, seqs: pres.map((p) => Number(p.dataset.q)) });
      if (key !== S.cur) return;
      for (const e of r.events) S.details.set(e.seq, e);
      for (const p of pres) {
        const e = S.details.get(Number(p.dataset.q));
        if (!e) continue;
        p.textContent = (e.k === "tool" ? e.input : e.text) || t("noOutput");
        p.classList.remove("lazy");
      }
    } catch (err) {
      pres.forEach((p) => { p.textContent = t("detailError", { error: err.message }); });
    }
  }
  $("#collapse-all").addEventListener("click", () => {
    const tids = [...document.querySelectorAll(".turn")].filter((t) => t.querySelector("[data-turn]")).map((t) => t.dataset.tid);
    const allFolded = tids.every((t) => S.foldedTurns.has(t));
    S.foldedTurns = allFolded ? new Set() : new Set(tids);
    $("#collapse-all").textContent = allFolded ? t("collapseAll") : t("expandAll");
    render("keep");
  });

  // ---------- Images and attachments ----------
  // The attachment menu offers images and arbitrary files; pasted and dropped images are compressed.
  // Convert images over 2000 pixels or 1.5 MB to JPEG; retain small screenshots unchanged.
  // Files selected through the file picker are uploaded unchanged, including images.
  const IMG_MAX_EDGE = 2000, IMG_KEEP_BYTES = 1.5e6, ATT_MAX_COUNT = 10, FILE_MAX_BYTES = 25 * 1024 * 1024, ATT_MAX_TOTAL = 30 * 1024 * 1024;
  S.atts = [];   // { kind: "image", name, url, data } | { kind: "file", name, size, data }
  function readURL(f) {
    return new Promise((ok, bad) => { const r = new FileReader(); r.onload = () => ok(r.result); r.onerror = () => bad(r.error || new Error(t("readFileError"))); r.readAsDataURL(f); });
  }
  function loadImg(url) {
    return new Promise((ok, bad) => { const i = new Image(); i.onload = () => ok(i); i.onerror = () => bad(new Error(t("readImageError"))); i.src = url; });
  }
  async function prepImage(f) {
    const url = await readURL(f);
    const img = await loadImg(url);
    const w = img.naturalWidth, h = img.naturalHeight;
    let out = url;
    if (f.size > IMG_KEEP_BYTES || Math.max(w, h) > IMG_MAX_EDGE || !/^image\/(png|jpeg|gif|webp)$/.test(f.type)) {
      const k = Math.min(1, IMG_MAX_EDGE / Math.max(w, h));
      const c = document.createElement("canvas");
      c.width = Math.round(w * k); c.height = Math.round(h * k);
      const g = c.getContext("2d");
      g.fillStyle = "#fff"; g.fillRect(0, 0, c.width, c.height); // Fill transparency before JPEG conversion.
      g.drawImage(img, 0, 0, c.width, c.height);
      out = c.toDataURL("image/jpeg", 0.85);
    }
    return { kind: "image", name: f.name || t("imageName"), url: out, data: out.slice(out.indexOf(",") + 1) };
  }
  async function prepFile(f) {
    if (f.size > FILE_MAX_BYTES) throw new Error(t("fileTooLarge", { size: fmtSize(f.size) }));
    const url = await readURL(f);
    return { kind: "file", name: f.name || t("fileName"), size: f.size, data: url.slice(url.indexOf(",") + 1) };
  }
  const fmtSize = (n) => (n >= 1048576 ? t("megabytes", { n: (n / 1048576).toFixed(1) }) : t("kilobytes", { n: Math.max(1, Math.round(n / 1024)) }));
  const attBytes = (list) => list.reduce((n, x) => n + x.data.length * 0.75, 0);
  // The file picker bypasses compression; pasted and dropped files follow their MIME types.
  async function addFiles(files, asFile) {
    const list = [...(files || [])];
    if (!list.length || !canSend()) return;
    const key = S.cur;
    const via = $("#via");
    for (const f of list) {
      if (S.atts.length >= ATT_MAX_COUNT) { via.classList.add("err"); via.textContent = t("attachmentCount", { n: ATT_MAX_COUNT }); break; }
      try {
        const x = !asFile && f.type.startsWith("image/") ? await prepImage(f) : await prepFile(f);
        if (key !== S.cur || !canSend()) return;
        if (attBytes(S.atts) + x.data.length * 0.75 > ATT_MAX_TOTAL) throw new Error(t("attachmentTotal"));
        S.atts.push(x);
      } catch (e) { via.classList.add("err"); via.textContent = t("fileError", { name: f.name, error: e.message }); }
    }
    renderThumbs();
  }
  function renderThumbs() {
    const box = $("#thumbs");
    box.hidden = !S.atts.length;
    const ni = S.atts.filter((x) => x.kind === "image").length, nf = S.atts.length - ni;
    box.innerHTML = S.atts.map((x, i) => x.kind === "image"
      ? `<div class="thumb"><img src="${esc(x.url)}" alt="${esc(x.name)}"><button type="button" class="thumb-x" data-i="${i}" aria-label="${t("remove")}">×</button></div>`
      : `<div class="thumb file" title="${esc(x.name)}"><span class="fname">${esc(x.name)}</span><span class="fsize">${fmtSize(x.size)}</span><button type="button" class="thumb-x" data-i="${i}" aria-label="${t("remove")}">×</button></div>`).join("")
      + (S.atts.length ? `<span class="thumb-note">${[ni && t("imageCount", { n: ni }), nf && t("fileCount", { n: nf })].filter(Boolean).join(t("listSeparator"))} · ${fmtSize(attBytes(S.atts))}</span>` : "");
  }
  $("#thumbs").addEventListener("click", (e) => {
    const b = e.target.closest(".thumb-x");
    if (b) { S.atts.splice(Number(b.dataset.i), 1); renderThumbs(); }
  });
  // Native label activation opens file pickers reliably in Android browsers and WebViews.
  function attachMenu(open, viaHistory) {
    const was = !$("#attach-menu").hidden;
    $("#attach-menu").hidden = !open;
    $("#attach").setAttribute("aria-expanded", String(open));
    if (open && !was) layerOpen("attach", () => attachMenu(false, true));
    else if (!open && !viaHistory) layerShut("attach");
  }
  $("#attach").addEventListener("click", () => attachMenu($("#attach-menu").hidden));
  $("#attach-menu").addEventListener("click", () => setTimeout(() => attachMenu(false), 0));
  document.addEventListener("pointerdown", (e) => { if (!e.target.closest(".attach-wrap")) attachMenu(false); });
  $("#file-img").addEventListener("change", (e) => { addFiles(e.target.files, false); e.target.value = ""; });
  $("#file-any").addEventListener("change", (e) => { addFiles(e.target.files, true); e.target.value = ""; });
  $("#input").addEventListener("paste", (e) => {
    const files = [...(e.clipboardData?.files || [])];
    if (files.length) { e.preventDefault(); addFiles(files, false); }
  });
  const comp = $("#composer");
  comp.addEventListener("dragover", (e) => { if ([...e.dataTransfer.types].includes("Files")) { e.preventDefault(); comp.classList.add("dragging"); } });
  comp.addEventListener("dragleave", (e) => { if (!comp.contains(e.relatedTarget)) comp.classList.remove("dragging"); });
  comp.addEventListener("drop", (e) => { e.preventDefault(); comp.classList.remove("dragging"); addFiles(e.dataTransfer.files, false); });

  // ---------- Composer ----------
  // Cap the mobile composer at five lines, then offer full-screen editing; desktop caps at 40% height.
  const MAX_LINES = 5;
  function autosize() {
    const t = $("#input"), full = $("#composer").classList.contains("full");
    const cs = getComputedStyle(t);
    const lh = parseFloat(cs.lineHeight) || 24;
    const pad = parseFloat(cs.paddingTop) + parseFloat(cs.paddingBottom);
    const bd = parseFloat(cs.borderTopWidth) + parseFloat(cs.borderBottomWidth);
    t.style.height = "auto";
    const lines = Math.round((t.scrollHeight - pad) / lh);
    const showExpand = full || (narrow() && lines >= MAX_LINES);
    $("#expand").hidden = !showExpand;   // Place the expand control above Send, outside the text area.
    if (full) { t.style.height = ""; return; }
    const max = narrow() ? lh * MAX_LINES + pad + bd : window.innerHeight * 0.4;
    t.style.height = Math.min(t.scrollHeight + bd, max) + "px";
  }
  // Fit full-screen editing to the visual viewport so the keyboard cannot obscure Send.
  function setFull(on, viaHistory) {
    const c = $("#composer");
    c.classList.toggle("full", on);
    if (on) layerOpen("full", () => setFull(false, true));
    else if (!viaHistory) layerShut("full");
    $("#expand").textContent = on ? t("collapse") : t("expandIcon");
    $("#expand").title = $("#expand").ariaLabel = on ? t("exitFull") : t("fullscreenEditor");
    fitFull();
    autosize();
    if (on) $("#input").focus();
  }
  function fitFull() {
    const c = $("#composer"), vv = window.visualViewport;
    const on = c.classList.contains("full") && vv;
    c.style.top = on ? vv.offsetTop + "px" : "";
    c.style.height = on ? vv.height + "px" : "";
  }
  window.visualViewport?.addEventListener("resize", fitFull);
  window.visualViewport?.addEventListener("scroll", fitFull);
  window.addEventListener("resize", autosize);
  $("#expand").addEventListener("click", () => setFull(!$("#composer").classList.contains("full")));
  $("#input").addEventListener("input", autosize);
  $("#input").addEventListener("keydown", (e) => {
    if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) { e.preventDefault(); $("#composer").requestSubmit(); }
    else if (e.key === "Escape" && $("#composer").classList.contains("full")) setFull(false);
  });

  // ---------- Pending messages ----------
  // Show a pending bubble immediately until the message appears in the transcript.
  // The agent holds messages for five seconds for recall before typing them through tmux.
  // Busy sessions queue input inside Claude Code; the agent owns message state.
  // Browser-generated message IDs deduplicate retries and recall requests that arrive before sends.
  // Browser-only states: local, recalling, rejected, and lost after an agent restart.
  const FINAL = new Set(["delivered", "recalled", "dismissed"]);
  const newCid = () => (crypto.randomUUID ? crypto.randomUUID() : Date.now().toString(36) + Math.random().toString(36).slice(2));
  $("#composer").addEventListener("submit", (e) => {
    e.preventDefault();
    const text = $("#input").value.trim();
    if ((!text && !S.atts.length) || !S.cur || !canSend()) return;
    const atts = S.atts.slice(), nimg = atts.filter((x) => x.kind === "image").length;
    const it = { cid: newCid(), key: S.cur, text, atts, nimg, nfile: atts.length - nimg, state: "local", at: Date.now() };
    S.items.set(it.cid, it);
    $("#input").value = ""; S.drafts[S.cur] = ""; S.atts = []; renderThumbs(); attachMenu(false);
    $("#via").classList.remove("err"); renderHead();
    setFull(false);
    renderPending();
    const sc = $("#scroller"); sc.scrollTop = sc.scrollHeight;
    submitItem(it);
  });
  async function submitItem(it) {
    if (it.inflight || !canSend(it.key)) return;
    it.inflight = true;
    try {
      const pick = (k) => (it.atts || []).filter((x) => x.kind === k).map(({ name, data }) => ({ name, data }));
      const images = pick("image"), files = pick("file");
      const bytes = [...images, ...files].reduce((n, x) => n + x.data.length, 0);
      const d = await req("send", { key: it.key, cid: it.cid, text: it.text, images, files }, 12000 + bytes / 50);   // Allow attachment upload time at about 50 KB/s.
      if (it.state === "local") upsert(it.key, d.item);
    } catch (e) {
      if (it.state !== "local") return;
      if (e.transient) it.note = e.message;
      else { it.state = "rejected"; it.error = e.message; }
    } finally {
      it.inflight = false;
      renderPending();
    }
  }
  function flushLocal() {
    for (const it of S.items.values()) {
      if (it.state === "local") submitItem(it);
      else if (it.state === "recalling" && !it.recalling) recallItem(it);
    }
  }
  function upsert(key, a) {
    if (!a) return;
    let it = S.items.get(a.cid);
    if (FINAL.has(a.state)) { S.items.delete(a.cid); return; }
    if (!it) { it = { cid: a.cid, key }; S.items.set(a.cid, it); }
    if (it.state === "recalling" && a.state === "hold") return;   // Wait for the in-flight recall result.
    Object.assign(it, { state: a.state, text: a.text ?? it.text, nimg: a.nimg ?? it.nimg, nfile: a.nfile ?? it.nfile, via: a.via, error: a.error, at: a.at ?? it.at, note: "" });
    if (a.state === "hold") it.deadline = Date.now() + (a.left || 0);
  }
  // Reconcile the complete pending list, including recently finished items.
  function applyList(key, items) {
    const seen = new Set();
    for (const a of items || []) { seen.add(a.cid); upsert(key, a); }
    for (const it of [...S.items.values()]) {
      if (it.key !== key || seen.has(it.cid) || ["local", "recalling", "rejected", "lost"].includes(it.state)) continue;
      if (it.state === "hold") { it.state = "lost"; it.error = t("lostHeld"); }
      else if (it.state === "sending") { it.state = "lost"; it.error = t("lostSending"); }
      else S.items.delete(it.cid);   // Treat forgotten sent items as delivered.
    }
    if (key === S.cur) renderPending();
  }
  function renderPending() {
    const list = [...S.items.values()].filter((x) => x.key === S.cur).sort((a, b) => a.at - b.at);
    const box = $("#pending");
    box.innerHTML = list.map(pendingHTML).join("");
    box.hidden = !list.length;
    if (list.length) $("#empty").hidden = true;
    tick();
  }
  function pendingHTML(it) {
    const s = curSess(), busy = s && s.status === "busy";
    const B = (act, label, main) => `<button type="button" class="pbtn${main ? " main" : ""}"${["flush", "retry", "resend", "force"].includes(act) && !canSend() ? " disabled" : ""} data-act="${act}">${label}</button>`;

    let st = "", btns = "";
    switch (it.state) {
      case "local": st = it.note ? t("localRetry", { error: esc(it.note) }) : t("submitting"); btns = B("recall", t("recall"), 1); break;
      case "recalling": st = t("recalling"); break;
      case "hold": st = `<span data-left="${esc(it.cid)}"></span>`; btns = B("recall", t("recall"), 1) + B("flush", t("flush")); break;
      case "sending": st = t("sending"); break;
      case "sent": st = busy ? t("sentBusy") : t("sentWaiting"); btns = (busy ? B("force", t("force"), 1) : "") + B("dismiss", t("dismiss")); break;
      case "queued": st = busy ? t("queuedBusy") : t("queuedReady"); btns = (busy ? B("force", t("force"), 1) : "") + B("dismiss", t("dismiss")); break;
      case "failed": st = t("sendError", { error: esc(it.error || "") }); btns = B("retry", t("retry"), 1) + B("restore", t("restore")); break;
      case "rejected": st = t("sendError", { error: esc(it.error || "") }); btns = B("restore", t("restore"), 1) + B("forget", t("forget")); break;
      case "lost": st = esc(it.error || ""); btns = B("resend", t("resend"), 1) + B("restore", t("restore")) + B("forget", t("forget")); break;
    }
    if (it.note2) st += `<span class="perr">${esc(it.note2)}</span>`;
    const bad = ["failed", "rejected", "lost"].includes(it.state);
    const who = t("you");
    // Pending messages are always the owner's own input.
    return `<div class="msg me pend${bad ? " bad" : ""}" data-cid="${esc(it.cid)}"><div class="msg-head"><span class="who">${who}</span><span>${clock(it.at)}</span><span class="ptag">${bad ? t("notSent") : t("pending")}</span></div>`
      + `<div class="body">${esc(it.text || "")}${it.nimg || it.nfile ? `<div class="pimg">${t("attached")} ${[it.nimg && t("imageCount", { n: it.nimg }), it.nfile && t("fileCount", { n: it.nfile })].filter(Boolean).join(t("listSeparator"))}</div>` : ""}</div>`
      + `<div class="pbar"><span class="pst">${st}</span>${btns ? `<span class="pbtns">${btns}</span>` : ""}</div></div>`;
  }
  // Update countdown text without rebuilding buttons during pointer interaction.
  function tick() {
    for (const el of document.querySelectorAll("#pending [data-left]")) {
      const it = S.items.get(el.dataset.left);
      const left = it ? Math.ceil((it.deadline - Date.now()) / 1000) : 0;
      el.textContent = left > 0 ? t("holdCountdown", { n: left }) : t("sendingNow");
    }
  }
  setInterval(tick, 500);
  $("#pending").addEventListener("click", async (e) => {
    const b = e.target.closest("[data-act]");
    if (!b) return;
    const it = S.items.get(b.closest("[data-cid]").dataset.cid);
    if (!it) return;
    const act = b.dataset.act;
    if (["flush", "retry", "resend", "force"].includes(act) && !canSend()) return;
    it.note2 = "";
    if (act === "recall") return recallItem(it);
    if (act === "force") return askForce(it);
    if (act === "forget") { S.items.delete(it.cid); return renderPending(); }
    if (act === "restore") {
      if (it.state === "failed") req("dismiss", { key: it.key, cid: it.cid }, 10000).catch(() => {});
      S.items.delete(it.cid); putBack(it); return renderPending();
    }
    if (act === "resend") {   // Use a fresh ID when the agent no longer remembers the original message.
      S.items.delete(it.cid);
      Object.assign(it, { cid: newCid(), state: "local", note: "", error: "", at: Date.now() });
      S.items.set(it.cid, it); renderPending();
      return submitItem(it);
    }
    b.disabled = true;
    try { await req(act, { key: it.key, cid: it.cid }, 10000); }    // Flush, retry, and dismiss results arrive in pending-list updates.
    catch (err) { it.note2 = t("actionError", { action: b.textContent, error: err.message }); renderPending(); }
  });
  // "Send now": one tap, then a short confirmation, because it interrupts the session's current step.
  const fsDlg = $("#force-dlg");
  let fsItem = null;
  function askForce(it) {
    fsItem = it;
    $("#fs-err").textContent = "";
    const go = $("#fs-go");
    go.disabled = false; go.textContent = t("forceGo");
    fsDlg.showModal(); layerOpen("force-dlg", () => closeDlg(fsDlg));
    $("#fs-cancel").focus();
  }
  $("#fs-cancel").addEventListener("click", () => closeDlg(fsDlg));
  $("#force-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const it = fsItem;
    if (!it) return closeDlg(fsDlg);
    const go = $("#fs-go");
    go.disabled = true; go.textContent = t("forcing");
    try {
      const d = await req("force", { key: it.key, cid: it.cid }, 15000);
      closeDlg(fsDlg);
      if (d && d.how === "idle") { it.note2 = t("forceIdle"); renderPending(); }
    } catch (err) {
      $("#fs-err").textContent = t("forceError", { error: err.message });
      go.disabled = false; go.textContent = t("forceGo");
    }
  });
  // Restore text only after the agent confirms that the held message was recalled.
  async function recallItem(it) {
    it.state = "recalling"; it.recalling = true; renderPending();
    try {
      await req("recall", { key: it.key, cid: it.cid }, 10000);
      S.items.delete(it.cid);
      putBack(it);
    } catch (e) {
      if (e.transient) it.note2 = t("recallRetry", { error: e.message });
      else {
        it.note2 = t("recallError", { error: e.message });
        if (it.state === "recalling") it.state = "sent";   // The agent already sent it; subsequent list updates provide the exact state.
      }
    } finally {
      it.recalling = false;
      renderPending();
    }
  }
  function putBack(it) {
    if (it.key !== S.cur) { S.drafts[it.key] = [S.drafts[it.key], it.text].filter(Boolean).join("\n\n"); return; }
    const t = $("#input");
    t.value = [t.value.trim(), it.text].filter(Boolean).join("\n\n");
    if (it.atts && it.atts.length) { S.atts = [...S.atts, ...it.atts].slice(0, ATT_MAX_COUNT); renderThumbs(); }
    autosize();
  }

  // ---------- Start and exit sessions ----------
  // Start background Claude Code sessions in a separate tmux server.
  const dlg = $("#new-dlg");
  let nsDirs = [], nsHome = "";
  const tilde = (p) => (nsHome && (p === nsHome || p.startsWith(nsHome + "/")) ? "~" + p.slice(nsHome.length) : p);
  function renderDirs() {
    const q = $("#ns-cwd").value.trim().toLowerCase();
    const list = nsDirs.filter((d) => !q || tilde(d).toLowerCase().includes(q.replace(/^~\/?/, ""))).slice(0, 30);
    $("#ns-dirs").innerHTML = list.map((d) => `<button type="button" data-d="${esc(tilde(d))}" title="${esc(d)}">${esc(tilde(d))}</button>`).join("");
  }
  // With several computers online, the dialog first asks which one; the choice is remembered.
  function nsMachines() {
    const online = S.machines, sel = $("#ns-host");
    const last = sel.value || store.get("console.newMachine");
    sel.innerHTML = online.map((x) => `<option value="${esc(x.id)}"${x.id === last ? " selected" : ""}>${esc(x.name || x.id)}</option>`).join("");
    $("#ns-host-row").hidden = online.length < 2;
  }
  // Which computer to ask; nothing when none is online (the relay then answers "offline").
  const nsHost = () => ($("#ns-host").options.length ? { machine: $("#ns-host").value } : {});
  $("#new-sess").addEventListener("click", async () => {
    $("#ns-err").textContent = "";
    $("#ns-go").disabled = false; $("#ns-go").textContent = t("start");
    dlg.showModal(); layerOpen("new-dlg", () => closeDlg(dlg));
    nsMachines();
    await nsLoad();
  });
  $("#ns-host").addEventListener("change", () => { store.set("console.newMachine", $("#ns-host").value); nsLoad(); });
  async function nsLoad() {
    $("#ns-err").textContent = "";
    try {
      const d = await req("dirs", nsHost());
      nsDirs = d.dirs || []; nsHome = d.home || "";
      const sel = $("#ns-account"), last = store.get("console.newAccount");
      sel.innerHTML = (d.accounts || []).map((a) => `<option${a === last ? " selected" : ""}>${esc(a)}</option>`).join("");
      $("#ns-mode").hidden = !d.window;
      const lastMode = d.window ? store.get("console.newMode") : null;
      for (const r of document.querySelectorAll('input[name="ns-mode"]')) r.checked = r.value === (lastMode || "background");
      nsNote();
      if (!$("#ns-cwd").value) $("#ns-cwd").value = store.get("console.newCwd") || "";
      renderDirs();
    } catch (e) { $("#ns-err").textContent = t("dirsError", { error: e.message }); }
  }
  const nsModeValue = () => (!$("#ns-mode").hidden && document.querySelector('input[name="ns-mode"]:checked')?.value) || "background";
  function nsNote() { $("#ns-note").textContent = t(nsModeValue() === "window" ? "newWindowNote" : "newSessionNote"); }
  $("#ns-mode").addEventListener("change", nsNote);
  $("#ns-cwd").addEventListener("input", renderDirs);
  $("#ns-dirs").addEventListener("click", (e) => {
    const b = e.target.closest("button[data-d]");
    if (b) { $("#ns-cwd").value = b.dataset.d; renderDirs(); }
  });
  $("#ns-cancel").addEventListener("click", () => closeDlg(dlg));
  $("#new-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    const account = $("#ns-account").value, cwd = $("#ns-cwd").value.trim(), text = $("#ns-text").value.trim();
    if (!account || !cwd) return;
    const go = $("#ns-go");
    go.disabled = true; go.textContent = t("starting");
    $("#ns-err").textContent = "";
    try {
      const mode = nsModeValue();
      const resume = ($("#ns-resume")?.value || "").trim();
      const d = await req("spawn", { account, cwd, text, mode, resume, ...nsHost() });
      store.set("console.newAccount", account); store.set("console.newCwd", cwd); store.set("console.newMode", mode);
      $("#ns-text").value = "";
      if ($("#ns-resume")) $("#ns-resume").value = "";
      closeDlg(dlg);
      select(d.key);
    } catch (err) {
      $("#ns-err").textContent = t("spawnError", { error: err.message });
    } finally {
      go.disabled = false; go.textContent = t("start");
    }
  });
  // Confirm session exits in a dialog to prevent accidental shutdown.
  // The agent confirms success only after the process exits, closing background tmux sessions too.
  const exDlg = $("#exit-dlg");
  let exKey = null;
  $("#exit-sess").addEventListener("click", () => {
    const s = curSess(), b = $("#exit-sess");
    $("#ex-err").textContent = "";
    const go = $("#ex-go");
    if (!s || b.dataset.why) {
      exKey = null;
      $("#ex-title").textContent = t("cannotExit");
      $("#ex-body").textContent = b.dataset.why || t("alreadyEnded");
      go.hidden = true; $("#ex-cancel").textContent = t("gotIt");
    } else {
      exKey = s.key;
      $("#ex-title").textContent = t("exitTitle", { title: sessTitle(s) });
      $("#ex-body").textContent = t("exitDetails", { account: s.account, cwd: shortCwd(s.cwd), pid: s.pid })
        + (s.status === "busy" ? t("exitBusy") : "") + t(s.kind === "antigravity" ? "exitNoteAg" : "exitNote");
      go.hidden = false; go.disabled = false; go.textContent = t("exit"); $("#ex-cancel").textContent = t("cancel");
    }
    exDlg.showModal(); layerOpen("exit-dlg", () => closeDlg(exDlg));
    $("#ex-cancel").focus();   // Focus Cancel to prevent accidental exit on Enter.
  });
  $("#ex-cancel").addEventListener("click", () => closeDlg(exDlg));
  $("#exit-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!exKey) return closeDlg(exDlg);
    const go = $("#ex-go");
    go.disabled = true; go.textContent = t("exiting");
    try {
      await req("kill", { key: exKey }, 25000);
      closeDlg(exDlg);
      if (exKey === S.cur) { const v = $("#via"); v.classList.remove("err"); v.textContent = t("exited"); }
    } catch (err) {
      $("#ex-err").textContent = t("exitError", { error: err.message });
      go.disabled = false; go.textContent = t("tryAgain");
    }
  });

  // ---------- Back button: one history entry per open layer ----------
  // Opening the drawer, a dialog, the attach menu or the full-screen editor pushes a history entry, so the
  // browser's (or the phone's) Back closes the top layer first and only leaves the page at the bottom.
  // A layer closed from the page itself drops its entry with history.go(-n); that popstate is skipped.
  const L = { stack: [], skip: 0, after: [] };
  function layerOpen(name, close) {
    if (L.stack.some((l) => l.name === name)) return;
    L.stack.push({ name, close });
    history.pushState({ layer: name, n: L.stack.length }, "");
  }
  function layerShut(name) {
    const i = L.stack.findIndex((l) => l.name === name);
    if (i < 0) return;
    const gone = L.stack.splice(i);
    for (const l of gone.slice(1).reverse()) l.close();   // layers opened on top of it close too
    L.skip++;
    history.go(-gone.length);
  }
  // Close a dialog from the page: drop its history entry first, so later replaceState calls hit the right entry.
  function closeDlg(d) { layerShut(d.id); if (d.open) d.close(); }
  function afterHistory(fn) { if (L.skip > 0) L.after.push(fn); else fn(); }
  window.addEventListener("popstate", () => {
    if (L.skip > 0) {
      L.skip--;
      if (!L.skip) { const fns = L.after.splice(0); fns.forEach((f) => f()); }
      return;
    }
    const top = L.stack.pop();
    if (top) top.close();
  });
  for (const id of ["new-dlg", "exit-dlg"]) $("#" + id).addEventListener("close", () => layerShut(id));

  // ---------- Which computer this is ----------
  function setComputer(name) {
    if (typeof name !== "string" || !name.trim()) return;
    S.computer = name.trim();   // with several computers, the relay joins their names ("A · B")
    renderComputer();
  }
  // Which computer the page is about. The drawer lists every computer's sessions, so its header says how many there
  // are (the joined names would be cut off and read as the first computer's name). The app bar and the tab title
  // follow the open session: its own computer's name; with no session open, the same as the drawer header.
  function computerLabel() { return multiMachine() ? t("computers", { n: S.machines.length }) : S.computer; }
  function renderComputer() {
    const all = computerLabel(), mid = S.cur ? machineOf(S.cur) : "";
    if (!all) return;             // nothing heard from the relay yet
    const here = (mid && machineName(mid)) || all;
    $("#computer-name").textContent = all;
    $("#ab-name").textContent = here;
    document.title = `${here} · ${t("pageTitle")}`;
  }

  // ---------- Keep the page on the relay's version ----------
  // The app keeps this page open for days. After the relay is upgraded the WebSocket reconnects, but the page would
  // keep running its old script; the relay's `agent` status names its page version, so reload at a moment that
  // loses nothing (nothing typed or attached, no dialog or drawer open), trying again when the app is hidden or shown.
  const WEB = (document.querySelector('meta[name="tentacle-web"]') || {}).content || "";
  let staleFor = "";
  function checkWeb(v) {
    if (!WEB || typeof v !== "string" || !v || v === WEB) return;
    staleFor = v;
    reloadIfIdle();
  }
  function reloadIfIdle() {
    // Once per version and tab (sessionStorage survives the reload), so a stale cache can never cause a loop.
    let done = null; try { done = sessionStorage.getItem("console.reloadedFor"); } catch {}
    if (!staleFor || done === staleFor) return;
    const busy = $("#input").value.trim() || S.atts.length || Object.values(S.drafts).some(Boolean)
      || document.querySelector("dialog[open]") || $("#app").classList.contains("drawer");
    if (busy) return;
    try { sessionStorage.setItem("console.reloadedFor", staleFor); } catch { return; }
    location.reload();
  }
  document.addEventListener("visibilitychange", reloadIfIdle);

  // ---------- This phone (only inside the Tentacle app) ----------
  // The app injects a read-only bridge: status() returns the phone side's state as JSON and
  // open(target) opens a native screen ("phone", "alerts", "update"). Ordinary browsers have no bridge.
  const phone = window.TentaclePhone && typeof window.TentaclePhone.status === "function" ? window.TentaclePhone : null;
  const P = { sig: "", shrinkTimer: null, status: null };
  function phoneStatus() {
    try { const s = JSON.parse(phone.status()); return s && s.allowed !== false && s.v ? s : null; } catch { return null; }
  }
  function phoneOpen(target) { try { phone.open(target); } catch {} }
  function attentionText(a) {
    if (a.kind === "stopped") return [t("pillStopped"), "phone"];
    if (a.kind === "offline") return [t("pillOffline"), "phone"];
    if (a.kind === "alerts") return [a.count === 1 ? t("pillAlertsOne") : t("pillAlerts", { n: a.count }), "alerts"];
    if (a.kind === "update") return [t("pillUpdate", { v: a.version }), "update"];
    return null;
  }
  function renderPhone() {
    if (!phone) return;
    const s = phoneStatus();
    P.status = s;
    const card = $("#phone-card"), pill = $("#phone-pill");
    card.hidden = !s;
    if (!s) { pill.hidden = true; $("#menu-dot").hidden = true; $("#ab-dot-attn").hidden = true; return; }
    $("#phone-device").textContent = s.device || "";
    const names = { lan: t("pathLan"), tailnet: t("pathTailnet"), tunnel: t("pathTunnel") };
    const parts = [s.running ? t("phoneRunning") : t("phoneStopped")];
    if (s.running) parts.push((s.paths || []).map((x) => names[x] || x).join(" + ") || t("phoneNoPath"));
    if (s.alerts > 0) parts.push(s.alerts === 1 ? t("phoneAlertsOne") : t("phoneAlerts", { n: s.alerts }));
    if (s.update) parts.push(t("phoneUpdate", { v: s.update }));
    $("#phone-line").textContent = parts.join(" · ");
    const att = (s.attention || []).map((a) => [a, attentionText(a)]).filter((x) => x[1]);
    card.classList.toggle("attn", att.length > 0);
    $("#menu-dot").hidden = !att.length;
    $("#ab-dot-attn").hidden = !att.length;
    $("#menu").title = att.length ? t("phoneAttention") : "";
    if (!att.length) { pill.hidden = true; P.sig = ""; return; }
    const [a, [text, target]] = att[0];
    const sig = JSON.stringify(att.map((x) => x[0]));
    pill.textContent = text;
    pill.dataset.target = target;
    pill.setAttribute("aria-label", text);
    if (sig !== P.sig) {          // something new: show the full pill again, then shrink it to a dot
      P.sig = sig;
      pill.hidden = false;
      pill.classList.remove("small");
      clearTimeout(P.shrinkTimer);
      P.shrinkTimer = setTimeout(() => pill.classList.add("small"), 6000);
    }
  }
  if (phone) {
    document.documentElement.classList.add("in-app");
    setupPull();
    $("#app-bar").hidden = false;
    $("#ab-sessions").addEventListener("click", () => drawer(!$("#app").classList.contains("drawer")));
    const abMenu = (open, viaHistory) => {
      const was = !$("#ab-menu").hidden;
      $("#ab-menu").hidden = !open;
      $("#ab-more").setAttribute("aria-expanded", String(open));
      if (open && !was) layerOpen("ab-menu", () => abMenu(false, true));
      else if (!open && !viaHistory) layerShut("ab-menu");
    };
    $("#ab-more").addEventListener("click", () => abMenu($("#ab-menu").hidden));
    $("#ab-collapse").addEventListener("click", () => { abMenu(false); $("#collapse-all").click(); });
    $("#ab-exit").addEventListener("click", () => { abMenu(false); $("#exit-sess").click(); });
    document.addEventListener("pointerdown", (e) => { if (!e.target.closest(".ab-acts")) abMenu(false); });
    $("#phone-card").addEventListener("click", () => { drawer(false); phoneOpen("phone"); });
    $("#phone-pill").addEventListener("click", (e) => phoneOpen(e.currentTarget.dataset.target || "phone"));
    window.addEventListener("tentaclephonechange", renderPhone);
    document.addEventListener("visibilitychange", () => { if (document.visibilityState === "visible") renderPhone(); });
    setInterval(renderPhone, 5000);
  }

  // ---------- Sub-agent panel ----------
  // One line by default ("3 sub-agents running"); expanded it lists the running ones with their
  // latest activity and how long they have run, and the finished ones collapsed below.
  // Times come from the computer's clock; `skew` maps them onto this device's clock.
  S.agents = []; S.agentsOpen = false; S.agentsFinishedOpen = false; S.agentSkew = 0;
  // ---------- Usage bars (the footer line under the input) ----------
  // The same bars as the owner's Token Tracker status line, for the account of the session in view:
  // 5-hour and weekly limits, the per-model weekly bucket and this session's context use.
  // Errors and "view only" notes still take the line when they apply.
  function setUsage(u) {
    S.usage = u && ((u.limits && u.limits.length) || u.ctx != null) ? u : null;
    renderHead();
  }
  function fitUsage() {
    const u = document.querySelector("#via .usage");
    if (!u) return;
    u.classList.remove("fit1", "fit2", "fit3");
    for (const c of ["fit1", "fit2", "fit3"]) {
      if (u.scrollWidth <= u.clientWidth) break;
      u.classList.add(c);
    }
  }
  window.addEventListener("resize", fitUsage);
  function usageDur(sec) {
    if (sec >= 86400) return `${Math.floor(sec / 86400)}d${Math.floor(sec % 86400 / 3600)}h`;
    if (sec >= 3600) return `${Math.floor(sec / 3600)}h${Math.floor(sec % 3600 / 60)}m`;
    if (sec >= 60) return `${Math.floor(sec / 60)}m`;
    return `${sec}s`;
  }
  function usageTokens(n) {
    if (n >= 1000000) return `${(n / 1000000).toFixed(1)}M`;
    if (n >= 1000) return `${Math.round(n / 1000)}k`;
    return String(Math.round(n));
  }
  function usageHTML(u) {
    const item = (label, pct, left, stale, tip) => {
      const p = Math.max(0, Math.min(100, pct)), lvl = p < 50 ? "ok" : p < 80 ? "mid" : "high";
      return `<span class="u-item u-${lvl}" title="${esc(tip)}"><b>${esc(label)}</b><i class="u-bar"><i style="width:${p.toFixed(0)}%"></i></i>`
        + `<span>${p.toFixed(0)}%${stale ? "~" : ""}</span>${left != null ? `<span class="u-reset">${usageDur(left)}</span>` : ""}</span>`;
    };
    const parts = (u.limits || []).map((x) => item(x.label, x.pct, x.left, x.stale,
      t("usageTip", { label: x.label, pct: x.pct.toFixed(0) }) + (x.left != null ? t("usageReset", { d: usageDur(x.left) }) : "")
      + (x.stale ? t("usageStale") : "")));
    if (u.ctx != null) {
      const used = Math.max(0, Math.min(100, u.ctx));
      const leftPct = u.ctxLeft != null ? Math.max(0, Math.min(100, u.ctxLeft)) : Math.max(0, 100 - used);
      const lvl = used < 50 ? "ok" : used < 80 ? "mid" : "high";
      const remTok = u.ctxRemTokens != null ? usageTokens(u.ctxRemTokens) : null;
      const tip = t("usageCtxDetail", { used: used.toFixed(0), left: leftPct.toFixed(0) })
        + (remTok ? t("usageCtxTokens", { rem: remTok }) : "");
      parts.push(`<span class="u-item u-${lvl}" title="${esc(tip)}"><b>Ctx</b><i class="u-bar"><i style="width:${used.toFixed(0)}%"></i></i>`
        + `<span>${esc(t("usageCtxLeft", { pct: leftPct.toFixed(0) }))}</span>${remTok ? `<span class="u-reset">${esc(remTok)}</span>` : ""}</span>`);
    }
    return `<span class="usage" role="group" aria-label="${esc(t("usageAria"))}">${parts.join("")}</span>`;
  }

  function setAgents(list, now) {
    S.agents = Array.isArray(list) ? list : [];
    if (typeof now === "number") S.agentSkew = Date.now() - now;
    renderAgents();
  }
  function dur(ms) {
    const s = Math.max(0, Math.round(ms / 1000));
    if (s < 60) return `${s}s`;
    const m = Math.floor(s / 60);
    if (m < 60) return `${m}m ${String(s % 60).padStart(2, "0")}s`;
    return `${Math.floor(m / 60)}h ${String(m % 60).padStart(2, "0")}m`;
  }
  function agentRow(a) {
    const end = a.running ? Date.now() - S.agentSkew : a.lastAt;
    const took = a.startedAt ? dur(end - a.startedAt) : "";
    const title = a.description || a.name || a.id;
    const type = a.type && a.type !== a.name ? a.type : "";
    return `<div class="agent${a.running ? " running" : ""}"><div class="agent-top"><span class="dot ${a.running ? "busy" : "done"}"></span>`
      + `<span class="agent-name">${esc(title)}</span>${type ? `<span class="badge">${esc(type)}</span>` : ""}`
      + `<span class="agent-time" data-start="${a.running && a.startedAt ? a.startedAt : ""}">${took ? esc(a.running ? t("agentFor", { d: took }) : t("agentRan", { d: took })) : ""}</span></div>`
      + (a.activity ? `<div class="agent-act">${esc(a.activity)}</div>` : "") + `</div>`;
  }
  function renderAgents() {
    const box = $("#agents"), list = S.agents || [];
    box.hidden = !S.cur || !list.length;
    if (box.hidden) return;
    const run = list.filter((a) => a.running), done = list.filter((a) => !a.running);
    const head = run.length === 1 ? t("agentsRunningOne") : run.length ? t("agentsRunning", { n: run.length }) : t("agentsNone");
    const sum = $("#agents-sum");
    sum.textContent = `${S.agentsOpen ? "▾" : "▸"} ${head}${done.length ? " · " + t("agentsFinished", { n: done.length }) : ""}`;
    sum.setAttribute("aria-expanded", String(S.agentsOpen));
    box.classList.toggle("active", run.length > 0);
    const body = $("#agents-list");
    body.hidden = !S.agentsOpen;
    if (!S.agentsOpen) return;
    body.innerHTML = run.map(agentRow).join("")
      + (done.length ? `<details class="agents-done"${S.agentsFinishedOpen ? " open" : ""}><summary>${esc(t("agentsFinishedList", { n: done.length }))}</summary>${done.map(agentRow).join("")}</details>` : "");
  }
  $("#agents-sum").addEventListener("click", () => { S.agentsOpen = !S.agentsOpen; renderAgents(); });
  $("#agents-list").addEventListener("toggle", (e) => { if (e.target.classList.contains("agents-done")) S.agentsFinishedOpen = e.target.open; }, true);
  setInterval(() => {
    for (const el of document.querySelectorAll("#agents-list [data-start]")) {
      const st = Number(el.dataset.start);
      if (st) el.textContent = t("agentFor", { d: dur(Date.now() - S.agentSkew - st) });
    }
  }, 1000);

  // ---------- Authentication ----------
  async function checkAuth() {
    let j = { authed: false };
    try { j = await (await fetch(`${BASE}api/me`, { cache: "no-store" })).json(); } catch {}
    $("#login").hidden = j.authed;
    $("#app").hidden = !j.authed;
    if (j.authed) start();
    else $("#pw").focus();
  }
  $("#login-form").addEventListener("submit", async (e) => {
    e.preventDefault();
    $("#login-err").textContent = "";
    try {
      const password = btoa(Array.from(new TextEncoder().encode($("#pw").value), (byte) => String.fromCharCode(byte)).join(""));
      const r = await fetch(`${BASE}api/login`, { method: "GET", headers: { "X-Console-Password": password }, cache: "no-store" });
      const j = await r.json().catch(() => ({}));
      if (!j.ok) { $("#login-err").textContent = j.error || t("loginFailed"); return; }
      $("#pw").value = "";
      // Opened a display page before logging in: go back to it.
      const next = new URLSearchParams(location.search).get("next");
      if (next && next.startsWith(`${BASE}pages/`) && !next.includes("..")) { location.href = next; return; }
      checkAuth();
    } catch (err) { $("#login-err").textContent = err.message || t("loginFailed"); }
  });
  $("#logout").addEventListener("click", async () => {
    await fetch(`${BASE}api/logout`, { method: "GET", headers: { "X-Console-Logout": "1" }, cache: "no-store" });
    location.reload();
  });

  const KEY_HASH = /^#s\/([a-z0-9-]+:\d+(?:-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})?)$/;   // Claude/Antigravity PID or Codex PID-UUID.
  let started = false;
  function start() {
    if (started) return;
    started = true;
    setupMarked();
    connect();
    renderPhone();
    const m = location.hash.match(KEY_HASH);
    const saved = !narrow() ? store.get("console.cur") : null;   // keys saved before multi-computer support have no ":"
    const key = m ? m[1] : (saved && saved.includes(":") ? saved : null);
    if (key) select(key, !!m);   // Start with the drawer closed on phones.
    setInterval(renderSessions, 60000); // Refresh relative timestamps without making requests.
  }
  window.addEventListener("hashchange", () => {
    const m = location.hash.match(KEY_HASH);
    if (m && m[1] !== S.cur) select(m[1], true);
  });
  window.addEventListener("DOMContentLoaded", () => { localize(); checkAuth(); });
})();
