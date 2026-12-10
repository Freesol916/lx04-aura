"use strict";
const $ = (id) => document.getElementById(id);
const state = { sources: [], installed: [], source: null, info: null, view: "source", filter: "all", x: .5, y: .5, zoom: 1, job: false, connected: false, selecting: 0, settingsLoaded: false };
let toastTimer;
const labels = { video: "视频", scene: "场景", web: "网页", image: "图片" };
function toast(message) { $("toast").textContent = message; $("toast").hidden = false; clearTimeout(toastTimer); toastTimer = setTimeout(() => $("toast").hidden = true, 5000); }
function duration(seconds) { if (!Number.isFinite(seconds)) return "00:00"; return `${Math.floor(seconds / 60).toString().padStart(2, "0")}:${Math.floor(seconds % 60).toString().padStart(2, "0")}`; }
function bytes(n) { return n ? `${(n / 1024 / 1024).toFixed(1)} MB` : "本地文件"; }
async function api(path, body) {
  const response = await fetch(path, body === undefined ? {} : { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
  const result = await response.json().catch(() => ({ error: `请求失败 ${response.status}` }));
  if (!response.ok) throw new Error(result.error || `请求失败 ${response.status}`);
  return result;
}
function guard(task) { return async (...args) => { try { await task(...args); } catch (error) { toast(error.message); } }; }
async function refreshSources() { state.sources = (await api("/api/sources")).sources; $("source-count").textContent = state.sources.length; renderLibrary(); }
async function refreshInstalled() { state.installed = (await api("/api/library")).items; $("installed-count").textContent = state.installed.length; if (state.view === "device") renderLibrary(); }
function renderLibrary() {
  const grid = $("library-grid"); grid.replaceChildren();
  const term = $("search").value.toLowerCase();
  const list = (state.view === "source" ? state.sources : state.installed).filter(item => item.title.toLowerCase().includes(term)).filter(item => state.view === "device" || state.filter === "all" || (state.filter === "local" ? item.origin === "本地文件" : item.type === state.filter));
  $("filters").hidden = state.view === "device";
  if (!list.length) { const empty = document.createElement("p"); empty.className = "grid-empty"; empty.textContent = state.view === "device" ? "这里会显示已导入的壁纸。\n选好壁纸后，点击「导入音箱并播放」。" : "没有匹配的壁纸。可以重新扫描，或添加本地视频 / 图片。"; grid.append(empty); }
  for (const item of list) {
    const wrapper = document.createElement("div"); wrapper.setAttribute("role", "listitem");
    const card = document.createElement("button"); card.className = "card"; card.title = item.title;
    card.classList.toggle("selected", state.source?.id === item.id || (state.view === "device" && state.source?.id === item.source));
    const art = document.createElement("span"); art.className = "card-art";
    const preview = state.view === "source" ? item.preview : `/export/${item.id}/preview`;
    if (preview) { const img = document.createElement("img"); img.src = preview; img.alt = ""; img.loading = "lazy"; img.addEventListener("error", () => { img.remove(); art.prepend("▧"); }, { once: true }); art.append(img); } else { art.append("▧"); }
    const tag = document.createElement("span"); tag.className = "card-tag"; tag.textContent = state.view === "device" ? "已导入" : item.captured ? "已录制" : labels[item.type] || item.type; art.append(tag);
    const title = document.createElement("span"); title.className = "card-title"; title.textContent = item.title;
    const meta = document.createElement("span"); meta.className = "card-meta"; meta.textContent = state.view === "device" ? bytes(item.size) : item.origin;
    card.append(art, title, meta); wrapper.append(card);
    card.addEventListener("click", guard(async () => {
      if (state.view === "device") { await api("/api/control", { command: "play", id: item.id }); toast("已在音箱播放"); }
      else await selectSource(item);
    }));
    if (state.view === "device") {
      const remove = document.createElement("button"); remove.className = "delete-button"; remove.textContent = "移除";
      remove.addEventListener("click", guard(async () => { if (state.job) throw new Error("请等待当前操作完成"); await api("/api/delete", { id: item.id }); await refreshInstalled(); await refreshDevice(); toast("已从音箱移除"); })); wrapper.append(remove);
    }
    grid.append(wrapper);
  }
}
function setView(view) { state.view = view; $("tab-source").classList.toggle("active", view === "source"); $("tab-device").classList.toggle("active", view === "device"); renderLibrary(); }
function mediaElement() { return state.source?.type === "image" ? $("image") : $("video"); }
async function selectSource(source) {
  if (state.job) throw new Error("请等待当前操作完成后再切换壁纸");
  const sequence = ++state.selecting;
  state.source = source; state.info = null;
  $("video").pause(); $("video").removeAttribute("src"); $("video").load(); $("image").removeAttribute("src");
  $("video").hidden = true; $("image").hidden = true; $("preview-empty").hidden = true;
  $("wallpaper-title").textContent = source.title; $("title-input").value = source.title;
  $("capture-note").hidden = !["scene", "web"].includes(source.type);
  $("capture-note").classList.toggle("recorded", source.captured === true);
  $("capture-note").querySelector("strong").textContent = source.captured ? "场景已录制 · 可重新录制" : "这是一张场景壁纸";
  $("capture").textContent = source.captured ? "重新录制" : "录制场景";
  $("crop-settings").disabled = true; $("preview-play").disabled = true; $("timeline").disabled = true; $("include-audio").checked = false;
  $("preview-time").textContent = "00:00 / 00:00"; $("timeline").value = 0;
  resetCrop(); updateEnabled(); renderLibrary();
  if (!source.available) {
    if (source.preview) { $("image").src = source.preview; $("image").hidden = false; $("image").style.cssText = "width:100%;height:100%;left:0;top:0;object-fit:contain"; }
    $("preview-hint").textContent = "封面预览 · 请先录制场景后取景";
    setInfo(["场景需要先录制", "电脑负责渲染", "音箱只播放短片"]); return;
  }
  const info = await api(`/api/probe/${source.id}`);
  if (sequence !== state.selecting) return;
  state.info = info;
  $("crop-settings").disabled = false; $("include-audio").disabled = !info.audio;
  $("preview-hint").textContent = "拖动调整取景 · 滚轮缩放";
  setInfo([`${info.width} × ${info.height}`, source.type === "image" ? "静态图片" : duration(info.duration), source.captured ? "场景录制片段" : info.audio ? "检测到音轨 · 默认移除" : "无音轨"]);
  $("trim-start").value = 0; $("trim-start").max = Math.max(0, info.duration - .05); $("trim-duration").value = 0;
  if (source.type === "image") { $("image").hidden = false; $("image").src = `/source/${source.id}/media`; }
  else { $("video").hidden = false; $("video").src = `/source/${source.id}/media`; $("preview-play").disabled = false; $("timeline").disabled = false; $("video").play().catch(() => {}); }
  layoutMedia(); updateEnabled();
}
function setInfo(parts) { $("source-info").replaceChildren(...parts.map(value => { const span = document.createElement("span"); span.textContent = value; return span; })); }
function layoutMedia() {
  if (!state.info) return;
  const viewport = $("viewport"), width = viewport.clientWidth, height = viewport.clientHeight;
  const fit = $("fit").value; const { width: iw, height: ih } = state.info;
  let sw = width, sh = height, left = 0, top = 0;
  if (fit !== "stretch") {
    const factor = (fit === "cover" ? Math.max(width / iw, height / ih) * state.zoom : Math.min(width / iw, height / ih));
    sw = iw * factor; sh = ih * factor;
    left = fit === "cover" ? -(sw - width) * state.x : (width - sw) / 2;
    top = fit === "cover" ? -(sh - height) * state.y : (height - sh) / 2;
  }
  const media = mediaElement(); Object.assign(media.style, { width: `${sw}px`, height: `${sh}px`, left: `${left}px`, top: `${top}px`, objectFit: "fill" });
  $("zoom").disabled = fit !== "cover"; $("position-x").disabled = fit !== "cover"; $("position-y").disabled = fit !== "cover";
  $("zoom-value").value = `${state.zoom.toFixed(2)}×`; $("x-value").value = `${Math.round(state.x * 100)}%`; $("y-value").value = `${Math.round(state.y * 100)}%`;
  return { width, height, sw, sh };
}
function resetCrop() { state.x = .5; state.y = .5; state.zoom = 1; $("zoom").value = 1; $("position-x").value = 50; $("position-y").value = 50; layoutMedia(); }
function updateEnabled() { $("import").disabled = !state.source?.available || !state.info || state.job || !state.connected; $("capture").disabled = state.job; $("add-local").disabled = state.job; $("scan").disabled = state.job; }
async function refreshDevice() {
  const device = await api("/api/device"); state.connected = device.connected;
  if (device.player && !state.settingsLoaded) {
    $("playback-mode").value = device.player.mode || "single";
    $("playback-interval").value = String(device.player.interval ?? 60);
    $("clock").checked = device.player.clock === true; $("device-muted").checked = device.player.muted !== false;
    state.settingsLoaded = true;
  }
  $("device-dot").classList.toggle("connected", device.connected);
  $("device-name").textContent = device.connected ? "LX04 已连接" : "LX04 未连接";
  $("device-detail").textContent = device.connected ? `USB · 可用 ${(device.available / 1024 / 1024).toFixed(0)} MB` : "连接 USB 并开启 ADB";
  for (const button of document.querySelectorAll("[data-command],#save-playback")) button.disabled = !device.connected;
  updateEnabled();
}
async function watchJob(job, kind) {
  state.job = true; updateEnabled(); $("job-panel").hidden = false; $("job-close").hidden = true;
  $("job-title").textContent = kind === "capture" ? "录制场景壁纸" : "导入到 LX04";
  $("job-progress").value = 0; $("job-percent").textContent = "0%"; $("job-message").textContent = "准备处理";
  try {
    let result;
    while (true) {
      const status = await api(`/api/jobs/${job}`); $("job-progress").value = status.progress; $("job-percent").textContent = `${Math.round(status.progress)}%`;
      $("job-message").textContent = status.message; $("footer-status").textContent = status.message.slice(0, 70);
      if (status.status === "error") throw new Error(status.message);
      if (status.status === "done") { result = status.result; break; }
      await new Promise(resolve => setTimeout(resolve, 700));
    }
    state.job = false;
    if (kind === "capture") { await refreshSources(); await selectSource(state.sources.find(item => item.id === result.id)); toast("场景已录好，现在可以调整裁切"); }
    else { await refreshInstalled(); await refreshDevice(); toast("已传入音箱，正在播放"); }
    $("footer-status").textContent = kind === "capture" ? "录制完成，可以调整取景" : "导入完成 · 音箱正在本地播放";
    $("job-title").textContent = "已完成";
  } catch (error) { $("job-title").textContent = "处理未完成"; $("job-message").textContent = error.message; $("footer-status").textContent = "操作未完成，请查看详情"; }
  finally { state.job = false; $("job-close").hidden = false; updateEnabled(); }
}
$("scan").onclick = guard(async () => { $("scan").disabled = true; try { await api("/api/scan", {}); await refreshSources(); toast("壁纸库已更新"); } finally { updateEnabled(); } });
$("tab-source").onclick = () => setView("source"); $("tab-device").onclick = guard(async () => { await refreshInstalled(); setView("device"); });
$("search").oninput = renderLibrary;
for (const button of document.querySelectorAll("[data-type]")) button.onclick = () => { state.filter = button.dataset.type; document.querySelectorAll("[data-type]").forEach(b => b.classList.toggle("active", b === button)); renderLibrary(); };
$("add-local").onclick = guard(async () => { $("add-local").disabled = true; try { const source = await api("/api/pick", {}); if (!source.cancelled) { await refreshSources(); setView("source"); state.filter = "all"; document.querySelectorAll("[data-type]").forEach(b => b.classList.toggle("active", b.dataset.type === "all")); $("search").value = ""; await selectSource(source); renderLibrary(); } } finally { updateEnabled(); } });
$("fit").onchange = layoutMedia; $("reset").onclick = resetCrop;
$("zoom").oninput = () => { state.zoom = +$("zoom").value; layoutMedia(); };
$("position-x").oninput = () => { state.x = +$("position-x").value / 100; layoutMedia(); };
$("position-y").oninput = () => { state.y = +$("position-y").value / 100; layoutMedia(); };
$("fps").onchange = () => { $("output-fps").textContent = `/ ${$("fps").value} FPS`; };
$("guides").onclick = () => { $("guide-lines").hidden = !$("guide-lines").hidden; $("guides").setAttribute("aria-pressed", String(!$("guide-lines").hidden)); };
let drag;
$("viewport").addEventListener("pointerdown", event => { if (!state.info || $("fit").value !== "cover") return; drag = { px: event.clientX, py: event.clientY, x: state.x, y: state.y }; $("viewport").setPointerCapture(event.pointerId); $("viewport").classList.add("dragging"); });
$("viewport").addEventListener("pointermove", event => { if (!drag) return; const bounds = layoutMedia(); const clamp = n => Math.max(0, Math.min(1, n)); if (bounds.sw > bounds.width + .01) state.x = clamp(drag.x - (event.clientX - drag.px) / (bounds.sw - bounds.width)); if (bounds.sh > bounds.height + .01) state.y = clamp(drag.y - (event.clientY - drag.py) / (bounds.sh - bounds.height)); $("position-x").value = state.x * 100; $("position-y").value = state.y * 100; layoutMedia(); });
function endDrag() { drag = null; $("viewport").classList.remove("dragging"); }
$("viewport").addEventListener("pointerup", endDrag); $("viewport").addEventListener("pointercancel", endDrag);
$("viewport").addEventListener("wheel", event => { if (!state.info || $("fit").value !== "cover") return; event.preventDefault(); state.zoom = Math.max(1, Math.min(4, state.zoom - event.deltaY * .001)); $("zoom").value = state.zoom; layoutMedia(); }, { passive: false });
new ResizeObserver(layoutMedia).observe($("viewport"));
$("preview-play").onclick = () => { const video = $("video"); if (video.paused) video.play().catch(() => toast("浏览器暂不支持此视频预览，仍可在电脑转码")); else video.pause(); };
$("video").addEventListener("play", () => $("preview-play").textContent = "Ⅱ"); $("video").addEventListener("pause", () => $("preview-play").textContent = "▶");
$("video").addEventListener("timeupdate", () => { const video = $("video"); $("preview-time").textContent = `${duration(video.currentTime)} / ${duration(video.duration)}`; if (Number.isFinite(video.duration)) { $("timeline").max = video.duration; $("timeline").value = video.currentTime; } });
$("video").addEventListener("error", () => { if ($("video").getAttribute("src")) toast("浏览器无法预览此编码，导入时仍会转成音箱支持的格式"); });
$("timeline").oninput = () => { $("video").currentTime = +$("timeline").value; };
$("capture").onclick = guard(async () => { const result = await api("/api/capture", { source: state.source.id, seconds: +$("capture-seconds").value }); await watchJob(result.job, "capture"); });
$("import").onclick = guard(async () => {
  const result = await api("/api/import", { source: state.source.id, title: $("title-input").value.trim(), fit: $("fit").value, zoom: state.zoom, x: state.x, y: state.y, fps: +$("fps").value, quality: $("quality").value, start: +$("trim-start").value, duration: +$("trim-duration").value, audio: $("include-audio").checked });
  await watchJob(result.job, "import");
});
for (const button of document.querySelectorAll("[data-command]")) button.onclick = guard(async () => { await api("/api/control", { command: button.dataset.command }); toast(button.dataset.command === "home" ? "音箱已返回小爱" : "播放控制已发送"); });
$("save-playback").onclick = guard(async () => { await api("/api/control", { command: "settings", mode: $("playback-mode").value, interval: +$("playback-interval").value, clock: $("clock").checked, muted: $("device-muted").checked }); toast("播放设置已应用"); });
$("job-close").onclick = () => $("job-panel").hidden = true;
window.addEventListener("beforeunload", event => { if (state.job) { event.preventDefault(); event.returnValue = ""; } });
guard(async () => { await Promise.all([refreshSources(), refreshInstalled(), refreshDevice()]); $("footer-status").textContent = `已读取 ${state.sources.length} 张壁纸`; })();
setInterval(() => { if (!state.job) refreshDevice().catch(() => { state.connected = false; updateEnabled(); $("device-name").textContent = "管理服务已停止"; $("device-dot").classList.remove("connected"); }); }, 15000);
