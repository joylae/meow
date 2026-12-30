// bili: 引擎离线金标测试（不访问网络）
// 运行：node tests/bili.test.mjs

import assert from 'node:assert/strict'
import { createRequire } from 'node:module'

const require = createRequire(import.meta.url)
const apiMod = require('../bili-api.js')
const engine = require('../bili-engine.js')

let passed = 0
function test(name, fn) {
  try {
    fn()
    passed++
    console.log('ok - ' + name)
  } catch (e) {
    console.error('FAIL - ' + name)
    console.error(e && e.stack || e)
    process.exitCode = 1
  }
}

test('WBI mixinKey 与已知向量', () => {
  const img = '7cd084941338484aae1ad9425b84077c'
  const sub = '4932caff0ff746eab6f01bf08b70ac45'
  assert.equal(apiMod.mixinKey(img, sub), 'ea1db124af3c7062474693fa704f4ff8')
  const query = apiMod.signParams({ foo: '114', bar: '514', zab: '1919810' }, 'ea1db124af3c7062474693fa704f4ff8', 1702204169)
  assert.equal(query, 'bar=514&foo=114&wts=1702204169&zab=1919810&w_rid=8f6f2b5b3d485fe1886cec6a0be8c5d4')
  // 特殊字符过滤 !'()* 后再签名
  const q2 = apiMod.signParams({ keyword: "a!b'c(d)e*f" }, 'k', 100)
  assert.ok(q2.includes('keyword=abcdef&wts=100&w_rid='))
})

test('extractBiliCookies 兼容多行与逗号合并', () => {
  const nl = [
    'SESSDATA=abc%2C123*xy; Path=/; Domain=.bilibili.com; Expires=Thu, 24 Dec 2026 08:00:00 GMT; HttpOnly; Secure',
    'bili_jct=deadbeef; Path=/',
    'DedeUserID=12345; Path=/',
    'DedeUserID__ckMd5=abc123; Path=/',
    'sid=xyz789; Path=/',
  ].join('\n')
  const ck = apiMod.extractBiliCookies(nl)
  assert.equal(ck, 'DedeUserID__ckMd5=abc123; DedeUserID=12345; SESSDATA=abc%2C123*xy; bili_jct=deadbeef; sid=xyz789')
  // 模拟 fetch 把多个 Set-Cookie 用逗号合并（Expires 里也有逗号）
  const comma = 'SESSDATA=s1%2C2; Expires=Wed, 23 Dec 2026 09:00:00 GMT; Path=/, bili_jct=jj; Expires=Wed, 23 Dec 2026 09:00:00 GMT; Path=/, DedeUserID=77, DedeUserID__ckMd5=mm, sid=ss'
  assert.equal(apiMod.extractBiliCookies(comma), 'DedeUserID__ckMd5=mm; DedeUserID=77; SESSDATA=s1%2C2; bili_jct=jj; sid=ss')
  assert.equal(apiMod.extractBiliCookies('foo=1; bar=2'), '')
})

test('错误码映射可读文案', () => {
  assert.match(apiMod.mapBiliCode(-101, '账号未登录'), /扫码登录|Cookie/)
  assert.match(apiMod.mapBiliCode(-412, ''), /风控/)
  assert.match(apiMod.mapBiliCode(-352, ''), /风控/)
  assert.match(apiMod.mapBiliCode(-10403, ''), /地区|权限/)
  assert.match(apiMod.mapBiliCode(87007, ''), /充电|大会员/)
  assert.match(apiMod.mapBiliCode(12345, 'boom'), /boom.*12345/)
})

test('排行榜 -352 风控时自动回退热门榜，不把首屏打成错误', () => {
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/web-interface/nav')) {
        return {
          status: 200,
          json: {
            code: 0,
            data: {
              wbi_img: {
                img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png',
                sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png',
              },
            },
          },
        }
      }
      if (url.includes('/x/web-interface/ranking/v2')) {
        return { status: 200, json: { code: -352, message: '风控校验失败' } }
      }
      if (url.includes('/x/web-interface/popular')) {
        return {
          status: 200,
          json: {
            code: 0,
            data: {
              list: [{
                bvid: 'BVhot1', aid: 77, title: '热门兜底', videos: 1,
                owner: { name: 'UP' }, stat: { view: 100 },
              }],
            },
          },
        }
      }
      throw new Error('unexpected ' + url)
    },
  })
  const r = client.category('ranking', 1)
  assert.equal(r.list[0].vod_id, 'BVhot1')
  assert.equal(r.list[0].bili_videos, '1')
  assert.match(r.msg || '', /热门榜/)
  const z = client.category('rank', 1, { rid: '1' })
  assert.equal(z.list[0].vod_id, 'BVhot1')
})

test('mapUgcItem / mapPgcItem 字段归一', () => {
  const ugc = apiMod.defaultClient._internals.mapUgcItem({
    bvid: 'BV1xx', aid: 42, title: '标题 <em class="keyword">x</em>', pic: '//i0.hdslb.com/a.jpg',
    owner: { name: 'UP' }, stat: { view: 12345 }, duration: 80,
  })
  assert.equal(ugc.vod_id, 'BV1xx')
  assert.equal(ugc.vod_name, '标题 x')
  assert.equal(ugc.vod_pic, 'https://i0.hdslb.com/a.jpg')
  assert.equal(ugc.vod_remarks, '1.2万播放')
  assert.equal(ugc.vod_actor, 'UP')

  const pgc = apiMod.defaultClient._internals.mapPgcItem({
    season_id: 9, title: '番', cover: 'http://i0.hdslb.com/b.jpg', index_show: '全12话',
    score: '9.5', season_type: 1, subTitle: '简介',
  }, { index: true })
  assert.equal(pgc.vod_id, 'ss9')
  assert.equal(pgc.vod_pic, 'https://i0.hdslb.com/b.jpg')
  assert.equal(pgc.vod_remarks, '全12话')
  assert.equal(pgc.vod_score, '9.5')

  // B 站封面套 CDN 缩略图后缀（原图 ~589KB → ~73KB WebP），头像不套 16:9 裁切
  const cover = apiMod.defaultClient._internals.mapUgcItem({
    bvid: 'BV1cover', aid: 9, title: '封面测试', pic: 'http://i0.hdslb.com/bfs/archive/abc.jpg',
  })
  assert.equal(cover.vod_pic, 'https://i0.hdslb.com/bfs/archive/abc.jpg@960w_540h_1c.webp')
  const face = apiMod.defaultClient._internals.mapUgcItem({
    bvid: 'BV1face', aid: 10, title: '头像测试', pic: 'https://i0.hdslb.com/bfs/face/u.jpg',
  })
  assert.equal(face.vod_pic, 'https://i0.hdslb.com/bfs/face/u.jpg')
  // 完整发布日期与 UP 主头像（卡片显示用）
  const dated = apiMod.defaultClient._internals.mapUgcItem({
    bvid: 'BV1date', aid: 11, title: '日期测试', pic: 'https://i0.hdslb.com/a.jpg',
    pubdate: 1735000000, owner: { name: 'UP', face: '//i0.hdslb.com/bfs/face/up.jpg' },
  })
  assert.match(dated.vod_pubdate, /^\d{4}-\d{2}-\d{2}$/)
  assert.equal(dated.bili_face, 'https://i0.hdslb.com/bfs/face/up.jpg')
  // 首页单 P 海报直达：透传分 P 数；缺失时不伪造
  assert.equal(ugc.bili_videos, undefined)
  assert.equal(
    apiMod.defaultClient._internals.mapUgcItem({ bvid: 'BV1oneP', aid: 12, title: '单P', videos: 1 }).bili_videos,
    '1',
  )
  assert.equal(
    apiMod.defaultClient._internals.mapUgcItem({ bvid: 'BV1multiP', aid: 13, title: '多P', videos: 3 }).bili_videos,
    '3',
  )
})

test('parsePlayId 解析 ugc/pgc 与兼容裸 BV', () => {
  const I = apiMod.defaultClient._internals
  assert.deepEqual(I.parsePlayId('bili:ugc:BV1aa:123:99'), { kind: 'ugc', bvid: 'BV1aa', cid: '123', aid: '99' })
  assert.deepEqual(I.parsePlayId('第1集$bili:pgc:777:888:BV1bb'), { kind: 'pgc', ep: '777', cid: '888', bvid: 'BV1bb' })
  assert.equal(I.parsePlayId('BV1cc').kind, 'ugc')
  assert.throws(() => I.parsePlayId('nonsense'))
  // URLSearchParams（HTTP 路由传入）必须能展开，不能得到空对象
  const sp = new URLSearchParams('kind=ugc&qn=32&bvid=BV1aa&cid=123&aid=99')
  assert.deepEqual(I.parseQueryLike(sp), { kind: 'ugc', qn: '32', bvid: 'BV1aa', cid: '123', aid: '99' })
})

const DASH = {
  duration: 61.5,
  video: [
    { id: 16, codecid: 7, codecs: 'avc1.64001E', bandwidth: 300, width: 640, height: 360, baseUrl: 'https://up/16.m4s?a=1&b=2', SegmentBase: { Initialization: '0-10', indexRange: '11-20' } },
    { id: 32, codecid: 7, codecs: 'avc1.64001F', bandwidth: 500, width: 852, height: 480, baseUrl: 'https://up/32a.m4s', SegmentBase: { Initialization: '0-10', indexRange: '11-20' } },
    { id: 32, codecid: 7, codecs: 'avc1.64001F', bandwidth: 700, width: 852, height: 480, baseUrl: 'https://up/32b.m4s', SegmentBase: { Initialization: '0-10', indexRange: '11-20' } },
    { id: 64, codecid: 7, codecs: 'avc1.640020', bandwidth: 1200, width: 1280, height: 720, baseUrl: 'https://up/64.m4s', SegmentBase: { Initialization: '0-10', indexRange: '11-20' } },
    { id: 80, codecid: 7, codecs: 'avc1.640028', bandwidth: 2000, width: 1920, height: 1080, baseUrl: 'https://up/80.m4s', SegmentBase: { Initialization: '0-10', indexRange: '11-20' } },
  ],
  audio: [
    { id: 30216, codecs: 'mp4a.40.2', bandwidth: 60, baseUrl: 'https://up/a1.m4s', mimeType: 'audio/mp4', SegmentBase: { Initialization: '0-5', indexRange: '6-9' } },
    { id: 30280, codecs: 'mp4a.40.2', bandwidth: 190, baseUrl: 'https://up/a2.m4s', mimeType: 'audio/mp4', SegmentBase: { Initialization: '0-5', indexRange: '6-9' } },
  ],
}

test('buildMpdXml 过滤清晰度、取最高码率、BaseURL 代理改写', () => {
  const xml = apiMod.buildMpdXml(DASH, 61.5, 32)
  assert.ok(xml.includes('mediaPresentationDuration="PT61.500S"'))
  assert.ok(xml.includes('maxWidth="852" maxHeight="480"'))
  assert.ok(xml.includes('id="v-16"') && xml.includes('id="v-32"'))
  assert.ok(!xml.includes('id="v-64"') && !xml.includes('id="v-80"'))
  assert.ok(xml.includes('bandwidth="700"') && !xml.includes('bandwidth="500"'))
  assert.ok(xml.includes('id="a-30280"') && !xml.includes('id="a-30216"'))
  assert.ok(xml.includes('<SegmentBase indexRange="11-20"><Initialization range="0-10"/></SegmentBase>'))
  assert.ok(xml.includes('../proxy/stream?url=https%3A%2F%2Fup%2F16.m4s%3Fa%3D1%26b%3D2'))
  assert.ok(xml.includes('&amp;referer='))
  assert.ok(!xml.includes('https://up/'))
  // 不传 qn 时输出全部清晰度
  const all = apiMod.buildMpdXml(DASH)
  assert.ok(all.includes('id="v-80"') && all.includes('id="v-64"'))
  assert.throws(() => apiMod.buildMpdXml({ video: [], audio: [] }))
})

test('buildMpdXml 支持下划线字段与无 SegmentBase', () => {
  const xml = apiMod.buildMpdXml({
    video: [{ id: 32, codecid: 7, codecs: 'avc1', bandwidth: 100, base_url: 'https://x/v.m4s' }],
    audio: [],
  })
  assert.ok(xml.includes('<BaseURL>../proxy/stream?url='))
  assert.ok(!xml.includes('SegmentBase'))
  assert.ok(!xml.includes('contentType="audio"'))
  assert.ok(!xml.includes('mediaPresentationDuration'))
})

test('QR 登录：生成 / 轮询状态 / 成功后保存 Cookie', () => {
  const calls = []
  let saved = ''
  let loggedIn = false
  const client = apiMod.createClient({
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    readCookie: () => (loggedIn ? 'SESSDATA=abc' : ''),
    saveCookie: (c) => { saved = c; loggedIn = true },
    clearCookie: () => { saved = ''; loggedIn = false },
    saveConfig: (p) => Object.assign({ quality: 'auto', commentsSort: 1 }, p),
    setCookiesOf: (r) => r.setCookie || '',
    request: (url) => {
      calls.push(url)
      if (url.includes('/qrcode/generate')) {
        return { status: 200, json: { code: 0, data: { url: 'https://passport.bilibili.com/h5-app/passport/login/scan?qrcode_key=K1', qrcode_key: 'K1' } } }
      }
      if (url.includes('/qrcode/poll')) {
        if (url.includes('qrcode_key=WAIT')) return { status: 200, json: { code: 0, data: { code: 86101, message: '未扫码' } } }
        if (url.includes('qrcode_key=SCAN')) return { status: 200, json: { code: 0, data: { code: 86090, message: '待确认' } } }
        if (url.includes('qrcode_key=EXPIRE')) return { status: 200, json: { code: 0, data: { code: 86038, message: '已过期' } } }
        const r = { status: 200, json: { code: 0, data: { code: 0, url: 'https://www.bilibili.com', refresh_token: 'rt' } } }
        r.setCookie = 'SESSDATA=abc; bili_jct=jj; DedeUserID=1; DedeUserID__ckMd5=m; sid=s'
        return r
      }
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { isLogin: true, uname: '测试', mid: 1, face: '//i0.hdslb.com/f.jpg', vipStatus: 1, vip_label: '大会员', level_info: { current_level: 6 } } } }
      }
      return { status: 200, json: { code: -404, message: 'not found' } }
    },
  })
  const gen = client.qrGenerate()
  assert.equal(gen.qrcode_key, 'K1')
  assert.equal(client.qrPoll('WAIT').state, 'waiting')
  assert.equal(client.qrPoll('SCAN').state, 'scanned')
  assert.equal(client.qrPoll('EXPIRE').state, 'expired')
  assert.equal(saved, '')
  const okPoll = client.qrPoll('OK')
  assert.equal(okPoll.state, 'success')
  assert.equal(saved, 'DedeUserID__ckMd5=m; DedeUserID=1; SESSDATA=abc; bili_jct=jj; sid=s')
  const st = client.accountStatus()
  assert.equal(st.loggedIn, true)
  assert.equal(st.uname, '测试')
  assert.equal(st.vip, '大会员')
  assert.equal(st.level, 6)
  assert.equal(st.face, 'https://i0.hdslb.com/f.jpg')
  assert.equal(client.setConfig({ quality: 64 }).config.quality, 64)
  assert.equal(client.logout().loggedIn, false)
})

test('setCookie 校验 SESSDATA 与 nav 登录态', () => {
  let saved = ''
  const client = apiMod.createClient({
    readCookie: () => '',
    saveCookie: (c) => { saved = c },
    request: (url, opts) => {
      if (opts && opts.cookie === 'SESSDATA=bad') return { status: 200, json: { code: -101, message: '账号未登录' } }
      if (url.includes('/x/web-interface/nav')) return { status: 200, json: { code: 0, data: { isLogin: true, uname: 'U', mid: 2 } } }
      return { status: 200, json: { code: -404 } }
    },
  })
  assert.throws(() => client.setCookie('foo=bar'), /SESSDATA/)
  assert.throws(() => client.setCookie('SESSDATA=bad'), /验证失败/)
  assert.equal(saved, '')
})

test('engine.handle 未知动作抛错、comments 空 id 返回空列表', async () => {
  await assert.rejects(async () => engine.handle('bili', 'nope', {}), /不支持/)
  const cm = await engine.handle('bili', 'comments', {})
  assert.equal(cm.total, 0)
  assert.deepEqual(cm.replies, [])
})

test('comments 主接口游标分页（page1→page2→越界结束）', () => {
  const calls = []
  const client = apiMod.createClient({
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    readCookie: () => '',
    request: (url) => {
      calls.push(url)
      if (url.includes('/x/web-interface/nav')) {
        return {
          status: 200,
          json: { code: -101, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } },
        }
      }
      if (url.includes('/x/web-interface/view')) return { status: 200, json: { code: 0, data: { bvid: 'BV1aa', aid: 123 } } }
      if (url.includes('/x/v2/reply/wbi/main')) {
        assert.ok(url.includes('w_rid='))
        const offset = decodeURIComponent((url.match(/pagination_str=([^&]+)/) || [])[1] || '')
        if (offset.includes('NEXT')) {
          return { status: 200, json: { code: 0, data: { cursor: { is_end: true, all_count: 42 }, upper: { mid: 9 }, replies: [{ rpid: 2, mid: 8, member: { uname: 'B', avatar: '' }, content: { message: '第二页' }, like: 1, ctime: 1700000000 }] } } }
        }
        return {
          status: 200,
          json: {
            code: 0,
            data: {
              cursor: { is_end: false, all_count: 42, pagination_reply: { next_offset: 'NEXT' } },
              upper: { mid: 9 },
              top_replies: [{ rpid: 100, mid: 9, member: { uname: 'UP', avatar: '' }, content: { message: '置顶' }, like: 5, ctime: 1700000000 }],
              replies: [{ rpid: 1, mid: 8, member: { uname: 'A', avatar: '' }, content: { message: '第一页' }, like: 3, ctime: 1700000000 }],
            },
          },
        }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const p1 = client.comments('BV1aa', { page: 1 })
  assert.equal(p1.total, 42)
  assert.equal(p1.end, false)
  assert.equal(p1.replies.length, 2)
  assert.equal(p1.replies[0].isUp, true)
  const p2 = client.comments('BV1aa', { page: 2 })
  assert.equal(p2.replies.length, 1)
  assert.equal(p2.replies[0].uname, 'B')
  assert.equal(p2.end, true)
  const p3 = client.comments('BV1aa', { page: 3 })
  assert.equal(p3.replies.length, 0)
  assert.equal(p3.end, true)
})

test('新增首页菜单：直播/动态/历史/稍后再看；未登录分类给出登录提示', () => {
  const home = apiMod.defaultClient.home()
  const ids = home.class.map((c) => c.type_id)
  for (const id of ['live', 'dynamic', 'history', 'later']) assert.ok(ids.includes(id), 'missing menu ' + id)
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: () => { throw new Error('未登录不应发请求') },
  })
  for (const tid of ['history', 'dynamic', 'later']) {
    const r = client.category(tid, 1)
    assert.deepEqual(r.list, [])
    assert.match(r.msg || '', /需要登录|扫码登录|Cookie/)
  }
})

test('直播分类/详情/播放：H5 详情 + HLS 清单经 /api/bili/live 转发', () => {
  const calls = []
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      calls.push(url)
      if (url.includes('/xlive/web-interface/v1/index/getList')) {
        return { status: 200, json: { code: 0, data: { room_list: [{ list: [{ roomid: 123, title: '测试直播', uname: '主播', online: 12345, cover: '//i0.hdslb.com/live.jpg', area_name: '单机游戏', parent_name: '游戏' }] }] } } }
      }
      if (url.includes('/xlive/web-room/v1/index/getH5InfoByRoom')) {
        return { status: 200, json: { code: 0, data: { room_info: { title: '测试直播', cover: 'https://i0.hdslb.com/live.jpg', area_name: '单机游戏', parent_area_name: '游戏', live_status: 1, online: 12345 }, anchor_info: { base_info: { uname: '主播' } } } } }
      }
      if (url.includes('/xlive/web-room/v2/index/getRoomPlayInfo')) {
        return { status: 200, json: { code: 0, data: { live_status: 1, playurl_info: { playurl: { stream: [{ protocol_name: 'http_hls', format: [{ format_name: 'ts', codec: [{ codec_name: 'avc', current_qn: 10000, base_url: '/live-bvc/1/live_abc.m3u8?', url_info: [{ host: 'https://d1.bilivideo.com', extra: 'expires=1&sign=x' }] }] }] }] } } } } }
      }
      if (url.includes('bilivideo.com')) {
        return { status: 200, text: '#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-KEY:METHOD=AES-128,URI="key.bin"\n#EXTINF:4,\nseg-1.ts\n' }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const cat = client.category('live', 1)
  assert.equal(cat.list.length, 1)
  assert.equal(cat.list[0].vod_id, 'live:123')
  assert.match(cat.list[0].vod_remarks, /直播.*1\.2万人气/)
  const dt = client.detail('live:123')
  assert.equal(dt.list[0].vod_id, 'live:123')
  assert.equal(dt.list[0].vod_play_url, '直播$bili:live:123')
  const pl = client.play('bili:live:123')
  assert.equal(pl.format, 'application/x-mpegURL')
  assert.ok(pl.url.startsWith('/api/bili/live?url='))
  const decoded = decodeURIComponent(pl.url.split('url=')[1])
  assert.equal(decoded, 'https://d1.bilivideo.com/live-bvc/1/live_abc.m3u8?expires=1&sign=x')
  // HLS 清单改写：分片走 /api/proxy/stream，密钥走同款代理
  const playlist = client.livePlaylist(new URLSearchParams({ url: 'https://d1.bilivideo.com/live-bvc/1/live_abc.m3u8?expires=1' }))
  assert.ok(playlist.includes('#EXTM3U'))
  assert.ok(playlist.includes('/api/proxy/stream?url='))
  assert.ok(playlist.includes('URI="/api/proxy/stream?url='))
  assert.ok(!playlist.includes('https://d1.bilivideo.com'))
  assert.ok(playlist.includes('seg-1.ts'))
  // 非 B 站 CDN 必须拒绝
  assert.throws(() => client.livePlaylist(new URLSearchParams({ url: 'https://evil.example.com/a.m3u8' })), /CDN/)
})

test('字幕：B 站 JSON 转 WebVTT，play 返回 /api/bili/subtitle 字幕轨', () => {
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/player/wbi/playurl')) {
        return { status: 200, json: { code: 0, data: { quality: 32, dash: DASH } } }
      }
      if (url.includes('bvc.bilivideo.com/pbp/data')) {
        return { status: 200, json: { modules: [{ name: 'pbp', params: { data: { step_sec: 2, events: { default: [0, 100, 50] } } } }] } }
      }
      if (url.includes('/x/player/wbi/v2')) {
        return { status: 200, json: { code: 0, data: {
          subtitle: { subtitles: [{ lan: 'zh-CN', lan_doc: '中文（自动生成）', subtitle_url: '//aisubtitle.hdslb.com/bfs/subtitle/x.json' }, { lan: 'ai-zh', lan_doc: 'AI 字幕', subtitle_url: 'https://aisubtitle.hdslb.com/bfs/subtitle/y.json' }] },
          view_points: [
            { type: 2, from: 0, to: 5, content: '章节' },
            { type: 1, from: 10, to: 25, content: '高能看点' },
            { type: 1, from: 30, to: 30, content: '无效' },
            { type: 3, from: 0, to: 90, content: '片头' },
            { type: 3, from: 1300, to: 1400, content: '片尾' },
          ],
        } } }
      }
      if (url.includes('aisubtitle.hdslb.com')) {
        return { status: 200, json: { body: [{ from: 1.5, to: 3.25, content: '你好 <b>世界</b>' }, { from: 4, to: 5, content: '第二句' }] } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const pl = client.play('bili:ugc:BV1aa:123:99')
  assert.equal(pl.subs.length, 2)
  assert.ok(pl.subs[0].url.startsWith('/api/bili/subtitle?url='))
  assert.equal(pl.subs[0].name, '中文（自动生成）')
  assert.equal(pl.subs[0].format, 'vtt')
  // 官方高能看点：只保留 type=1 且 from<to 的区间
  assert.deepEqual(pl.highlights, [{ from: 10, to: 25, content: '高能看点' }])
  assert.deepEqual(pl.skips, [
    { type: 'opening', start: 0, end: 90000 },
    { type: 'ending', start: 1300000, end: 1400000 },
  ])
  assert.deepEqual(pl.energy, { stepSec: 2, values: [0, 100, 50] })
  assert.equal(pl.codec, 'auto')
  assert.equal(pl.width, 1920)
  assert.equal(pl.height, 1080)
  assert.deepEqual(pl.qualities[0].codecs, ['avc'])
  const vtt = client.subtitleVtt(new URLSearchParams({ url: 'https://aisubtitle.hdslb.com/bfs/subtitle/x.json' }))
  assert.ok(vtt.startsWith('WEBVTT'))
  assert.ok(vtt.includes('00:00:01.500 --> 00:00:03.250'))
  assert.ok(vtt.includes('你好 世界'))
  assert.throws(() => client.subtitleVtt(new URLSearchParams({ url: 'https://evil.example.com/x.json' })), /域名/)
})

test('PGC 详情追加预告/PV 线路（$$$ 分段）', () => {
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/pgc/view/web/season')) {
        return {
          status: 200,
          json: {
            code: 0,
            result: {
              season_id: 9, title: '番剧', cover: 'https://i0.hdslb.com/c.jpg', type: 1,
              episodes: [{ ep_id: 101, cid: 201, bvid: 'BV1ep', title: '1', long_title: '第一话', aid: 301 }],
              section: [{ title: 'PV＆其他', episodes: [{ ep_id: 102, cid: 202, bvid: 'BV1pv', title: 'PV' }] }],
            },
          },
        }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const d = client.detail('ss9')
  assert.equal(d.list[0].vod_play_from, 'B站番剧$$$PV＆其他')
  assert.equal(d.list[0].vod_play_url, '1 第一话$bili:pgc:101:201:BV1ep$$$PV$bili:pgc:102:202:BV1pv')
})

test('PGC 官方片头片尾（season skip）与相关推荐（同系列 seasons）', () => {
  let seasonCalls = 0
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/pgc/view/web/season')) {
        seasonCalls++
        return {
          status: 200,
          json: {
            code: 0,
            result: {
              season_id: 9, title: '番剧', cover: 'https://i0.hdslb.com/c.jpg', type: 1,
              episodes: [{
                ep_id: 101, cid: 201, bvid: 'BV1ep', title: '1', long_title: '第一话', aid: 301,
                skip: { op: { start: 49, end: 138 }, ed: { start: 1255, end: 1284 } },
              }],
              seasons: [
                { season_id: 9, season_title: '本季', cover: 'https://i0.hdslb.com/a.jpg' },
                { season_id: 10, season_title: '第二季', cover: 'https://i0.hdslb.com/b.jpg', new_ep: { index_show: '全12话' } },
              ],
            },
          },
        }
      }
      if (url.includes('/pgc/player/web/v2/playurl')) {
        return { status: 200, json: { code: 0, result: { video_info: { dash: DASH, duration: 1400 } } } }
      }
      if (url.includes('/x/player/wbi/v2')) return { status: 200, json: { code: 0, data: { view_points: [] } } }
      return { status: 200, json: { code: -404 } }
    },
  })
  const pl = client.play('bili:pgc:101:201:BV1ep')
  assert.deepEqual(pl.skips, [
    { type: 'opening', start: 49000, end: 138000 },
    { type: 'ending', start: 1255000, end: 1284000 },
  ])
  assert.ok(seasonCalls >= 1)
  const rel = client.related('ss9')
  assert.equal(rel.list.length, 1)
  assert.equal(rel.list[0].vod_id, 'ss10')
  assert.equal(rel.list[0].vod_name, '第二季')
})

test('登录态历史/动态/稍后再看分类可解析并映射为视频条目', () => {
  const client = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { isLogin: true, wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/web-interface/history/cursor')) {
        return { status: 200, json: { code: 0, data: { cursor: { max: 11, view_at: 1700000000 }, list: [{ title: '看过的视频', cover: 'https://i0.hdslb.com/h.jpg', author_name: 'UP', duration: 300, progress: 60, history: { bvid: 'BV1his', business: 'archive' } }, { title: '看过的直播', cover: '', duration: 0, progress: -1, history: { business: 'live', oid: 888 } }] } } }
      }
      if (url.includes('/x/polymer/web-dynamic/v1/feed/all')) {
        return { status: 200, json: { code: 0, data: { has_more: true, offset: 'OFF2', items: [{ id_str: 'dyn1', modules: { module_author: { name: 'UP', pub_ts: 1700000000 }, module_dynamic: { major: { archive: { bvid: 'BV1dyn', aid: 5, title: '动态视频', cover: 'https://i0.hdslb.com/d.jpg', stat: { play: 100 } } } } } }, { id_str: 'dyn2', modules: { module_author: { name: 'UP2', pub_ts: 1700000000 }, module_dynamic: { desc: { text: '纯文字动态' }, major: { opus: { title: '', summary: { text: '纯文字动态正文' }, pics: [{ url: 'https://i0.hdslb.com/p.jpg' }] } } } } }] } } }
      }
      if (url.includes('/x/polymer/web-dynamic/v1/detail')) {
        return { status: 200, json: { code: 0, data: { item: { id_str: 'dyn2', modules: { module_author: { name: 'UP2', pub_ts: 1700000000 }, module_dynamic: { desc: { text: '纯文字动态' }, major: { opus: { title: '', summary: { text: '纯文字动态正文' }, pics: [{ url: 'https://i0.hdslb.com/p.jpg' }] } } } } } } } }
      }
      if (url.includes('/x/v2/history/toview/web')) {
        return { status: 200, json: { code: 0, data: { count: 2, list: [{ bvid: 'BV1later', aid: 6, title: '稍后再看视频', pic: 'https://i0.hdslb.com/l.jpg', duration: 120, progress: 30, owner: { name: 'UP' } }] } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const h = client.category('history', 1)
  assert.equal(h.list.length, 2)
  assert.equal(h.list[0].vod_id, 'BV1his')
  assert.match(h.list[0].vod_remarks, /20%.*历史/)
  assert.equal(h.list[1].vod_id, 'live:888')
  assert.equal(h.pagecount, 2)
  const h2 = client.category('history', 2)
  assert.equal(h2.list.length, 2)
  const dy = client.category('dynamic', 1)
  assert.equal(dy.list.length, 2)
  assert.equal(dy.list[0].vod_id, 'BV1dyn')
  assert.equal(dy.list[1].vod_id, 'dyn:dyn2')
  assert.equal(dy.pagecount, 2)
  const dt = client.detail('dyn:dyn2')
  assert.equal(dt.list[0].vod_id, 'dyn:dyn2')
  const later = client.category('later', 1)
  assert.equal(later.list[0].vod_id, 'BV1later')
  assert.equal(later.total, 2)
  assert.equal(later.pagecount, 1)
})

test('相关推荐与楼中楼二级回复展开（分页）', () => {
  let replyCalls = 0
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/web-interface/view')) {
        return { status: 200, json: { code: 0, data: { bvid: 'BV1aa', aid: 99, cid: 123 } } }
      }
      if (url.includes('/x/web-interface/archive/related')) {
        const related = Array.from({ length: 41 }, (_, i) => ({
          bvid: i === 0 ? 'BV1rel' : `BV1rel${i}`,
          aid: 7 + i,
          title: `相关视频${i}`,
          pic: 'https://i0.hdslb.com/r.jpg',
          owner: { name: 'UP' },
          stat: { view: 100, danmaku: 1, like: 2 },
          duration: 60,
        }))
        return { status: 200, json: { code: 0, data: related } }
      }
      if (url.includes('/x/v2/reply/reply')) {
        replyCalls++
        const pn = /[?&]pn=(\d+)/.exec(url)?.[1] || '1'
        const rpid = pn === '1' ? 88 : 89
        return { status: 200, json: { code: 0, data: { page: { count: 25, size: 20, num: Number(pn) }, replies: [{ rpid, mid: 8, member: { uname: '回复者', avatar: '' }, content: { message: '楼中楼' + pn }, like: 1, ctime: 1700000000 }] } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const rel = client.related('BV1aa')
  assert.equal(rel.list.length, 40)
  assert.equal(rel.list[0].vod_id, 'BV1rel')
  const r1 = client.replies('BV1aa', { root: '100', page: 1 })
  assert.equal(r1.replies.length, 1)
  assert.equal(r1.replies[0].rpid, '88')
  assert.equal(r1.total, 25)
  assert.equal(replyCalls, 1)
  const r2 = client.replies('BV1aa', { root: '100', page: 2 })
  assert.equal(r2.replies[0].rpid, '89')
  assert.equal(replyCalls, 2)
  assert.throws(() => client.replies('BV1aa', { root: '' }), /rpid/)
})

test('首页菜单包含收藏/追番，收藏夹与追番需登录', () => {
  const home = apiMod.home()
  const ids = home.class.map((c) => c.type_id)
  assert.ok(ids.includes('favorite') && ids.includes('follow'))
  assert.ok(home.filters.follow && home.filters.follow[0].key === 'type')
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: () => { throw new Error('未登录不应发请求') },
  })
  const fav = client.category('favorite', 1, {})
  assert.match(fav.msg, /登录/)
  assert.equal(client.favFolders().loggedIn, false)
  const fol = client.category('follow', 1, {})
  assert.match(fol.msg, /登录/)
})

test('收藏夹列表/收藏内容与追番列表映射', () => {
  const client = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj; DedeUserID=12345',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/v3/fav/folder/created/list-all')) {
        return { status: 200, json: { code: 0, data: { list: [{ id: 11, title: '默认收藏夹', media_count: 2 }, { id: 22, title: '稍后再看', media_count: 1 }] } } }
      }
      if (url.includes('/x/v3/fav/resource/list')) {
        return { status: 200, json: { code: 0, data: { has_more: true, info: { media_count: 2 }, medias: [{ id: 9, bvid: 'BV1fav', title: '收藏视频', cover: 'https://i0.hdslb.com/f.jpg', duration: 75, upper: { mid: 66, name: 'UP' }, cnt_info: { play: 1234 } }] } } }
      }
      if (url.includes('/x/space/bangumi/follow/list')) {
        return { status: 200, json: { code: 0, data: { total: 25, list: [{ season_id: 9, title: '追番', cover: 'https://i0.hdslb.com/b.jpg', season_type_name: '番剧', index_show: '全12话' }] } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const ff = client.favFolders()
  assert.equal(ff.loggedIn, true)
  assert.equal(ff.list[0].title, '默认收藏夹')
  const fav = client.category('favorite', 1, {})
  assert.equal(fav.list.length, 1)
  assert.equal(fav.list[0].vod_id, 'BV1fav')
  assert.equal(fav.list[0].bili_mid, '66')
  assert.match(fav.list[0].vod_remarks, /1234播放.*1:15/)
  assert.equal(fav.pagecount, 2)
  const fol = client.category('follow', 1, { type: '1' })
  assert.equal(fol.list[0].vod_id, 'ss9')
  assert.equal(fol.pagecount, 2)
})

test('搜索细分筛选：类型/排序/时长透传并映射直播与番剧', () => {
  const seen = []
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      seen.push(url)
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/web-interface/wbi/search/type')) {
        if (url.includes('search_type=live')) {
          return { status: 200, json: { code: 0, data: { numResults: 1, numPages: 1, result: { live_room: [{ roomid: 888, title: '直播搜索', cover: '//i0.hdslb.com/l.jpg', uname: '主播', online: 100 }], live_user: [] } } } }
        }
        if (url.includes('search_type=media_bangumi')) {
          return { status: 200, json: { code: 0, data: { numResults: 1, numPages: 1, result: [{ season_id: 7, title: '番剧搜索', cover: 'https://i0.hdslb.com/b.jpg', index_show: '全12话' }] } } }
        }
        return { status: 200, json: { code: 0, data: { numResults: 1, numPages: 3, result: [{ bvid: 'BV1s', aid: 5, title: '视频搜索', pic: 'https://i0.hdslb.com/v.jpg', author: 'UP', play: 500, duration: '02:00', mid: 42 }] } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const v = client.search('测试', 1, { search_type: 'video', order: 'click', duration: '2' })
  assert.equal(v.list[0].vod_id, 'BV1s')
  assert.equal(v.list[0].bili_mid, '42')
  assert.ok(seen.some((u) => u.includes('search_type=video') && u.includes('order=click') && u.includes('duration=2')))
  const live = client.search('测试', 1, { search_type: 'live' })
  assert.equal(live.list[0].vod_id, 'live:888')
  assert.equal(live.list[0].vod_pic, 'https://i0.hdslb.com/l.jpg')
  const bgm = client.search('测试', 1, { search_type: 'media_bangumi' })
  assert.equal(bgm.list[0].vod_id, 'ss7')
})

test('UP 主投稿、合集线路与编码选择', () => {
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/space/wbi/arc/search')) {
        assert.ok(url.includes('mid=12345'))
        return { status: 200, json: { code: 0, data: { page: { count: 30 }, list: { vlist: [{ bvid: 'BV1up', aid: 8, title: '投稿', pic: 'https://i0.hdslb.com/u.jpg', author: 'UP', play: 100, length: '03:00', created: 1700000000 }] } } } }
      }
      if (url.includes('/x/web-interface/view')) {
        return { status: 200, json: { code: 0, data: { bvid: 'BV1aa', aid: 1, cid: 2, title: '合集视频', owner: { mid: 12345, name: 'UP' }, stat: { view: 1 }, pages: [{ cid: 2, page: 1, part: '正片' }], ugc_season: { title: '我的合集', sections: [{ episodes: [{ bvid: 'BV1aa', aid: 1, cid: 2, title: '第1集' }, { bvid: 'BV1bb', aid: 3, cid: 4, title: '第2集' }] }] } } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const sp = client.spaceVideos('12345', 1)
  assert.equal(sp.list[0].vod_id, 'BV1up')
  assert.equal(sp.pagecount, 2)
  const d = client.detail('BV1aa')
  assert.equal(d.list[0].bili_mid, '12345')
  assert.ok(d.list[0].vod_play_from.includes('合集：我的合集'))
  assert.ok(d.list[0].vod_play_url.includes('第2集$bili:ugc:BV1bb:4:3'))
  // HEVC 编码选择：有 HEVC 则优先，无则回落 AVC
  const dashHevc = { video: [
    { id: 32, codecid: 7, codecs: 'avc1.64001F', bandwidth: 500, baseUrl: 'https://up/avc.m4s' },
    { id: 32, codecid: 12, codecs: 'hev1.1.6.L120.90', bandwidth: 400, baseUrl: 'https://up/hevc.m4s' },
  ], audio: [] }
  const xmlH = apiMod.buildMpdXml(dashHevc, 30, 32, 'hevc')
  assert.ok(xmlH.includes('hev1.1.6.L120.90') && !xmlH.includes('avc1.64001F'))
  const xmlA = apiMod.buildMpdXml(dashHevc, 30, 32, 'av1')
  assert.ok(xmlA.includes('avc1.64001F'))
})

test('账号状态解析 vip_label 图形 JSON，不透传整段 JSON', () => {
  const client = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj; DedeUserID=235052599',
    readConfig: () => ({ quality: 'auto', commentsSort: 1, codec: 'auto' }),
    request: (url) => {
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { isLogin: true, uname: 'upcoo', mid: 235052599, face: 'http://i0.hdslb.com/bfs/face/a.jpg', level_info: { current_level: 6 }, vipStatus: 1, vip_label: '{"path":"http://i0.hdslb.com/bfs/vip/label_annual.png","label_theme":"annual_vip","text_color":"#FFFFFF","use_img_label":true}' } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const st = client.accountStatus()
  assert.equal(st.loggedIn, true)
  assert.equal(st.vip, '年度大会员')
  assert.ok(!st.vip.includes('{'))
  assert.equal(st.face, 'https://i0.hdslb.com/bfs/face/a.jpg')
})

test('互动写操作：POST 表单带 csrf，未登录拒绝', () => {
  const posts = []
  const client = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj; DedeUserID=12345',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url, opts) => {
      if (url.includes('/x/web-interface/view')) {
        return { status: 200, json: { code: 0, data: { bvid: 'BV1aa', aid: 99, cid: 123, pages: [{ cid: 123, page: 1, part: '正片' }] } } }
      }
      if (url.includes('/x/v3/fav/folder/created/list-all')) {
        return { status: 200, json: { code: 0, data: { list: [{ id: 11, title: '默认收藏夹', media_count: 1 }] } } }
      }
      if (url.includes('/x/v2/reply/add')) {
        if (opts && opts.method === 'POST') posts.push({ url, body: String(opts.body || ''), headers: opts.headers || {} })
        return { status: 200, json: { code: 0, data: { rpid: 777 } } }
      }
      if (opts && opts.method === 'POST') {
        posts.push({ url, body: String(opts.body || ''), headers: opts.headers || {} })
        return { status: 200, json: { code: 0, data: {} } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  assert.equal(client.likeVideo('BV1aa', 1).liked, true)
  assert.equal(client.coinVideo('BV1aa', 2, true).coins, 2)
  assert.equal(client.favoriteVideo('BV1aa', 'add').media_id, '11')
  assert.equal(client.followUser('12345', 1).followed, true)
  assert.equal(client.commentAdd('BV1aa', '写一条评论').rpid, '777')
  const replyResult = client.commentAdd('BV1aa', '回复一条评论', { root: '100', parent: '100' })
  assert.equal(replyResult.rpid, '777')
  assert.equal(replyResult.root, '100')
  assert.equal(client.commentLike('BV1aa', '100', 1).liked, true)
  assert.equal(client.commentLike('BV1aa', '100', 0).liked, false)
  assert.equal(client.commentDelete('BV1aa', '100').ok, true)
  assert.equal(client.danmakuSend({ id: 'bili:ugc:BV1aa:123:99', msg: '弹幕内容', progress: 1500 }).ok, true)
  assert.equal(client.danmakuRecall({ cid: '123', bvid: 'BV1aa', dmid: '456' }).ok, true)
  const likePost = posts.find((p) => p.url.includes('/archive/like'))
  assert.ok(likePost && likePost.headers['Content-Type'] === 'application/x-www-form-urlencoded')
  assert.match(likePost.body, /(?:^|&)csrf=jj(?:&|$)/)
  assert.match(likePost.body, /(?:^|&)aid=99(?:&|$)/)
  const coinPost = posts.find((p) => p.url.includes('/coin/add'))
  assert.match(coinPost.body, /multiply=2/)
  const followPost = posts.find((p) => p.url.includes('/relation/modify'))
  assert.match(followPost.body, /(?:^|&)fid=12345(?:&|$)/)
  const replyPost = posts.find((p) => p.url.includes('/x/v2/reply/add') && /(?:^|&)root=100(?:&|$)/.test(p.body))
  assert.ok(replyPost)
  assert.match(replyPost.body, /(?:^|&)parent=100(?:&|$)/)
  assert.match(replyPost.body, /(?:^|&)csrf=jj(?:&|$)/)
  const likeCommentPost = posts.find((p) => p.url.includes('/x/v2/reply/action') && /(?:^|&)action=1(?:&|$)/.test(p.body))
  assert.ok(likeCommentPost)
  assert.match(likeCommentPost.body, /(?:^|&)rpid=100(?:&|$)/)
  assert.match(likeCommentPost.body, /(?:^|&)oid=99(?:&|$)/)
  const unlikeCommentPost = posts.find((p) => p.url.includes('/x/v2/reply/action') && /(?:^|&)action=0(?:&|$)/.test(p.body))
  assert.ok(unlikeCommentPost)
  const delCommentPost = posts.find((p) => p.url.includes('/x/v2/reply/del'))
  assert.match(delCommentPost.body, /(?:^|&)rpid=100(?:&|$)/)
  const dmPost = posts.find((p) => p.url.includes('/dm/post'))
  assert.match(dmPost.body, /(?:^|&)progress=1500(?:&|$)/)
  assert.match(dmPost.body, /(?:^|&)oid=123(?:&|$)/)
  assert.match(dmPost.body, /(?:^|&)rnd=\d{16}(?:&|$)/)
  const recallPost = posts.find((p) => p.url.includes('/x/dm/recall'))
  assert.ok(recallPost)
  assert.match(recallPost.body, /(?:^|&)dmid=456(?:&|$)/)
  assert.match(recallPost.body, /(?:^|&)cid=123(?:&|$)/)
  const anon = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: () => { throw new Error('未登录不应发请求') },
  })
  assert.throws(() => anon.likeVideo('BV1aa', 1), /登录/)
  assert.throws(() => anon.commentAdd('BV1aa', 'x'), /登录/)
})

test('播放画质阶梯完整，默认档位仍尊重账号配置', () => {
  const urls = []
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: '64', commentsSort: 1, codec: 'auto' }),
    request: (url) => {
      urls.push(String(url))
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/player/wbi/playurl')) {
        return { status: 200, json: { code: 0, data: { quality: 64, dash: DASH } } }
      }
      if (url.includes('/x/player/wbi/v2')) {
        return { status: 200, json: { code: 0, data: { subtitle: { subtitles: [] } } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const pl = client.play('bili:ugc:BV1aa:123:99')
  assert.equal(pl.qualities.length, 4)
  assert.deepEqual(pl.qualities.map((q) => q.name), ['1080P 高清', '720P 高清', '480P 清晰', '360P 流畅'])
  assert.ok(pl.qualities.every((q) => q.codecs && q.codecs.includes('avc')))
  assert.match(pl.url, /qn=64(?:&|$)/)
  assert.ok(urls.some((u) => u.includes('/x/player/wbi/playurl') && /qn=127(?:&|$)/.test(u)))
  // 每个画质 URL 的 MPD 只输出该档位本身，避免 dash.js 自动切档触发绿屏/卡顿
  const xml = client.buildMpd({ kind: 'ugc', qn: 64, bvid: 'BV1aa', cid: '123', aid: '99' })
  assert.ok(xml.includes('id="v-64"'))
  assert.ok(!xml.includes('id="v-32"') && !xml.includes('id="v-16"'))
})

test('本轮新增：三连/举报/历史稍后再看管理/空间信息与风控文案', () => {
  // 首页首胶囊改为「配置」，顺序调整：动态提到番剧前
  const home = apiMod.home()
  assert.equal(home.class[0].type_name, '配置')
  const ids = home.class.map((c) => c.type_id)
  assert.ok(ids.indexOf('dynamic') < ids.indexOf('bangumi'))
  assert.match(apiMod.mapBiliCode(-101, ''), /「配置」/)
  assert.match(apiMod.mapBiliCode(-401, ''), /风控.*-401/)
  assert.match(apiMod.mapBiliCode(12008, ''), /已经举报过/)
  assert.match(apiMod.mapBiliCode(36204, ''), /已经举报过/)
  assert.match(apiMod.mapBiliCode(36711, ''), /禁止发送弹幕/)

  const posts = []
  const gets = []
  const client = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj; DedeUserID=12345',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url, opts) => {
      const method = (opts && opts.method) || 'GET'
      if (method === 'POST') posts.push({ url, body: String(opts.body || '') })
      else gets.push(String(url))
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { isLogin: true, mid: 12345, wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/web-interface/view')) {
        return { status: 200, json: { code: 0, data: { bvid: 'BV1aa', aid: 99, cid: 123 } } }
      }
      if (url.includes('/x/v3/fav/folder/created/list-all')) {
        return { status: 200, json: { code: 0, data: { list: [{ id: 11, title: '默认', media_count: 1 }, { id: 22, title: '学习', media_count: 2 }] } } }
      }
      if (url.includes('/x/space/wbi/acc/info')) {
        return { status: 200, json: { code: 0, data: { name: 'UP主', face: '//i0.hdslb.com/f.jpg', sign: '签名', level: 5, official: { title: '知名UP' } } } }
      }
      if (url.includes('/x/relation/stat')) {
        return { status: 200, json: { code: 0, data: { follower: 12345, following: 6 } } }
      }
      if (url.includes('/x/relation?')) {
        return { status: 200, json: { code: 0, data: { attribute: 6 } } }
      }
      if (method === 'POST') return { status: 200, json: { code: 0, data: {} } }
      return { status: 200, json: { code: -404 } }
    },
  })
  assert.equal(client.tripleVideo('BV1aa').triple, true)
  const triplePost = posts.find((p) => p.url.includes('/archive/like/triple'))
  assert.ok(triplePost)
  assert.match(triplePost.body, /bvid=BV1aa/)
  assert.match(triplePost.body, /aid=99/)
  assert.match(triplePost.body, /csrf=jj/)

  // 取消收藏会移除所有收藏夹，不再只删第一个
  assert.equal(client.favoriteVideo('BV1aa', 'add', '22').media_id, '22')
  assert.equal(client.favoriteVideo('BV1aa', 'del').favorited, false)
  const delFavPost = posts.filter((p) => p.url.includes('/x/v3/fav/resource/deal')).pop()
  assert.ok(delFavPost)
  assert.match(delFavPost.body, /del_media_ids=11%2C22/)

  assert.equal(client.commentReport('BV1aa', '100', 4).reason, 4)
  const cReport = posts.find((p) => p.url.includes('/x/v2/reply/report'))
  assert.ok(cReport)
  assert.match(cReport.body, /reason=4/)
  assert.match(cReport.body, /oid=99/)
  assert.match(cReport.body, /rpid=100/)

  assert.equal(client.danmakuReport({ cid: 123, dmid: '456', reason: 7 }).reason, 7)
  const dReport = posts.find((p) => p.url.includes('/x/dm/report/add'))
  assert.ok(dReport)
  assert.match(dReport.body, /cid=123/)
  assert.match(dReport.body, /dmid=456/)
  assert.match(dReport.body, /reason=7/)

  assert.equal(client.historyDelete({ kid: 'archive_99' }).kid, 'archive_99')
  assert.equal(client.historyDelete({ bvid: 'BV1aa' }).kid, 'archive_99')
  assert.ok(posts.some((p) => p.url.includes('/x/web-interface/history/delete') && /kid=archive_99/.test(p.body)))
  assert.equal(client.historyClear().ok, true)
  assert.ok(posts.some((p) => p.url.includes('/x/web-interface/history/clear')))
  assert.equal(client.laterDelete({ aid: 99 }).aid, '99')
  assert.ok(posts.some((p) => p.url.includes('/x/v2/history/toview/del') && /aid=99/.test(p.body)))
  assert.equal(client.laterAdd({ bvid: 'BV1aa' }).aid, '99')
  assert.ok(posts.some((p) => p.url.includes('/x/v2/history/toview/add') && /aid=99/.test(p.body)))
  assert.equal(client.laterClear().ok, true)
  assert.ok(posts.some((p) => p.url.includes('/x/v2/history/toview/clear')))

  const sp = client.spaceInfo('12345')
  assert.equal(sp.ok, true)
  assert.equal(sp.name, 'UP主')
  assert.equal(sp.face, 'https://i0.hdslb.com/f.jpg')
  assert.equal(sp.fans, 12345)
  assert.equal(sp.following, 6)
  assert.equal(sp.followed, true)
  assert.ok(gets.some((u) => u.includes('/x/space/wbi/acc/info') && u.includes('mid=12345')))
})

test('历史/稍后再看条目携带删除标识', () => {
  const client = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj; DedeUserID=12345',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/web-interface/history/cursor')) {
        return { status: 200, json: { code: 0, data: { cursor: { max: 0, view_at: 0 }, list: [{ title: '历史视频', cover: 'https://i0.hdslb.com/h.jpg', author_name: 'UP', duration: 100, progress: 10, history: { business: 'archive', oid: 99, bvid: 'BV1his' }, kid: 'archive_99' }] } } }
      }
      if (url.includes('/x/v2/history/toview/web')) {
        return { status: 200, json: { code: 0, data: { count: 1, list: [{ bvid: 'BV1later', aid: 66, title: '稍后再看', pic: 'https://i0.hdslb.com/l.jpg', duration: 120, progress: 30, owner: { name: 'UP' } }] } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const h = client.category('history', 1)
  assert.equal(h.list[0].bili_kid, 'archive_99')
  assert.equal(h.list[0].bili_aid, '99')
  const later = client.category('later', 1)
  assert.equal(later.list[0].bili_aid, '66')
})

// ---------------------------------------------------------------- 2026-12-29 新增：protobuf / 直播弹幕 / 消息中心 / AI 总结

function pbVarint(n) {
  let v = BigInt(n)
  const out = []
  do {
    let b = Number(v & 0x7fn)
    v >>= 7n
    if (v > 0n) b |= 0x80
    out.push(b)
  } while (v > 0n)
  return Buffer.from(out)
}
function pbFieldVarint(field, n) {
  return Buffer.concat([pbVarint(field * 8), pbVarint(n)])
}
function pbFieldString(field, s) {
  const b = Buffer.from(String(s), 'utf8')
  return Buffer.concat([pbVarint(field * 8 + 2), pbVarint(b.length), b])
}
function buildDanmakuElem(e) {
  return Buffer.concat([
    pbFieldVarint(1, e.id || 1),
    pbFieldVarint(2, e.progress || 1234),
    pbFieldVarint(3, e.mode || 1),
    pbFieldVarint(4, e.fontsize || 25),
    pbFieldVarint(5, e.color || 16777215),
    pbFieldString(6, e.midHash || 'abc'),
    pbFieldString(7, e.content || '测试弹幕'),
    pbFieldVarint(8, e.ctime || 1700000000),
    pbFieldVarint(9, e.weight ?? 8),
    pbFieldString(10, e.action || ''),
    pbFieldVarint(11, e.pool || 0),
    pbFieldString(12, e.idStr || '1001'),
  ])
}
function buildDanmakuSeg(elems) {
  return Buffer.concat(elems.map((e) => pbFieldStringRaw(1, buildDanmakuElem(e))))
}
function pbFieldStringRaw(field, buf) {
  return Buffer.concat([pbVarint(field * 8 + 2), pbVarint(buf.length), buf])
}

test('protobuf 弹幕解码：seg.so → XML（权重 / idStr / 模式保留）', () => {
  const proto = require('../bili-danmaku-proto.js')
  const seg = buildDanmakuSeg([
    { id: 1001, progress: 95453, mode: 1, fontsize: 25, color: 16777215, midHash: 'hash', content: '80年代迪厅必放金曲', ctime: 1593092327, weight: 9, idStr: '1001' },
    { id: 1002, progress: 20000, mode: 5, fontsize: 18, color: 255, midHash: 'm2', content: '顶部<弹幕>&', ctime: 1600000000, weight: 3, idStr: '1002' },
  ])
  const elems = proto.decodeSegReply(seg)
  assert.equal(elems.length, 2)
  assert.equal(elems[0].content, '80年代迪厅必放金曲')
  assert.equal(elems[0].progress, 95453)
  assert.equal(elems[0].weight, 9)
  assert.equal(elems[1].mode, 5)
  const xml = proto.toDanmakuXml(elems)
  assert.match(xml, /p="95\.453,1,25,16777215,1593092327,0,hash,1001,9,,1001"/)
  assert.match(xml, /p="20\.000,5,18,255,1600000000,0,m2,1002,3,,1002"/)
  assert.ok(xml.includes('顶部&lt;弹幕&gt;&amp;'))
})

test('danmakuResult 优先 protobuf，失败回退 XML', () => {
  const seg = buildDanmakuSeg([{ idStr: '77', content: 'pb弹幕', progress: 5000, weight: 6 }])
  const client = apiMod.createClient({
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/v2/dm/web/seg.so')) return { status: 200, buffer: seg, text: '' }
      return { status: 200, text: '<?xml version="1.0"?><i><d p="1.0,1,25,16777215,0,0,h,1,5,,1">fallback</d></i>' }
    },
  })
  const r = client.danmakuResult(new URLSearchParams('cid=123&aid=99&duration=100'))
  assert.equal(r.format, 'protobuf')
  assert.equal(r.count, 1)
  assert.ok(r.xml.includes('pb弹幕'))
  assert.ok(r.xml.includes('77,6,,77'))

  const fallback = apiMod.createClient({
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/v2/dm/web/seg.so')) throw new Error('seg down')
      return { status: 200, text: '<?xml version="1.0"?><i><d p="1.0,1,25,16777215,0,0,h,1,5,,1">fallback</d></i>' }
    },
  })
  const r2 = fallback.danmakuResult(new URLSearchParams('cid=456'))
  assert.equal(r2.format, 'xml')
  assert.ok(r2.xml.includes('fallback'))
})

test('直播弹幕协议：包编码 / zlib 解包 / WS 帧解析 / DANMU_MSG 提取', () => {
  const live = require('../bili-live-danmaku.js')
  const json = JSON.stringify({ cmd: 'DANMU_MSG', info: [[0, 1, 25, 16777215, 1700000000000], '直播测试', [100, '观众甲']] })
  const inner = live.encodeLivePacket(5, json, 0)
  const nested = Buffer.concat([inner, live.encodeLivePacket(5, JSON.stringify({ cmd: 'OTHER' }), 0)])
  const compressed = live.encodeLivePacket(5, require('node:zlib').deflateSync(nested), 2)
  const got = []
  live.decodeLivePacketBuffer(compressed, { onJson: (o) => got.push(o) })
  assert.equal(got.length, 2)
  assert.equal(got[0].cmd, 'DANMU_MSG')
  const line = live.extractLiveChatLine(got[0])
  assert.equal(line.text, '直播测试')
  assert.equal(line.uname, '观众甲')
  assert.equal(line.uid, '100')

  // 服务端帧解析：未掩码的单帧 binary
  const payload = compressed
  const frame = Buffer.concat([Buffer.from([0x82, payload.length < 126 ? payload.length : 126]), payload.length < 126 ? Buffer.alloc(0) : Buffer.from([payload.length >> 8, payload.length & 0xff]), payload])
  const parser = live.createWsFrameParser()
  const r = parser.push(frame)
  assert.equal(r.frames.length, 1)
  assert.equal(r.frames[0].opcode, 2)
  assert.equal(r.frames[0].payload.length, payload.length)

  // 客户端帧必须带掩码
  const masked = live.encodeWsFrame(Buffer.from('hi'), 2)
  assert.equal(masked[0] & 0x0f, 2)
  assert.equal((masked[1] & 0x80) !== 0, true)
})

test('官方 AI 总结：登录校验 / WBI 请求 / 摘要提纲归一', () => {
  const calls = []
  const client = apiMod.createClient({
    readCookie: () => '',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: () => ({ status: 200, json: { code: 0, data: {} } }),
  })
  assert.throws(() => client.aiSummary({ bvid: 'BV1aa', cid: '123' }), /登录/)

  const apiClient = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj; DedeUserID=42; buvid3=b3',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      calls.push(url)
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/x/web-interface/view/conclusion/get')) {
        return { status: 200, json: { code: 0, message: '0', data: { code: 0, stid: 'S1', model_result: { result_type: 2, summary: '这是总结', outline: [{ title: '第一段', timestamp: 1, part_outline: [{ timestamp: 10, content: '要点一' }] }], subtitle: [{ part_subtitle: [{ content: 'a', start_timestamp: 0, end_timestamp: 1 }] }] } } } }
      }
      return { status: 200, json: { code: 0, data: {} } }
    },
  })
  const r = apiClient.aiSummary({ id: 'bili:ugc:BV1aa:123:99', bvid: 'BV1aa', cid: '123', aid: '99', up_mid: '42' })
  assert.equal(r.hasSummary, true)
  assert.equal(r.summary, '这是总结')
  assert.equal(r.outline[0].title, '第一段')
  assert.equal(r.outline[0].points[0].timestamp, 10)
  assert.equal(r.subtitleCount, 1)
  const req = calls.find((u) => u.includes('/view/conclusion/get'))
  assert.ok(req && /w_rid=/.test(req) && /cid=123/.test(req) && /up_mid=42/.test(req))
})

test('消息中心：未读数 / 回复列表 / 点赞聚合 / 私信会话', () => {
  const client = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj; DedeUserID=42; buvid3=b3',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url) => {
      if (url.includes('/x/msgfeed/unread')) return { status: 200, json: { code: 0, data: { reply: 2, at: 3, recv_like: 5, sys_msg: 1 } } }
      if (url.includes('/session_svr/v1/session_svr/single_unread')) return { status: 200, json: { code: 0, data: { follow_unread: 4, unfollow_unread: 1 } } }
      if (url.includes('/x/msgfeed/reply')) {
        return { status: 200, json: { code: 0, data: { cursor: { is_end: false, id: 1001, time: 1700000000 }, items: [{ id: 1001, user: { mid: 7, nickname: '小明', avatar: '//i0.hdslb.com/a.jpg' }, item: { business: '视频', type: 'reply', source_content: '你好', target_reply_content: '原评论', title: '标题', uri: 'https://bilibili.com/video/BV1aa' }, reply_time: 1700000000 }] } } }
      }
      if (url.includes('/x/msgfeed/like')) {
        return { status: 200, json: { code: 0, data: { latest: { items: [] }, total: { cursor: { is_end: true, id: 0, time: 0 }, items: [{ id: 2001, users: [{ mid: 8, nickname: '小红', avatar: '//i0.hdslb.com/b.jpg' }, { mid: 9, nickname: '小刚' }], counts: 2, item: { business: '视频', title: '赞了视频', uri: 'https://bilibili.com/video/BV1bb' }, like_time: 1700000001 }] } } } }
      }
      if (url.includes('/session_svr/v1/session_svr/get_sessions')) {
        return { status: 200, json: { code: 0, data: { has_more: 0, session_list: [{ talker_id: 555, session_type: 1, account_info: { name: 'UP主小助手', pic_url: '//i0.hdslb.com/c.jpg' }, last_msg: { msg_type: 1, content: '{"content":"你好"}', timestamp: 1700000002 }, unread_count: 2, is_follow: 1 }] } } }
      }
      if (url.includes('/svr_sync/v1/svr_sync/fetch_session_msgs')) {
        return { status: 200, json: { code: 0, data: { messages: [{ msg_key: 1, sender_uid: 555, receiver_id: 42, msg_type: 1, content: '{"content":"在吗"}', timestamp: 1700000002 }, { msg_key: 2, sender_uid: 42, receiver_id: 555, msg_type: 1, content: '{"content":"在"}', timestamp: 1700000003 }] } } }
      }
      return { status: 200, json: { code: 0, data: {} } }
    },
  })
  const unread = client.messages({ op: 'unread' })
  assert.equal(unread.reply, 2)
  assert.equal(unread.at, 3)
  assert.equal(unread.like, 5)
  assert.equal(unread.chat, 5)

  const reply = client.messages({ op: 'list', kind: 'reply' })
  assert.equal(reply.items.length, 1)
  assert.equal(reply.items[0].user.uname, '小明')
  assert.equal(reply.items[0].content, '你好')
  assert.equal(reply.cursor.end, false)
  assert.equal(reply.hasMore, true)

  const like = client.messages({ op: 'list', kind: 'like' })
  assert.equal(like.items[0].counts, 2)
  assert.equal(like.items[0].content, '赞了视频')

  const chat = client.messages({ op: 'list', kind: 'chat' })
  assert.equal(chat.items.length, 1)
  assert.equal(chat.items[0].name, 'UP主小助手')
  assert.equal(chat.items[0].content, '你好')
  assert.equal(chat.items[0].unread, 2)

  const detail = client.messages({ op: 'chat_detail', talker_id: '555' })
  assert.equal(detail.items.length, 2)
  assert.equal(detail.items[0].mine, false)
  assert.equal(detail.items[1].mine, true)

  const guest = apiMod.createClient({ readCookie: () => '', request: () => ({ status: 200, json: { code: 0 } }) })
  assert.equal(guest.messages({ op: 'unread' }).loggedIn, false)
})

test('直播弹幕认证信息：WBI 签名 + host_list 归一', () => {
  const calls = []
  const client = apiMod.createClient({
    readCookie: () => 'SESSDATA=ok; bili_jct=jj; DedeUserID=42; buvid3=b3',
    readConfig: () => ({ quality: 'auto', commentsSort: 1 }),
    request: (url, opts) => {
      calls.push(url)
      if (url.includes('/x/web-interface/nav')) {
        return { status: 200, json: { code: 0, data: { wbi_img: { img_url: 'https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png', sub_url: 'https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png' } } } }
      }
      if (url.includes('/room/v1/Room/get_info')) return { status: 200, json: { code: 0, data: { room_id: 888, uid: 9 } } }
      if (url.includes('/xlive/web-room/v1/index/getDanmuInfo')) {
        return { status: 200, json: { code: 0, data: { token: 'tok', host_list: [{ host: 'a.chat.bilibili.com', wss_port: 443, ws_port: 2244 }, { host: 'b.chat.bilibili.com', wss_port: 443, ws_port: 2244 }] } } }
      }
      return { status: 200, json: { code: -404 } }
    },
  })
  const info = client.liveDanmuInfo('123')
  assert.equal(info.roomid, '888')
  assert.equal(info.token, 'tok')
  assert.equal(info.hosts.length, 2)
  assert.equal(info.hosts[0].port, 443)
  const danmuUrl = calls.find((u) => u.includes('getDanmuInfo'))
  assert.ok(danmuUrl && /id=888/.test(danmuUrl) && /w_rid=/.test(danmuUrl))
})

test('首页 B 站菜单含消息伪胶囊', () => {
  const ids = apiMod.HOME_CLASSES.map((x) => x.type_id)
  assert.ok(ids.includes(apiMod.ACCOUNT_TID))
  assert.ok(ids.includes(apiMod.MESSAGE_TID))
})

// engine 动作路由存在（uid 为空时直接返回，不发网络请求）
const e = await engine.handle('bili', 'space_info', { mid: '' })
assert.equal(e.ok, false)
passed++
console.log('ok - engine space_info 动作路由')

console.log('\n' + passed + ' tests passed' + (process.exitCode ? ' (with failures)' : ''))