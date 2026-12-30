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
:root{color-scheme:dark;--bg:#070b13;--card:rgba(18,26,43,.86);--card2:rgba(255,255,255,.055);--line:rgba(255,255,255,.09);--text:#f4f7fb;--muted:#8b95ab;--accent:#03dac5;--accent2:#ff6fb5;--amber:#ffd166;--danger:#ff6b76;--ok:#46d7a0;--navh:76px}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{min-height:100%}
body{margin:0;background:radial-gradient(circle at 12% 0%,rgba(3,218,197,.16),transparent 34%),radial-gradient(circle at 94% 4%,rgba(255,111,181,.15),transparent 30%),var(--bg);color:var(--text);font:15px/1.5 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;padding:12px 14px calc(var(--navh) + 18px + env(safe-area-inset-bottom))}
h1{font-size:18px;margin:0;letter-spacing:.01em}.muted{color:var(--muted)}.row{display:flex;align-items:center;gap:10px}.grow{flex:1;min-width:0}.row input{flex:1;min-width:0}.row button{flex:0 0 auto;white-space:nowrap}
.topbar{display:flex;align-items:center;gap:10px;padding:4px 2px 12px}.brand{display:flex;align-items:center;gap:10px;flex:1;min-width:0}
.brand-logo{width:38px;height:38px;border-radius:50%;display:grid;place-items:center;flex:0 0 auto;background:linear-gradient(145deg,#5cf5e6,#03dac5 60%,#0b7f78);color:#041214;font-weight:900;font-size:19px;box-shadow:0 8px 24px -10px rgba(3,218,197,.8)}
.room-sub{font-size:12px;margin-top:2px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.card{background:linear-gradient(165deg,rgba(20,31,52,.9),rgba(13,19,33,.88));border:1px solid var(--line);border-radius:20px;padding:14px;margin-top:12px;box-shadow:0 18px 40px -28px #000}
.card-title{font-size:14px;font-weight:800;letter-spacing:.02em}
button{font:inherit;color:var(--text);background:rgba(255,255,255,.075);border:1px solid rgba(255,255,255,.11);border-radius:13px;padding:10px 12px;min-height:44px;cursor:pointer;transition:transform .12s ease,background .14s ease,border-color .14s ease}
button:active{transform:scale(.97)}button.accent{background:linear-gradient(135deg,#63f7e9,#03dac5);color:#031214;border-color:transparent;font-weight:800;box-shadow:0 10px 22px -14px rgba(3,218,197,.9)}
button.ghost{background:transparent}button.small{padding:7px 10px;min-height:34px;font-size:12px;border-radius:10px}
button:disabled{opacity:.42;cursor:not-allowed}
input{font:inherit;color:var(--text);background:rgba(4,8,16,.55);border:1px solid var(--line);border-radius:13px;padding:11px 13px;min-height:44px;width:100%;outline:none}
input:focus{border-color:var(--accent);box-shadow:0 0 0 3px rgba(3,218,197,.14)}
input::placeholder{color:#6e7890}
input[type=range]{padding:0;min-height:28px;background:transparent;border:0;accent-color:var(--accent);box-shadow:none}
.chip{font-size:11px;border:1px solid var(--line);border-radius:999px;padding:4px 9px;color:var(--muted);white-space:nowrap;background:rgba(255,255,255,.04)}
.chip.on{border-color:rgba(3,218,197,.5);color:var(--accent);background:rgba(3,218,197,.1)}
.chip.ok{border-color:rgba(70,215,160,.4);color:var(--ok)}
#pair{display:none}.pair-card{padding:22px 18px;margin-top:36px}.pair-title{font-size:20px;font-weight:900}.pair-sub{font-size:13px;color:var(--muted);margin:8px 0 16px;line-height:1.6}
#pair .row input{flex:1;min-width:0}
#pair .row button{flex:0 0 auto}
.pane{display:none}.pane.on{display:block;animation:paneIn .18s ease}
@keyframes paneIn{from{opacity:0;transform:translateY(4px)}to{opacity:1;transform:none}}
.hero{position:relative;overflow:hidden;padding:16px}
.hero::before{content:'';position:absolute;width:210px;height:210px;right:-80px;top:-100px;border-radius:50%;background:radial-gradient(circle,rgba(255,111,181,.28),transparent 68%);pointer-events:none}
.hero-top{display:flex;align-items:center;gap:12px;position:relative}
.hero-cover{width:60px;height:60px;flex:0 0 auto;border-radius:16px;display:grid;place-items:center;background:linear-gradient(145deg,#113b46,#142037 60%,#2a1731);border:1px solid rgba(255,255,255,.14);box-shadow:0 12px 30px -16px #000;font-size:24px;color:var(--accent)}
.hero-kicker{font-size:10px;letter-spacing:.22em;color:var(--accent);font-weight:800}
.title{font-size:19px;font-weight:850;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin-top:2px}
.hero-sub{font-size:12px;color:var(--muted);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin-top:3px}
.bar{height:6px;background:rgba(255,255,255,.13);border-radius:999px;overflow:hidden;margin-top:14px}.bar>i{display:block;height:100%;width:0;background:linear-gradient(90deg,#03dac5,#8ffff2);border-radius:inherit;box-shadow:0 0 12px rgba(3,218,197,.5)}
.time-row{display:flex;justify-content:space-between;font-size:11px;color:var(--muted);margin:5px 1px 0;font-variant-numeric:tabular-nums}
.controls{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;margin-top:12px}
.controls button{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;min-height:58px;padding:8px 4px;font-size:12px;font-weight:650}
.controls button.primary{background:linear-gradient(135deg,#63f7e9,#03dac5);color:#031214;border-color:transparent;box-shadow:0 10px 24px -14px rgba(3,218,197,.95)}
.ctr-ic{font-size:16px;line-height:1;font-weight:800}
.info-row{display:flex;gap:7px;align-items:center;margin-top:11px;flex-wrap:wrap}.info-row button,.queue-actions button{white-space:nowrap}
.vol-row{display:flex;align-items:center;gap:10px;margin-top:12px;padding-top:10px;border-top:1px solid rgba(255,255,255,.07)}.vol-row>span:first-child{font-size:12px;color:var(--muted);flex:0 0 auto}
.vol-row input{flex:1;min-width:0}.vol-row .vol-val{font-size:12px;color:var(--accent);min-width:38px;text-align:right;font-weight:700}
.section-head{display:flex;align-items:center;gap:8px;margin:2px 2px 10px}
.search-box{display:flex;gap:8px;align-items:center}.search-box input{flex:1;min-width:0;border-radius:999px;padding-left:16px}.search-box button{flex:0 0 auto;border-radius:999px;min-height:44px;padding:10px 16px}
.tabs{display:flex;gap:8px;margin-top:12px;overflow-x:auto;padding:2px 1px 4px;scrollbar-width:none}.tabs::-webkit-scrollbar{display:none}.tabs button{flex:0 0 auto;min-height:36px;padding:7px 13px;border-radius:999px;font-size:12px;background:rgba(255,255,255,.055)}
.tabs button.on{background:linear-gradient(135deg,#03dac5,#6ff8eb);color:#031214;border-color:transparent;font-weight:800;box-shadow:0 8px 20px -14px rgba(3,218,197,.9)}
.status-row{display:flex;align-items:center;gap:8px;margin-top:10px}.status-row #searchStatus{flex:1;font-size:12px;line-height:1.5}
.list-card{margin-top:8px;border:1px solid var(--line);border-radius:18px;background:rgba(13,19,33,.62);overflow:hidden}
.song{display:flex;align-items:center;gap:11px;padding:11px 12px;border-bottom:1px solid rgba(255,255,255,.055)}.song:last-child{border-bottom:0}
.thumb{width:52px;height:52px;border-radius:13px;object-fit:cover;background:linear-gradient(145deg,#1a2a44,#131a2c);flex:0 0 auto}
.thumb-ph{width:52px;height:52px;border-radius:13px;flex:0 0 auto;display:grid;place-items:center;background:linear-gradient(145deg,#16313a,#142037);color:var(--accent);font-weight:900}
.song .t{font-weight:700;font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.song .s{font-size:12px;color:var(--muted);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin-top:3px}
.song .chip{margin-left:4px;padding:1px 6px;font-size:10px;vertical-align:1px}
.sec-title{font-size:11px;font-weight:800;color:var(--accent);margin:14px 3px 6px;letter-spacing:.12em}
.empty{padding:24px 12px;text-align:center;color:var(--muted);font-size:13px}
.dm-preview{border:1px dashed rgba(255,255,255,.14);border-radius:14px;padding:10px 12px;font-size:12px;color:var(--muted);margin-top:10px;display:flex;align-items:center;justify-content:space-between;gap:10px}.dm-preview b{color:#fff;font-weight:700;max-width:70%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.dm-row{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-top:10px}
.dm-dot{width:32px;height:32px;min-height:32px;padding:0;border-radius:50%;border:2px solid transparent;background:var(--c,#fff);box-shadow:0 0 0 1px rgba(255,255,255,.22);flex:0 0 auto}
.dm-dot.on{border-color:#fff;transform:scale(1.12);box-shadow:0 0 0 1px rgba(255,255,255,.35),0 0 16px var(--c,#fff)}
.dm-pill{min-height:36px;padding:6px 13px;border-radius:999px;font-size:12px;background:rgba(255,255,255,.06);border:1px solid var(--line);color:var(--text)}
.dm-pill.on{background:linear-gradient(135deg,#63f7e9,#03dac5);color:#031214;border-color:transparent;font-weight:800}
.dm-hint{font-size:11px;color:var(--muted);margin-top:8px;line-height:1.55}
  .dm-history{margin-top:8px;display:flex;flex-direction:column;gap:6px;max-height:180px;overflow:auto}
  .dm-history-row{display:flex;align-items:baseline;gap:6px;font-size:12px;line-height:1.45;color:var(--text)}
  .dm-history-row i{width:7px;height:7px;border-radius:50%;flex-shrink:0;display:inline-block}
  .dm-history-row b{font-size:11px;color:var(--muted);font-weight:600;flex-shrink:0}
.queue-actions{display:flex;gap:5px;flex-shrink:0;flex-wrap:wrap;justify-content:flex-end}
.queue-actions button{min-height:30px;padding:4px 7px;font-size:11px;border-radius:9px}
.tip{margin-top:10px;font-size:11px;line-height:1.55;color:#6f7a90;padding:0 2px}
.bottom-nav{position:fixed;left:0;right:0;bottom:0;z-index:20;display:flex;justify-content:center;padding:8px 12px calc(8px + env(safe-area-inset-bottom));background:linear-gradient(180deg,rgba(7,11,19,.2),rgba(7,11,19,.96) 35%);}
.bottom-nav-in{width:100%;max-width:440px;display:grid;grid-template-columns:repeat(4,1fr);gap:5px;padding:6px;border:1px solid rgba(255,255,255,.11);border-radius:22px;background:rgba(14,21,36,.9);-webkit-backdrop-filter:blur(18px);backdrop-filter:blur(18px);box-shadow:0 18px 44px -22px #000}
.nav-item{min-height:48px;border:0;background:transparent;color:var(--muted);border-radius:16px;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:2px;padding:4px;font-size:10px;font-weight:650}
.nav-item .ni{font-size:16px;line-height:1}
.nav-item.on{color:#031214;background:linear-gradient(135deg,#63f7e9,#03dac5);font-weight:800;box-shadow:0 8px 18px -12px rgba(3,218,197,.9)}
.pair-wrap{max-width:440px;margin:0 auto}
.card-title-row{display:flex;align-items:center;justify-content:space-between;gap:10px}
#toast{position:fixed;left:50%;bottom:calc(var(--navh) + 18px + env(safe-area-inset-bottom));transform:translateX(-50%);background:rgba(5,9,16,.94);color:#fff;padding:10px 16px;border:1px solid rgba(255,255,255,.15);border-radius:999px;opacity:0;transition:.2s;pointer-events:none;max-width:88vw;text-align:center;z-index:30;font-size:13px;box-shadow:0 14px 34px -18px #000}
#toast.on{opacity:1}
.err{color:var(--danger);font-size:12px}
@media (min-width:520px){body{padding-left:22px;padding-right:22px}.bottom-nav-in{bottom:10px}}
</style>
</head>
<body>
<div class='app-shell'>
<header class='topbar'>
  <div class='brand'><div class='brand-logo'>♪</div><div class='grow'><h1 id='roomName'>Meow KTV</h1><div class='muted room-sub' id='roomSub'>正在连接房间…</div></div></div>
  <button class='chip ok' id='openAppBtn' style='display:none;cursor:pointer;border:0;font:inherit' onclick='openInMeow()'>在 Meow 打开</button>
  <span class='chip ok' id='roleChip'>手机遥控</span>
</header>

<div id='pair' class='card pair-card pair-wrap'>
  <div class='pair-title'>加入 KTV 房间</div>
  <div class='pair-sub'>二维码令牌无效或缺失，可输入电视上显示的 6 位房间码：</div>
  <div class='row'><input id='code' inputmode='numeric' maxlength='6' placeholder='6 位房间码'><button class='accent' onclick='doPair()'>加入</button></div>
  <div class='row' style='margin-top:10px'><input id='name' maxlength='16' placeholder='你的昵称（可选）'></div>
  <div id='pairErr' class='muted' style='color:var(--danger);margin-top:10px'></div>
</div>

<div id='main' style='display:none'>
  <section class='pane on' id='pane-order' data-pane='order'>
    <div class='card'>
      <div class='section-head'><div class='card-title grow'>点歌台</div><span class='chip'>本地 + 在线 + MV</span></div>
      <div class='search-box'><input id='searchInput' placeholder='搜歌名 / 歌手' onkeydown='if(event.key==="Enter")doSearch()'><button class='accent' onclick='doSearch()'>搜索</button></div>
      <div class='tabs' id='chartTabs'></div>
      <div class='status-row'><span id='searchStatus' class='muted'></span><button class='small ghost' onclick='clearSearch()'>清空</button></div>
    </div>
    <div id='results' class='list-card'></div>
    <div class='tip'>在线音乐需电视端已导入支持对应平台的洛雪源；KTV 视频来自 B 站公开检索（需 TV Node 运行时）。</div>
  </section>

  <section class='pane' id='pane-remote' data-pane='remote'>
    <div class='card hero'>
      <div class='hero-top'>
        <div class='hero-cover'>♪</div>
        <div class='grow'><div class='hero-kicker'>NOW SINGING</div><div class='title' id='curTitle'>暂无歌曲</div><div class='hero-sub' id='curArtist'>在下面搜索点歌</div></div>
        <span class='chip' id='curKind' style='display:none'></span>
        <span class='chip' id='vocalChip'>原唱</span>
      </div>
      <div class='bar'><i id='prog'></i></div>
      <div class='time-row'><span id='pos'>0:00</span><span id='dur'>0:00</span></div>
      <input id='seekBar' type='range' min='0' max='1000' value='0' aria-label='拖动进度' oninput='onSeekInput()' onchange='seekFromRatio(this.value)'>
      <div class='controls'>
        <button onclick='togglePlay()' id='btnPlay' class='primary'>暂停</button>
        <button onclick='cmd("skip")'>切歌</button>
        <button onclick='cmd("replay")'>重唱</button>
        <button onclick='toggleVocal()' id='btnVocal'>伴奏/原唱</button>
      </div>
      <div class='info-row'>
        <button class='small' onclick='seekBy(-10000)'>−10 秒</button>
        <button class='small' onclick='seekBy(10000)'>+10 秒</button>
        <button class='small' onclick='cmd("top",{entryId:curEntryId})'>当前置顶</button>
        <span class='grow'></span><span class='muted' style='font-size:12px' id='roomCode'></span>
      </div>
      <div class='vol-row'><span>音量</span><input id='volBar' type='range' min='0' max='100' value='100' oninput='onVolInput()' onchange='commitVol(this.value)'><span class='vol-val' id='volText'>100%</span></div>
    </div>
  </section>

  <section class='pane' id='pane-dm' data-pane='dm'>
    <div class='card'>
      <div class='card-title-row'><b class='card-title grow'>发弹幕</b><span class='muted' style='font-size:12px'>实时显示在电视上</span></div>
      <div class='row' style='margin-top:12px'>
        <input id='dmText' maxlength='40' placeholder='说点什么…（最多 40 字）' onkeydown="if(event.key==='Enter')sendDanmaku()">
        <button class='accent' onclick='sendDanmaku()'>发送</button>
      </div>
      <div class='dm-preview'><span>电视弹幕预览</span><b id='dmPreview'>滚动 · 白色 · 标准</b></div>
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
      <div class='dm-hint'>和点播页同一套弹幕渲染：滚动、顶部/底部、颜色与轨道策略一致；每条最多 40 字，连续发送间隔约 1.2 秒。</div>
    </div>
    <div class='card' style='margin-top:10px'>
      <div class='card-title-row'><b class='card-title grow'>房间评论记录</b><span class='muted' id='dmHistoryCount' style='font-size:12px'></span></div>
      <div id='dmHistory' class='dm-history'></div>
    </div>
  </section>

  <section class='pane' id='pane-queue' data-pane='queue'>
    <div class='card'>
      <div class='card-title-row'><b class='card-title grow'>已点队列</b><span class='muted' id='qCount' style='font-size:12px'></span></div>
      <div id='queue' class='list-card' style='background:transparent;border:0;border-radius:0;margin-top:8px'></div>
    </div>
  </section>
</div>

<nav id='bottomNav' class='bottom-nav' style='display:none'>
  <div class='bottom-nav-in'>
    <button class='nav-item on' data-tab='order' onclick="showTab('order')"><span class='ni'>♪</span><span>点歌</span></button>
    <button class='nav-item' data-tab='remote' onclick="showTab('remote')"><span class='ni'>◉</span><span>遥控</span></button>
    <button class='nav-item' data-tab='dm' onclick="showTab('dm')"><span class='ni'>✦</span><span>弹幕</span></button>
    <button class='nav-item' data-tab='queue' onclick="showTab('queue')"><span class='ni'>≡</span><span>队列</span></button>
  </div>
</nav>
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
let connFail = 0, activeTab = 'order'
function showTab(name) {
  activeTab = name || 'order'
  const panes = document.querySelectorAll('.pane')
  for (let i = 0; i < panes.length; i++) panes[i].classList.toggle('on', panes[i].getAttribute('data-pane') === activeTab)
  const navs = document.querySelectorAll('.nav-item')
  for (let i = 0; i < navs.length; i++) navs[i].classList.toggle('on', navs[i].getAttribute('data-tab') === activeTab)
  if (activeTab === 'order' && joined && !chartLoaded) loadCharts('hot')
  window.scrollTo(0, 0)
}
function showJoined(on) {
  document.getElementById('pair').style.display = on ? 'none' : ''
  document.getElementById('main').style.display = on ? '' : 'none'
  document.getElementById('bottomNav').style.display = on ? '' : 'none'
  const oa = document.getElementById('openAppBtn'); if (oa) oa.style.display = on ? '' : 'none'
}
function updateDmPreview() {
  const el = document.getElementById('dmPreview')
  if (!el) return
  const cn = { scroll: '滚动', top: '顶部', bottom: '底部' }
  const colorName = { '#ffffff': '白色', '#ffd54a': '金色', '#ff8a3d': '橙色', '#ff6fb5': '粉色', '#4ce0ff': '青色', '#7ee787': '绿色' }
  el.textContent = (cn[dmStyle] || '滚动') + ' · ' + (colorName[dmColor] || '白色') + ' · ' + (dmSize === 'large' ? '大号' : '标准')
}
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
function openInMeow() {
  const base = location.origin
  const q = '?tab=ktv&remote=1&ktv_base=' + encodeURIComponent(base) + '&ktv_room=' + encodeURIComponent(ROOM) + '&ktv_pair=' + encodeURIComponent(PAIR || '')
  // Android 壳监听 meow://ktv 深链：fragment 里的 #/music?... 会交给 WebView 路由
  location.href = 'meow://ktv/open#/music' + q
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
  joined = true
  showJoined(true)
  setConn(true, '房间已连接')
  apply(r.room)
  poll()
  loadDmHistory()
  if (!chartLoaded) loadCharts('video')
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
  updateDmPreview()
}
function pickDmStyle(el) {
  dmStyle = el.getAttribute('data-style') || 'scroll'
  const pills = document.querySelectorAll('#dmStyles .dm-pill[data-style]')
  for (let i = 0; i < pills.length; i++) pills[i].classList.toggle('on', pills[i] === el)
  updateDmPreview()
}
function toggleDmSize() {
  dmSize = dmSize === 'large' ? 'normal' : 'large'
  const btn = document.getElementById('dmSizeBtn')
  if (btn) btn.classList.toggle('on', dmSize === 'large')
  updateDmPreview()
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
    setTimeout(loadDmHistory, 500)
  }
}
async function loadDmHistory() {
  if (!joined) return
  const r = await api('library')
  const wrap = document.getElementById('dmHistory')
  if (!wrap) return
  const comments = Array.isArray(r && r.comments) ? r.comments.slice(-20).reverse() : []
  const cnt = document.getElementById('dmHistoryCount')
  if (cnt) cnt.textContent = comments.length ? comments.length + ' 条' : ''
  wrap.textContent = ''
  if (!comments.length) {
    const empty = document.createElement('div')
    empty.className = 'muted'
    empty.style.fontSize = '12px'
    empty.textContent = '暂无评论，发送弹幕后会记录在这里。'
    wrap.appendChild(empty)
    return
  }
  comments.forEach((c) => {
    const row = document.createElement('div')
    row.className = 'dm-history-row'
    const dot = document.createElement('i')
    dot.style.background = c.color || '#ffffff'
    const name = document.createElement('b')
    name.textContent = (c.singer || c.user || '观众') + '：'
    const text = document.createElement('span')
    text.textContent = c.text || ''
    row.appendChild(dot); row.appendChild(name); row.appendChild(text)
    wrap.appendChild(row)
  })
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
    return '<div class="song"><div class="thumb-ph">' + (i + 1) + '</div><div class="grow"><div class="t">' + esc(e.title) + '</div><div class="s">' + sub + '</div></div><div class="queue-actions"><button onclick="cmd(\\'move\\',{entryId:\\'' + esc(e.id) + '\\',delta:-1})">↑</button><button onclick="cmd(\\'move\\',{entryId:\\'' + esc(e.id) + '\\',delta:1})">↓</button><button onclick="cmd(\\'top\\',{entryId:\\'' + esc(e.id) + '\\'})">置顶</button><button onclick="cmd(\\'remove\\',{entryId:\\'' + esc(e.id) + '\\'})">删</button></div></div>'
  }).join('') : '<div class="empty">还没有已点歌曲</div>'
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
    badge: local ? (t.mediaKind === 'mv' ? 'MV' : (t.ktv && t.ktv.accompanimentId ? '分轨' : '本地')) : (kind === 'video' ? (t.platform === 'muse' ? '点歌机' : 'B站视频') : (t.sourceLabel || '在线')),
    cover: t.coverUrl || '',
    trackId: local ? t.id : '',
    online: local ? null : { platform: t.platform, remoteId: t.remoteId, title: t.title, artists: t.artists || [], album: t.album || '', coverUrl: t.coverUrl || '', previewUrl: t.previewUrl || '', mediaKind: (t.platform === 'bili' || t.platform === 'muse' || kind === 'video' || t.mediaKind === 'mv') ? 'mv' : (t.mediaKind || 'audio'), sourceLabel: t.sourceLabel || '', extra: t.extra || {} }
  }
}
function renderResults() {
  const groups = [['video', 'KTV 视频 / MV'], ['local', '本地曲库'], ['online', '在线点歌']]
  let html = ''
  for (const [kind, label] of groups) {
    const rows = []
    searchItems.forEach((it, i) => { if (it.kind === kind) rows.push(rowHtml(it, i)) })
    if (rows.length) html += '<div class="sec-title">' + label + ' · ' + rows.length + '</div>' + rows.join('')
  }
  document.getElementById('results').innerHTML = html || '<div class="empty">没有结果</div>'
}
function rowHtml(it, i) {
  const thumb = it.cover ? '<img class="thumb" loading="lazy" src="' + esc(it.cover) + '" alt="">' : '<div class="thumb-ph">♪</div>'
  return '<div class="song">' + thumb + '<div class="grow"><div class="t">' + esc(it.title) + ' <span class="chip">' + esc(it.badge) + '</span></div><div class="s">' + esc((it.artists || []).join(' / ') || '未知歌手') + (it.sub ? ' · ' + esc(it.sub) : '') + '</div></div><button class="small accent" onclick="enqueue(' + i + ')">＋ 点歌</button></div>'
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
  ;(r.videos || []).forEach((t) => searchItems.push(toItem(t, 'video')))
  localItems.filter((t) => t.ktv && t.ktv.vocalMode === 'separate').forEach((t) => searchItems.push(toItem(t, 'local')))
  ;(r.online || []).forEach((t) => searchItems.push(toItem(t, 'online')))
  localItems.filter((t) => !(t.ktv && t.ktv.vocalMode === 'separate')).forEach((t) => searchItems.push(toItem(t, 'local')))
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
  chartType = type || 'video'
  document.getElementById('searchStatus').textContent = chartType === 'video' ? '加载 KTV 视频…' : '加载热门榜单…'
  const r = chartType === 'video' ? await api('videos') : await api('charts?type=' + encodeURIComponent(chartType))
  if (!r.ok) {
    document.getElementById('searchStatus').textContent = r.network ? '网络连接失败，无法加载内容' : (r.msg || '加载失败')
    return
  }
  chartLoaded = true
  if (chartType === 'video') {
    chartTabs = [{ id: 'video', name: 'KTV 视频' }, { id: 'hot', name: '热门榜' }, { id: 'new', name: '新歌榜' }]
    searchItems = (r.items || []).map((t) => toItem(t, 'video'))
    renderChartTabs()
    document.getElementById('searchStatus').textContent = 'KTV 视频 · ' + searchItems.length + ' 首（点歌加入队列）'
    renderResults()
    return
  }
  chartTabs = [{ id: 'video', name: 'KTV 视频' }].concat((r.charts || []).filter((c) => c.id !== 'video'))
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
        showJoined(false)
        document.getElementById('pairErr').textContent = '请扫码或输入房间码'
      }
      return
    }
    const r = await api('rooms/' + encodeURIComponent(ROOM) + '?token=' + encodeURIComponent(token))
    if (!r.ok) {
      if (r.network) { connFail += 1; if (connFail >= 2) setConn(false); return }
      if (r.code === 'unauthorized' || r.code === 'room_not_found') {
        token = ''; sessionStorage.removeItem('meow.ktv.tok.' + ROOM); joined = false
        showJoined(false)
        document.getElementById('pairErr').textContent = r.msg || '房间已关闭或令牌失效'
      }
      return
    }
    connFail = 0
    if (!joined) {
      joined = true
      showJoined(true)
      if (!chartLoaded) loadCharts('video')
    }
    apply(r.room)
  } finally { polling = false }
}
renderChartTabs()
updateDmPreview()
showTab('order')
setInterval(() => { if (joined) poll(); paintProgress() }, 800)
poll()
</script>
</body>
</html>
""";
    }
}
