package routes;

/**
 * 手机扫码遥控页：由宿主直接提供，不依赖 Web 静态站在哪个端口。
 *
 * <p>为什么放宿主而不是只靠前端 SPA：TV 本机模式没有 Web 站点进程，PC 的
 * Tauri 页面也不在宿主的 HTTP 端口上；手机扫码必须能直接打开宿主地址。
 * 页面只用相对路径请求 `../api/ktv/*`，在 fnOS 网关前缀下也能正常工作。
 *
 * <p>2026-12-30 增强：本地曲库 + 在线音乐（QQ/网易云/酷狗）+ B站视频混合搜索、
 * 热门榜单、音量、进度拖动、队列移动/置顶/删除、断线重连提示。
 */
public final class KtvRemotePage {

    private KtvRemotePage() {
    }

    public static String html() {
        return """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>Meow KTV 遥控</title>
<style>
:root{color-scheme:dark;--bg:#121318;--card:#1d1f27;--line:#30323d;--text:#f2f3f7;--muted:#9aa0b4;--accent:#ff8a3d;--danger:#ff5f6d;--ok:#49d29b}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:var(--bg);color:var(--text);font:15px/1.45 system-ui,-apple-system,"PingFang SC",sans-serif;padding:14px 14px calc(24px + env(safe-area-inset-bottom))}
h1{font-size:18px;margin:0}.muted{color:var(--muted)}.row{display:flex;align-items:center;gap:10px}.grow{flex:1;min-width:0}.row input{flex:1;min-width:0}.row button{flex:0 0 auto;white-space:nowrap}
.card{background:var(--card);border:1px solid var(--line);border-radius:16px;padding:14px;margin-top:12px}
button{font:inherit;color:var(--text);background:#2a2d38;border:1px solid var(--line);border-radius:12px;padding:10px 12px;min-height:42px;cursor:pointer}
button:active{transform:scale(.97)}button.accent{background:var(--accent);color:#1b1005;border-color:transparent;font-weight:700}
button.ghost{background:transparent}button.small{padding:6px 9px;min-height:34px;font-size:13px;border-radius:10px}
button:disabled{opacity:.45;cursor:not-allowed}
input{font:inherit;color:var(--text);background:#111218;border:1px solid var(--line);border-radius:12px;padding:11px 12px;min-height:42px;width:100%;outline:none}
input:focus{border-color:var(--accent)}
input[type=range]{padding:0;min-height:26px;accent-color:var(--accent)}
.controls{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;margin-top:12px}
.title{font-size:17px;font-weight:700;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.bar{height:5px;background:#2b2e3a;border-radius:999px;overflow:hidden;margin-top:10px}.bar>i{display:block;height:100%;width:0;background:var(--accent)}
.song{display:flex;align-items:center;gap:10px;padding:9px 0;border-bottom:1px solid rgba(255,255,255,.06)}.song:last-child{border-bottom:0}
.song .t{font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.song .s{font-size:12px;color:var(--muted);overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.chip{font-size:11px;border:1px solid var(--line);border-radius:999px;padding:2px 7px;color:var(--muted);white-space:nowrap}
.chip.on{border-color:var(--accent);color:var(--accent)}
.chip.ok{border-color:var(--ok);color:var(--ok)}
#toast{position:fixed;left:50%;bottom:20px;transform:translateX(-50%);background:#000c;color:#fff;padding:9px 14px;border-radius:999px;opacity:0;transition:.2s;pointer-events:none;max-width:88vw;text-align:center;z-index:9}
#toast.on{opacity:1}#pair{display:none}
.tabs{display:flex;gap:8px;margin-top:12px;overflow-x:auto;padding-bottom:2px}.tabs button{flex:0 0 auto}.tabs button.on{background:var(--accent);color:#1b1005;border-color:transparent;font-weight:700}
.queue-actions{display:flex;gap:6px;flex-shrink:0;flex-wrap:wrap;justify-content:flex-end}
.sec-title{font-size:12px;color:var(--muted);margin:12px 0 2px;letter-spacing:.04em}
.thumb{width:64px;height:40px;border-radius:8px;object-fit:cover;background:#262a34;flex:0 0 auto}
.vol-row{display:flex;align-items:center;gap:8px;margin-top:10px}.vol-row>span:first-child{white-space:nowrap;flex:0 0 auto}
.info-row{display:flex;gap:8px;align-items:center;margin-top:10px;flex-wrap:wrap}.info-row button,.queue-actions button{white-space:nowrap}
.dm-row{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-top:10px}
.dm-dot{width:30px;height:30px;min-height:30px;padding:0;border-radius:50%;border:2px solid transparent;background:var(--c,#fff);box-shadow:0 0 0 1px rgba(255,255,255,.22);flex:0 0 auto}
.dm-dot.on{border-color:#fff;transform:scale(1.1)}
.dm-pill{min-height:34px;padding:5px 11px;border-radius:999px;font-size:13px;background:#2a2d38;border:1px solid var(--line);color:var(--text)}
.dm-pill.on{background:var(--accent);color:#1b1005;border-color:transparent;font-weight:700}
.dm-hint{font-size:11px;color:var(--muted);margin-top:6px;line-height:1.45}
.err{color:var(--danger);font-size:12px}
</style>
</head>
<body>
<div class='row'><div class='grow'><h1 id='roomName'>Meow KTV</h1><div class='muted' id='roomSub'>正在连接房间…</div></div><span class='chip' id='roleChip'>手机遥控</span></div>

<div id='pair' class='card'>
  <div style='font-weight:700'>加入 KTV 房间</div>
  <div class='muted' style='font-size:13px;margin:6px 0 10px'>二维码令牌无效或缺失，可输入电视上显示的 6 位房间码：</div>
  <div class='row'><input id='code' inputmode='numeric' maxlength='6' placeholder='6 位房间码'><button class='accent' onclick='doPair()'>加入</button></div>
  <div class='row' style='margin-top:10px'><input id='name' maxlength='16' placeholder='你的昵称（可选）'></div>
  <div id='pairErr' class='muted' style='color:var(--danger);margin-top:8px'></div>
</div>

<div id='main' style='display:none'>
  <div class='card'>
    <div class='row'><div class='grow'><div class='muted' style='font-size:12px'>当前播放</div><div class='title' id='curTitle'>暂无歌曲</div><div class='muted' style='font-size:13px' id='curArtist'>在下面搜索点歌</div></div><span class='chip' id='curKind' style='display:none'></span><span class='chip' id='vocalChip'>原唱</span></div>
    <div class='bar'><i id='prog'></i></div>
    <div class='row muted' style='font-size:12px;margin-top:6px'><span id='pos'>0:00</span><span class='grow'></span><span id='dur'>0:00</span></div>
    <input id='seekBar' type='range' min='0' max='1000' value='0' aria-label='拖动进度' oninput='onSeekInput()' onchange='seekFromRatio(this.value)'>
    <div class='controls'>
      <button onclick='togglePlay()' id='btnPlay'>暂停</button>
      <button onclick='cmd("skip")'>切歌</button>
      <button onclick='cmd("replay")'>重唱</button>
      <button onclick='toggleVocal()' id='btnVocal'>伴奏/原唱</button>
    </div>
    <div class='info-row'>
      <button class='small' onclick='seekBy(-10000)'>-10 秒</button>
      <button class='small' onclick='seekBy(10000)'>+10 秒</button>
      <button class='small' onclick='cmd("top",{entryId:curEntryId})'>当前置顶</button>
      <span class='grow'></span><span class='muted' style='font-size:12px' id='roomCode'></span>
    </div>
    <div class='vol-row'><span class='muted' style='font-size:12px'>音量</span><input id='volBar' type='range' min='0' max='100' value='100' oninput='onVolInput()' onchange='commitVol(this.value)'><span class='muted' style='font-size:12px;min-width:34px;text-align:right' id='volText'>100%</span></div>
  </div>

  <div class='card'>
    <div class='row'><b class='grow'>发弹幕</b><span class='muted' style='font-size:12px'>实时显示在电视上</span></div>
    <div class='row' style='margin-top:10px'>
      <input id='dmText' maxlength='40' placeholder='说点什么…（最多 40 字）' onkeydown="if(event.key==='Enter')sendDanmaku()">
      <button class='accent' onclick='sendDanmaku()'>发送</button>
    </div>
    <div class='dm-row' id='dmColors' aria-label='弹幕颜色'>
      <button class='dm-dot on' data-color='#ffffff' style='--c:#ffffff' onclick='pickDmColor(this)' title='白色' aria-label='白色'></button>
      <button class='dm-dot' data-color='#ffd54a' style='--c:#ffd54a' onclick='pickDmColor(this)' title='金色' aria-label='金色'></button>
      <button class='dm-dot' data-color='#ff8a3d' style='--c:#ff8a3d' onclick='pickDmColor(this)' title='橙色' aria-label='橙色'></button>
      <button class='dm-dot' data-color='#ff6fb5' style='--c:#ff6fb5' onclick='pickDmColor(this)' title='粉色' aria-label='粉色'></button>
      <button class='dm-dot' data-color='#4ce0ff' style='--c:#4ce0ff' onclick='pickDmColor(this)' title='青色' aria-label='青色'></button>
      <button class='dm-dot' data-color='#7ee787' style='--c:#7ee787' onclick='pickDmColor(this)' title='绿色' aria-label='绿色'></button>
    </div>
    <div class='dm-row' id='dmStyles' aria-label='弹幕样式'>
      <button class='dm-pill on' data-style='scroll' onclick='pickDmStyle(this)'>滚动</button>
      <button class='dm-pill' data-style='top' onclick='pickDmStyle(this)'>顶部</button>
      <button class='dm-pill' data-style='bottom' onclick='pickDmStyle(this)'>底部</button>
      <button class='dm-pill' id='dmSizeBtn' onclick='toggleDmSize()'>大号</button>
    </div>
    <div class='dm-hint'>滚动弹幕从右向左飘过；顶部/底部弹幕停留约 4 秒；每条最多 40 字。</div>
  </div>

  <div class='card'>
    <div class='row'><b class='grow'>已点队列</b><span class='muted' id='qCount' style='font-size:12px'></span></div>
    <div id='queue'></div>
  </div>

  <div class='card'>
    <div class='row'><input id='searchInput' placeholder='搜歌名/歌手：本地 + 在线音乐 + KTV视频' onkeydown='if(event.key==="Enter")doSearch()'><button class='accent' onclick='doSearch()'>搜索</button></div>
    <div class='tabs' id='chartTabs'></div>
    <div class='row' style='margin-top:8px'><span id='searchStatus' class='muted' style='font-size:12px;flex:1'></span><button class='small ghost' onclick='clearSearch()'>清空</button></div>
    <div id='results'></div>
    <div class='muted' style='font-size:11px;line-height:1.5;margin-top:8px'>在线音乐需电视端已导入支持对应平台的洛雪源；KTV 视频来自 B 站公开检索（需 TV Node 运行时）。</div>
  </div>
</div>

<div id='toast'></div>
<script>
const qs = new URLSearchParams(location.search)
const ROOM = qs.get('room') || ''
const PAIR = qs.get('pair') || ''
const API = new URL('../api/ktv/', location.href).href
const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]))
const fmt = (ms) => { const s = Math.max(0, Math.floor((ms || 0) / 1000)); return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0') }
let token = ROOM ? (sessionStorage.getItem('meow.ktv.tok.' + ROOM) || '') : ''
let room = null, curEntryId = '', joined = false, searchItems = [], searching = false
let chartType = 'hot', chartTabs = [], chartLoaded = false, draggingSeek = false, draggingVol = false
let dmColor = '#ffffff', dmStyle = 'scroll', dmSize = 'normal', dmSending = false
let connFail = 0
function toast(msg) { const el = document.getElementById('toast'); el.textContent = msg || ''; el.classList.add('on'); clearTimeout(toast._t); toast._t = setTimeout(() => el.classList.remove('on'), 2400) }
async function api(path, opts) {
  opts = opts || {}
  const headers = Object.assign({ 'Content-Type': 'application/json' }, opts.headers || {})
  if (token) headers['X-Ktv-Token'] = token
  try {
    const r = await fetch(API + path, Object.assign({}, opts, { headers }))
    return await r.json()
  } catch (e) { return { ok: false, network: true, msg: '网络连接失败' } }
}
function setConn(ok, text) {
  const el = document.getElementById('roomSub')
  el.textContent = text || (ok ? '房间已连接' : '网络波动，正在重连…')
  el.style.color = ok ? '' : 'var(--danger)'
}
async function doPair() {
  const code = (document.getElementById('code').value || '').trim()
  const name = (document.getElementById('name').value || '').trim()
  if (name) localStorage.setItem('meow.ktv.name', name)
  const r = await api('rooms/' + encodeURIComponent(ROOM) + '/pair', { method: 'POST', body: JSON.stringify({ pair: PAIR, code, name }) })
  if (!r.ok) { document.getElementById('pairErr').textContent = r.network ? '网络连接失败，请检查是否与电视同一局域网' : (r.msg || '加入失败'); return }
  token = r.token
  sessionStorage.setItem('meow.ktv.tok.' + ROOM, token)
  document.getElementById('pair').style.display = 'none'
  document.getElementById('main').style.display = ''
  joined = true
  setConn(true, '房间已连接')
  apply(r.room)
  poll()
  if (!chartLoaded) loadCharts('hot')
}
async function cmd(type, payload) {
  if (!joined) return null
  const r = await api('rooms/' + encodeURIComponent(ROOM) + '/command', { method: 'POST', body: JSON.stringify({ cmdId: 'c-' + Date.now() + '-' + Math.random().toString(36).slice(2, 7), type, payload: payload || {} }) })
  if (!r.ok) { toast(r.network ? '网络连接失败，正在重连' : (r.msg || '操作失败')); return r }
  if (r.room) apply(r.room)
  return r
}
function pickDmColor(el) {
  dmColor = el.getAttribute('data-color') || '#ffffff'
  const dots = document.querySelectorAll('#dmColors .dm-dot')
  for (let i = 0; i < dots.length; i++) dots[i].classList.toggle('on', dots[i] === el)
}
function pickDmStyle(el) {
  dmStyle = el.getAttribute('data-style') || 'scroll'
  const pills = document.querySelectorAll('#dmStyles .dm-pill[data-style]')
  for (let i = 0; i < pills.length; i++) pills[i].classList.toggle('on', pills[i] === el)
}
function toggleDmSize() {
  dmSize = dmSize === 'large' ? 'normal' : 'large'
  const btn = document.getElementById('dmSizeBtn')
  if (btn) btn.classList.toggle('on', dmSize === 'large')
}
async function sendDanmaku() {
  if (dmSending) return
  const inp = document.getElementById('dmText')
  const text = String((inp && inp.value) || '').trim()
  if (!text) { toast('先输入弹幕内容'); return }
  if (text.length > 40) { toast('弹幕最多 40 个字'); return }
  dmSending = true
  const r = await cmd('danmaku', { text: text, color: dmColor, style: dmStyle, size: dmSize })
  dmSending = false
  if (r && r.ok) {
    inp.value = ''
    toast('弹幕已发送')
  }
}
function apply(r) {
  if (!r) return
  const changed = !room || room.revision !== r.revision
  room = r
  document.getElementById('roomName').textContent = r.name || 'Meow KTV'
  if (connFail === 0) setConn(true, '房间已连接')
  document.getElementById('roomCode').textContent = '房间码 ' + (r.code || '')
  const cur = r.current
  curEntryId = cur ? cur.id : ''
  document.getElementById('curTitle').textContent = cur ? cur.title : '暂无歌曲'
  document.getElementById('curArtist').textContent = cur ? ((Array.isArray(cur.artists) ? cur.artists.join(' / ') : '') + (cur.singer ? ' · ' + cur.singer + ' 点' : '')) : '在下面搜索点歌'
  const p = r.playback || {}
  const isOnline = !!(cur && cur.online)
  const hasAccomp = !!(cur && cur.ktv && cur.ktv.accompanimentId)
  const vocal = document.getElementById('vocalChip')
  const vocalBtn = document.getElementById('btnVocal')
  const curKind = document.getElementById('curKind')
  if (curKind) {
    if (cur && cur.online) { curKind.style.display = ''; curKind.textContent = cur.online.mediaKind === 'mv' ? '视频' : '在线'; }
    else if (cur && cur.mediaKind === 'mv') { curKind.style.display = ''; curKind.textContent = 'MV'; }
    else curKind.style.display = 'none'
  }
  if (isOnline && !hasAccomp) {
    vocal.textContent = '在线混音'
    vocalBtn.disabled = true
    vocalBtn.textContent = '无独立伴奏'
  } else {
    vocalBtn.disabled = false
    vocal.textContent = p.vocalMode === 'accompaniment' ? '伴奏' : '原唱'
    vocalBtn.textContent = '伴奏/原唱'
  }
  document.getElementById('btnPlay').textContent = p.state === 'playing' ? '暂停' : '播放'
  const q = Array.isArray(r.queue) ? r.queue : []
  document.getElementById('qCount').textContent = q.length + ' 首'
  document.getElementById('queue').innerHTML = q.length ? q.map((e, i) => {
    const sub = esc((e.artists || []).join(' / ')) + (e.singer ? ' · ' + esc(e.singer) : '') + (e.online ? ' · 在线' : '')
    return '<div class="song"><div class="grow"><div class="t">' + (i + 1) + '. ' + esc(e.title) + '</div><div class="s">' + sub + '</div></div><div class="queue-actions"><button class="small" onclick="cmd(\\'move\\',{entryId:\\'' + esc(e.id) + '\\',delta:-1})">↑</button><button class="small" onclick="cmd(\\'move\\',{entryId:\\'' + esc(e.id) + '\\',delta:1})">↓</button><button class="small" onclick="cmd(\\'top\\',{entryId:\\'' + esc(e.id) + '\\'})">置顶</button><button class="small" onclick="cmd(\\'remove\\',{entryId:\\'' + esc(e.id) + '\\'})">删</button></div></div>'
  }).join('') : '<div class="muted" style="padding:10px 0;font-size:13px">还没有已点歌曲</div>'
  if (!draggingVol) {
    const v = Math.round((p.volume == null ? 1 : p.volume) * 100)
    document.getElementById('volBar').value = String(v)
    document.getElementById('volText').textContent = v + '%'
  }
  paintProgress()
}
function currentPos() {
  if (!room) return 0
  const p = room.playback || {}
  let pos = p.positionMs || 0
  if (p.state === 'playing' && p.anchorAt) {
    const nowS = room.serverNow || Date.now()
    const diff = Date.now() - nowS
    pos = (p.positionMs || 0) + Math.max(0, nowS - p.anchorAt + diff)
  }
  const dur = p.durationMs || 0
  if (dur && pos > dur) pos = dur
  return pos
}
function paintProgress() {
  if (!room) return
  const p = room.playback || {}
  const pos = currentPos()
  const dur = p.durationMs || 0
  document.getElementById('pos').textContent = fmt(pos)
  document.getElementById('dur').textContent = fmt(dur)
  document.getElementById('prog').style.width = (dur > 0 ? Math.min(100, pos / dur * 100) : 0) + '%'
  if (!draggingSeek) {
    const sl = document.getElementById('seekBar')
    sl.value = String(dur > 0 ? Math.round(Math.min(1, pos / dur) * 1000) : 0)
  }
}
function onSeekInput() { draggingSeek = true }
function seekFromRatio(v) {
  draggingSeek = false
  const p = room && room.playback ? room.playback : {}
  const dur = p.durationMs || 0
  if (!dur) return
  cmd('seek', { positionMs: Math.round(Number(v) / 1000 * dur) })
}
function onVolInput() {
  draggingVol = true
  document.getElementById('volText').textContent = document.getElementById('volBar').value + '%'
}
function commitVol(v) {
  draggingVol = false
  cmd('volume', { volume: Math.max(0, Math.min(1, Number(v) / 100)) })
}
function togglePlay() { if (!room) return; const st = room.playback && room.playback.state; cmd(st === 'playing' ? 'pause' : 'play') }
function toggleVocal() {
  const cur = room && room.current
  if (cur && cur.online && !(cur.ktv && cur.ktv.accompanimentId)) { toast('在线歌曲未提供独立伴奏音轨'); return }
  const mode = room.playback && room.playback.vocalMode === 'accompaniment' ? 'original' : 'accompaniment'
  cmd('vocal', { mode })
}
function seekBy(delta) { cmd('seek', { positionMs: Math.max(0, currentPos() + delta) }) }
function toItem(t, kind) {
  const local = kind === 'local'
  return {
    kind,
    title: t.title || '未知歌曲',
    artists: t.artists || [],
    sub: local ? ((t.sourceName || '本地') + (t.mediaKind === 'mv' ? ' · MV' : '')) : ((t.album || t.sourceLabel || t.platform || '') + (t.durationMs ? ' · ' + fmt(t.durationMs) : '')),
    badge: local ? (t.mediaKind === 'mv' ? 'MV' : (t.ktv && t.ktv.accompanimentId ? '分轨' : '本地')) : (kind === 'video' ? 'B站视频' : (t.sourceLabel || '在线')),
    cover: t.coverUrl || '',
    trackId: local ? t.id : '',
    online: local ? null : { platform: t.platform, remoteId: t.remoteId, title: t.title, artists: t.artists || [], album: t.album || '', coverUrl: t.coverUrl || '', previewUrl: t.previewUrl || '', mediaKind: t.mediaKind || (t.platform === 'bili' ? 'mv' : 'audio'), sourceLabel: t.sourceLabel || '', extra: t.extra || {} }
  }
}
function renderResults() {
  const groups = [['local', '本地曲库'], ['online', '在线点歌'], ['video', 'KTV 视频 / MV']]
  let html = ''
  for (const [kind, label] of groups) {
    const rows = []
    searchItems.forEach((it, i) => { if (it.kind === kind) rows.push(rowHtml(it, i)) })
    if (rows.length) html += '<div class="sec-title">' + label + ' · ' + rows.length + '</div>' + rows.join('')
  }
  document.getElementById('results').innerHTML = html || '<div class="muted" style="padding:10px 0;font-size:13px">没有结果</div>'
}
function rowHtml(it, i) {
  const thumb = it.cover ? '<img class="thumb" loading="lazy" src="' + esc(it.cover) + '" alt="">' : ''
  return '<div class="song">' + thumb + '<div class="grow"><div class="t">' + esc(it.title) + ' <span class="chip">' + esc(it.badge) + '</span></div><div class="s">' + esc((it.artists || []).join(' / ') || '未知歌手') + (it.sub ? ' · ' + esc(it.sub) : '') + '</div></div><button class="small accent" onclick="enqueue(' + i + ')">点歌</button></div>'
}
async function doSearch() {
  const kw = (document.getElementById('searchInput').value || '').trim()
  if (!kw || searching) return
  searching = true
  document.getElementById('searchStatus').textContent = '搜索中（本地 + 在线 + 视频）…'
  const r = await api('songs?q=' + encodeURIComponent(kw) + '&pageSize=30')
  searching = false
  if (!r.ok) { document.getElementById('searchStatus').textContent = r.network ? '网络连接失败，请重试' : (r.msg || '搜索失败'); return }
  searchItems = []
  const localItems = r.localItems || r.items || []
  localItems.forEach((t) => searchItems.push(toItem(t, 'local')))
  ;(r.online || []).forEach((t) => searchItems.push(toItem(t, 'online')))
  ;(r.videos || []).forEach((t) => searchItems.push(toItem(t, 'video')))
  const c = r.counts || {}
  document.getElementById('searchStatus').textContent = '本地 ' + (c.local == null ? localItems.length : c.local) + ' · 在线 ' + (c.online == null ? (r.online || []).length : c.online) + ' · 视频 ' + (c.videos == null ? (r.videos || []).length : c.videos) + '（点歌加入队列）'
  renderResults()
}
function clearSearch() {
  document.getElementById('searchInput').value = ''
  document.getElementById('searchStatus').textContent = ''
  searchItems = []
  document.getElementById('results').innerHTML = ''
  if (!chartLoaded) loadCharts(chartType)
}
async function loadCharts(type) {
  chartType = type || 'hot'
  document.getElementById('searchStatus').textContent = '加载热门榜单…'
  const r = await api('charts?type=' + encodeURIComponent(chartType))
  if (!r.ok) {
    document.getElementById('searchStatus').textContent = r.network ? '网络连接失败，无法加载榜单' : (r.msg || '榜单加载失败')
    return
  }
  chartLoaded = true
  chartTabs = r.charts || chartTabs
  renderChartTabs()
  searchItems = (r.items || []).map((t) => toItem(t, 'online'))
  document.getElementById('searchStatus').textContent = (r.name || '热门榜单') + ' · ' + searchItems.length + ' 首（点歌加入队列）'
  renderResults()
}
function renderChartTabs() {
  const el = document.getElementById('chartTabs')
  if (!el || !chartTabs.length) return
  el.innerHTML = chartTabs.map((c) => '<button class="small' + (c.id === chartType ? ' on' : '') + '" onclick="loadCharts(\\'' + esc(c.id) + '\\')">' + esc(c.name) + '</button>').join('')
}
async function enqueue(i) {
  const it = searchItems[i]
  if (!it) return
  const payload = it.kind === 'local' ? { trackId: it.trackId } : { online: it.online }
  const r = await cmd('enqueue', payload)
  if (r && r.ok) toast('已点：' + it.title)
}
let polling = false
async function poll() {
  if (polling) return
  polling = true
  try {
    if (!token) {
      if (PAIR) await doPair()
      else {
        document.getElementById('pair').style.display = ''
        document.getElementById('main').style.display = 'none'
        document.getElementById('pairErr').textContent = '请扫码或输入房间码'
      }
      return
    }
    const r = await api('rooms/' + encodeURIComponent(ROOM) + '?token=' + encodeURIComponent(token))
    if (!r.ok) {
      if (r.network) { connFail += 1; if (connFail >= 2) setConn(false); return }
      if (r.code === 'unauthorized' || r.code === 'room_not_found') {
        token = ''; sessionStorage.removeItem('meow.ktv.tok.' + ROOM); joined = false
        document.getElementById('main').style.display = 'none'; document.getElementById('pair').style.display = ''
        document.getElementById('pairErr').textContent = r.msg || '房间已关闭或令牌失效'
      }
      return
    }
    connFail = 0
    if (!joined) {
      joined = true
      document.getElementById('pair').style.display = 'none'
      document.getElementById('main').style.display = ''
      if (!chartLoaded) loadCharts('hot')
    }
    apply(r.room)
  } finally { polling = false }
}
renderChartTabs()
setInterval(() => { if (joined) poll(); paintProgress() }, 800)
poll()
</script>
</body>
</html>
""";
    }
}