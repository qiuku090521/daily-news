#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""每日简报生成器：抓 RSS + 各平台热榜 -> 调 Gemini 总结 -> 输出静态页面到 docs/"""

import os
import re
import json
import html
import datetime
import pathlib
import concurrent.futures as cf

import feedparser
import requests

BASE = pathlib.Path(__file__).parent
DOCS = BASE / "docs"
DOCS.mkdir(exist_ok=True)

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/131.0 Safari/537.36")

MEME_COUNT = int(os.environ.get("MEME_COUNT", "8"))
INTEREST_COUNT = int(os.environ.get("INTEREST_COUNT", "6"))
NEWS_COUNT = int(os.environ.get("NEWS_COUNT", "4"))

PROMPT = """你在给一个中国高中生做"每日资讯浓缩"。他住校，半个月不回家，只能靠这一页了解外面。
他的兴趣排序是：网络热梗 > 相机摄影（尤其宾得 Pentax）> 电脑硬件DIY > 游戏 > 科技 > 大事。

下面两份原始数据：
A. news —— 各来源的标题与摘要，每条带 group 标签（通用/科技/游戏/摄影）
B. hot  —— 微博/抖音/B站/百度此刻的热榜词条，带平台来源

输出 JSON 对象，结构必须是：
{
  "memes":     [{"word": "热梗原文", "what": "40字内说清它是个啥", "why": "30字内说清为什么在传/笑点在哪", "source": "微博热搜"}],
  "interests": [{"title": "20字内标题", "why": "40字内，为什么他会关心", "tag": "摄影", "source": "来源名", "link": "原文链接"}],
  "news":      [{"title": "20字内标题", "why": "40字内，为什么值得知道", "source": "来源名", "link": "原文链接"}]
}

硬性要求：
1. memes 给 __MEME_COUNT__ 条，这是重点。优先网络梗、游戏圈、二次元、校园、体育、社会奇闻。辟谣、办事流程、政策新规、天气预警这类"实用资讯"不算梗，一律不许放进 memes。
2. interests 给 __INTEREST_COUNT__ 条，从 news 里挑。tag 只能填这四个之一：摄影、硬件、游戏、科技。只要有宾得(Pentax)相关内容，必须至少放一条，tag 写"摄影"，标题里带"宾得"。若宾得当天没消息，就用其他摄影/硬件/游戏内容补。
3. news 给 __NEWS_COUNT__ 条，只放真正重要的国内外大事，宁缺勿滥。
4. 主动剔除：政治敏感、灾难伤亡、未成年人犯罪、色情低俗、明星粉丝骂战。同一件事只留一条。
5. 你看不出含义的热词就跳过，绝对不要瞎编。英文标题要翻成中文，但保留专有名词原文（如 Pentax K-1、RX 7900）。
6. 语气口语化，像同学跟你说话。禁止"据悉""值得关注""引发热议"这类新闻联播腔。
7. news 和 interests 的 link 必须原样沿用输入里的链接，不许自己编。

只输出 JSON 本身，不要解释，不要 markdown 代码块。数据："""

TPL = """<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>今日简报</title>
<style>
:root{color-scheme:light dark}
*{-webkit-tap-highlight-color:transparent}
body{margin:0;background:#f7f7f8;color:#16181c;font:16px/1.65 -apple-system,"Noto Sans CJK SC","PingFang SC",sans-serif}
@media (prefers-color-scheme:dark){body{background:#111214;color:#e6e8eb}}
header{padding:20px 16px 6px;max-width:720px;margin:0 auto}
h1{font-size:19px;margin:0 0 4px;font-weight:700;letter-spacing:.5px}
.date{font-size:15px;opacity:.8;margin-top:2px;font-weight:600;letter-spacing:.3px}
.ts{font-size:12px;opacity:.45;margin-top:2px}
main{padding:6px 12px 48px;max-width:720px;margin:0 auto}
.sec{font-size:12px;font-weight:600;opacity:.5;letter-spacing:1px;margin:22px 4px 8px}
.meme{background:linear-gradient(135deg,rgba(245,166,35,.16),rgba(245,166,35,.06));border-radius:14px;padding:13px 15px;margin:9px 0}
.meme b{display:block;font-size:16px;line-height:1.4;margin-bottom:5px}
.meme .what{font-size:14px;opacity:.9;margin:0}
.meme .why{font-size:12.5px;opacity:.62;margin:5px 0 0}
.meme .src{font-size:11px;opacity:.4;margin-top:7px}
.card{background:rgba(127,127,127,.10);border-radius:12px;padding:13px 15px;margin:9px 0}
.card h2{font-size:15.5px;margin:0 0 5px;line-height:1.45;font-weight:600}
.card h2 a{color:inherit;text-decoration:none}
.card h2 a:active{opacity:.55}
.card p{margin:0;font-size:13px;opacity:.7}
.meta{font-size:11px;opacity:.45;margin-top:7px}
.pill{display:inline-block;padding:1px 7px;border-radius:20px;background:rgba(90,140,255,.18);font-size:10.5px;margin-right:6px}
.pill.ph{background:rgba(255,120,180,.20)}
.pill.hw{background:rgba(120,200,140,.20)}
.pill.gm{background:rgba(160,130,255,.20)}
.pill.tk{background:rgba(120,170,255,.20)}
.wxentry{display:flex;align-items:center;justify-content:space-between;gap:10px;background:linear-gradient(135deg,rgba(90,140,255,.15),rgba(90,140,255,.05));border-radius:14px;padding:13px 15px;margin:12px 0 4px;text-decoration:none;color:inherit}
.wxentry .wl{font-size:14.5px;line-height:1.45}
.wxentry .wr{font-size:12px;opacity:.5;white-space:nowrap}
.wxentry.radio{background:linear-gradient(135deg,rgba(255,150,80,.16),rgba(255,150,80,.05));margin:8px 0 4px}
</style>
</head>
<body>
<header><h1>今日简报</h1><div class="date">__DATE__</div><div class="ts">__TIME__ 更新</div></header>
<main>
<a class="wxentry" href="weather.html?d=__DATEKEY__">__WXBRIEF__</a>
<a class="wxentry radio" href="qiku://radio"><span class="wl">广播 · 央广 7 个台直播</span><span class="wr">收听 ›</span></a>
__BODY__
</main>
</body>
</html>
"""

PILL = {"摄影": "ph", "硬件": "hw", "游戏": "gm", "科技": "tk"}


def strip_tags(s):
    return re.sub(r"<[^>]+>", "", s or "").replace("\n", " ").strip()


def get_json(url, timeout=15):
    r = requests.get(url, headers={"User-Agent": UA}, timeout=timeout)
    r.raise_for_status()
    return r.json()


def hot_douyin():
    d = get_json("https://www.iesdouyin.com/web/api/v2/hotsearch/billboard/word/")
    return [w.get("word", "").strip() for w in d.get("word_list", [])][:12]


def hot_bili():
    d = get_json("https://api.bilibili.com/x/web-interface/search/square?limit=30")
    lst = d.get("data", {}).get("trending", {}).get("list", [])
    return [(x.get("show_name") or x.get("keyword") or "").strip() for x in lst][:12]


def hot_weibo():
    d = get_json("https://api.codelife.cc/api/top/list?lang=cn&id=KqndgxeLl9")
    return [x.get("title", "").strip() for x in d.get("data", [])][:12]


def hot_baidu():
    d = get_json("https://top.baidu.com/api/board?platform=wise&tab=realtime")
    out = []

    def walk(node):
        if isinstance(node, dict):
            w = node.get("word") or node.get("query")
            if isinstance(w, str) and w.strip():
                out.append(w.strip())
            for v in node.values():
                walk(v)
        elif isinstance(node, list):
            for v in node:
                walk(v)

    walk(d)
    return out[:12]


HOT_SOURCES = [
    ("抖音热榜", hot_douyin),
    ("B站热搜", hot_bili),
    ("微博热搜", hot_weibo),
    ("百度热搜", hot_baidu),
]


def gather_hot():
    seen, out = set(), []
    for name, fn in HOT_SOURCES:
        try:
            kept = 0
            for w in fn():
                key = re.sub(r"\s+", "", w).lower()
                if len(key) < 2 or key in seen:
                    continue
                seen.add(key)
                out.append({"source": name, "word": w})
                kept += 1
            print("[hot] %-10s %d" % (name, kept))
        except Exception as ex:
            print("[hot] %-10s FAIL %s" % (name, str(ex)[:70]))
    return out


def load_feeds():
    """支持 # group: 名字 分组；普通 # 注释与空行忽略。"""
    path = BASE / "feeds.txt"
    if not path.exists():
        raise SystemExit("缺少 feeds.txt")
    group, feeds = "通用", []
    for line in path.read_text(encoding="utf-8").splitlines():
        s = line.strip()
        if not s:
            continue
        if s.startswith("#"):
            m = re.match(r"#\s*group\s*[:：]\s*(\S+)", s)
            if m:
                group = m.group(1)
            continue
        feeds.append({"group": group, "url": s})
    return feeds


def fetch_feed(url, timeout=15):
    """自己发请求再解析，避免 feedparser 无超时把任务吊死。"""
    r = requests.get(url, headers={"User-Agent": UA}, timeout=timeout)
    r.raise_for_status()
    return feedparser.parse(r.content)


def gather_news(feeds, per_feed=5, limit=45):
    results = {}

    def one(f):
        try:
            d = fetch_feed(f["url"])
            source = strip_tags(d.feed.get("title") or f["url"])
            out = []
            for e in d.entries[:per_feed]:
                title = strip_tags(e.get("title", ""))
                if not title:
                    continue
                out.append({
                    "group": f["group"],
                    "title": title,
                    "link": e.get("link", ""),
                    "summary": strip_tags(e.get("summary", ""))[:240],
                    "source": source,
                })
            print("[ok]  %-8s %-48s %d" % (f["group"], f["url"][:48], len(out)))
            return out
        except Exception as ex:
            print("[skip] %-8s %-40s %s" % (f["group"], f["url"][:40], str(ex)[:60]))
            return []

    with cf.ThreadPoolExecutor(max_workers=6) as ex:
        for f, out in zip(feeds, ex.map(one, feeds)):
            results[f["url"]] = out

    items = []
    for f in feeds:  # 保持 feeds.txt 里的顺序
        items.extend(results.get(f["url"], []))
    return items[:limit]


def list_models(key):
    try:
        r = requests.get(
            "https://generativelanguage.googleapis.com/v1beta/models?key=%s&pageSize=200" % key,
            timeout=30,
        )
        names = [
            m["name"].split("/")[-1]
            for m in r.json().get("models", [])
            if "flash" in m["name"]
            and "generateContent" in m.get("supportedGenerationMethods", [])
        ]
        print("[可用 flash 模型] " + ", ".join(sorted(names)))
    except Exception as ex:
        print("[列模型失败] %s" % ex)


def close_json(s):
    """把被截断的 JSON 补齐括号，尽量救回来。"""
    stack, in_str, esc = [], False, False
    for ch in s:
        if in_str:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == '"':
                in_str = False
        else:
            if ch == '"':
                in_str = True
            elif ch in "{[":
                stack.append("}" if ch == "{" else "]")
            elif ch in "}]":
                if stack:
                    stack.pop()
    out = s + ('"' if in_str else "")
    out = re.sub(r",\s*$", "", out.rstrip())
    return out + "".join(reversed(stack))


def salvage_objects(text):
    """从残缺文本里逐个抠出完整的小对象（不管外层括号是否配对）。"""
    found, stack, in_str, esc = [], [], False, False
    for i, ch in enumerate(text):
        if in_str:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == '"':
                in_str = False
            continue
        if ch == '"':
            in_str = True
        elif ch == "{":
            stack.append(i)
        elif ch == "}" and stack:
            start = stack.pop()
            seg = text[start:i + 1]
            try:
                obj = json.loads(seg)
            except Exception:
                continue
            if isinstance(obj, dict):
                found.append(obj)
    memes = [o for o in found if "word" in o]
    news = [o for o in found if "title" in o or "link" in o]
    return {"memes": memes, "interests": [], "news": news}


def normalize(data):
    """保证三个字段都存在且是列表，缺了也不炸。"""
    if isinstance(data, list):
        data = {
            "memes": [d for d in data if isinstance(d, dict) and d.get("kind") == "meme"],
            "interests": [],
            "news": [d for d in data if isinstance(d, dict) and d.get("kind") != "meme"],
        }
    if not isinstance(data, dict):
        data = {}
    for k in ("memes", "interests", "news"):
        if not isinstance(data.get(k), list):
            data[k] = []
    return data


def parse_result(text):
    text = text.strip()
    if text.startswith("```"):
        text = re.sub(r"^```[a-zA-Z]*\s*|\s*```$", "", text)
    try:
        return normalize(json.loads(text))
    except Exception:
        print("[JSON 截断或破损，尝试补全]")
    try:
        return normalize(json.loads(close_json(text)))
    except Exception:
        print("[补全失败，改为逐条抢救]")
    data = salvage_objects(text)
    print("[抢救结果] memes=%d news=%d" % (len(data["memes"]), len(data["news"])))
    if not data["memes"] and not data["news"]:
        print("[前 300 字] " + text[:300])
        raise SystemExit("模型返回无法解析")
    return normalize(data)


def summarize(payload_data, key, model):
    prompt = (
        PROMPT.replace("__MEME_COUNT__", str(MEME_COUNT))
        .replace("__INTEREST_COUNT__", str(INTEREST_COUNT))
        .replace("__NEWS_COUNT__", str(NEWS_COUNT))
    )
    text_part = prompt + json.dumps(payload_data, ensure_ascii=False)
    url = "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent?key=%s" % (
        model, key,
    )

    configs = [
        {"responseMimeType": "application/json", "temperature": 0.6, "maxOutputTokens": 8192},
        {"temperature": 0.6, "maxOutputTokens": 8192},
        {},
    ]
    r = None
    for i, cfg in enumerate(configs, 1):
        body = {"contents": [{"parts": [{"text": text_part}]}]}
        if cfg:
            body["generationConfig"] = cfg
        try:
            r = requests.post(url, json=body, timeout=120)
        except Exception as ex:
            print("[第%d次请求异常] %s" % (i, ex))
            continue
        if r.ok:
            if i > 1:
                print("[降级成功] 第 %d 套配置可用" % i)
            break
        print("[第%d次 %d] %s" % (i, r.status_code, r.text[:700]))
        if r.status_code == 404:
            list_models(key)
            break
        if r.status_code in (400, 422):
            continue
        break

    if r is None or not r.ok:
        raise SystemExit("调用 Gemini 失败，原因见上面打印的响应体")

    node = r.json()["candidates"][0]
    reason = node.get("finishReason", "")
    if reason and reason != "STOP":
        print("[注意] 模型结束原因: %s（可能是输出被截断）" % reason)
    text = node["content"]["parts"][0]["text"]
    return parse_result(text)


def render_meme(m):
    return (
        '<div class="meme"><b>%s</b><p class="what">%s</p>'
        '<p class="why">%s</p><div class="src">%s</div></div>'
        % (
            html.escape(m.get("word", "")),
            html.escape(m.get("what", "")),
            html.escape(m.get("why", "")),
            html.escape(m.get("source", "")),
        )
    )


def render_card(n, tag=None):
    title = html.escape(n.get("title", ""))
    link = (n.get("link") or "").strip()
    if link.startswith("http"):
        head = '<h2><a href="%s" target="_blank" rel="noopener">%s</a></h2>' % (
            html.escape(link, quote=True), title,
        )
    else:
        head = "<h2>%s</h2>" % title

    meta = ""
    if tag:
        cls = PILL.get(tag, "tk")
        meta += '<span class="pill %s">%s</span>' % (cls, html.escape(tag))
    meta += html.escape(n.get("source", ""))

    return '<div class="card">%s<p>%s</p><div class="meta">%s</div></div>' % (
        head, html.escape(n.get("why", "")), meta,
    )


def render(data, path, wx=None):
    if isinstance(data, dict):
        memes = data.get("memes") or []
        interests = data.get("interests") or []
        news = data.get("news") or []
    else:  # 兼容旧格式
        memes = [{"word": d.get("text", ""), "what": "", "why": ""}
                 for d in data if d.get("kind") == "meme"]
        interests, news = [], [d for d in data if d.get("kind") != "meme"]

    parts = []
    if memes:
        parts.append('<div class="sec">🔥 今日热梗</div>')
        parts.extend(render_meme(m) for m in memes)
    if interests:
        parts.append('<div class="sec">🎯 你的兴趣</div>')
        parts.extend(render_card(n, n.get("tag")) for n in interests)
    if news:
        parts.append('<div class="sec">📰 顺手知道</div>')
        parts.extend(render_card(n) for n in news)

    now = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8)))
    weekday = "周" + "一二三四五六日"[now.weekday()]
    date_text = "%d年%d月%d日 %s" % (now.year, now.month, now.day, weekday)

    if wx:
        t = wx["current"]
        today = wx["days"][0]
        brief = ('<span class="wl">%s %s · %d°~%d° · %s</span>'
                 '<span class="wr">天气详情 ›</span>'
                 % (t["icon"], html.escape(wx["city"]), round(today["tmax"]),
                    round(today["tmin"]), html.escape(t["text"])))
    else:
        brief = '<span class="wl">天气</span><span class="wr">查看 ›</span>'

    out = (TPL.replace("__DATE__", date_text)
              .replace("__TIME__", now.strftime("%H:%M"))
              .replace("__DATEKEY__", now.strftime("%Y%m%d%H"))
              .replace("__WXBRIEF__", brief)
              .replace("__BODY__", "\n".join(parts)))
    path.write_text(out, encoding="utf-8")


WMO = {
    0: ("晴", "☀️"), 1: ("晴间多云", "🌤"), 2: ("多云", "⛅"), 3: ("阴", "☁️"),
    45: ("雾", "☁️"), 48: ("雾凇", "☁️"),
    51: ("小毛雨", "🌦"), 53: ("毛毛雨", "🌦"), 55: ("大毛雨", "🌧"),
    56: ("冻毛雨", "🌧"), 57: ("强冻毛雨", "🌧"),
    61: ("小雨", "🌦"), 63: ("中雨", "🌧"), 65: ("大雨", "🌧"),
    66: ("冻雨", "🌧"), 67: ("强冻雨", "🌧"),
    71: ("小雪", "🌨"), 73: ("中雪", "🌨"), 75: ("大雪", "❄️"), 77: ("雪粒", "🌨"),
    80: ("阵雨", "🌦"), 81: ("强阵雨", "🌧"), 82: ("暴雨", "⛈"),
    85: ("阵雪", "🌨"), 86: ("强阵雪", "❄️"),
    95: ("雷阵雨", "⛈"), 96: ("雷雨冰雹", "⛈"), 99: ("强雷雨冰雹", "⛈"),
}


def wmo(code):
    return WMO.get(code, ("未知", "🌡"))


def cn_aqi(pm):
    """按中国标准用 PM2.5 浓度近似换算 AQI（24 小时均值口径）。"""
    if pm is None:
        return None
    for cl, ch, il, ih in [(0, 35, 0, 50), (35, 75, 50, 100), (75, 115, 100, 150),
                           (115, 150, 150, 200), (150, 250, 200, 300),
                           (250, 350, 300, 400), (350, 500, 400, 500)]:
        if pm <= ch:
            return int(round((ih - il) / (ch - cl) * (pm - cl) + il))
    return 500


def aqi_level(a):
    if a is None:
        return "—", ""
    for lim, name, cls in [(50, "优", "aq1"), (100, "良", "aq2"),
                           (150, "轻度污染", "aq3"), (200, "中度污染", "aq4"),
                           (300, "重度污染", "aq5")]:
        if a <= lim:
            return name, cls
    return "严重污染", "aq6"


def fetch_weather(name="涞源县", lat=39.35965, lon=114.69145):
    """取未来 6 天日级 + 逐小时 + 当前天气 + 空气质量。失败返回 None。"""
    try:
        w = requests.get("https://api.open-meteo.com/v1/forecast", params={
            "latitude": lat, "longitude": lon,
            "daily": "weather_code,temperature_2m_max,temperature_2m_min,"
                     "precipitation_probability_max,wind_speed_10m_max,sunrise,sunset",
            "hourly": "temperature_2m,apparent_temperature,relative_humidity_2m,"
                      "precipitation_probability,wind_speed_10m,weather_code",
            "current": "temperature_2m,apparent_temperature,relative_humidity_2m,"
                       "wind_speed_10m,weather_code",
            "timezone": "Asia/Shanghai", "forecast_days": 6,
            "wind_speed_unit": "ms",
        }, headers={"User-Agent": UA}, timeout=20).json()
        a = requests.get("https://air-quality-api.open-meteo.com/v1/air-quality", params={
            "latitude": lat, "longitude": lon,
            "hourly": "pm2_5,pm10",
            "current": "pm2_5,pm10",
            "timezone": "Asia/Shanghai", "forecast_days": 3,
        }, headers={"User-Agent": UA}, timeout=20).json()
    except Exception as e:
        print("[天气] 获取失败: %s" % e)
        return None

    d, h = w["daily"], w["hourly"]
    days = []
    for i, day in enumerate(d["time"]):
        code = d["weather_code"][i]
        text, icon = wmo(code)
        days.append({
            "date": day, "code": code, "text": text, "icon": icon,
            "tmax": d["temperature_2m_max"][i], "tmin": d["temperature_2m_min"][i],
            "pop": d["precipitation_probability_max"][i],
            "wind": d["wind_speed_10m_max"][i],
            "sunrise": (d["sunrise"][i] or "")[-5:], "sunset": (d["sunset"][i] or "")[-5:],
        })

    hours = []
    for i, t in enumerate(h["time"]):
        hours.append({
            "t": t, "temp": h["temperature_2m"][i], "feel": h["apparent_temperature"][i],
            "rh": h["relative_humidity_2m"][i], "pop": h["precipitation_probability"][i],
            "wind": h["wind_speed_10m"][i], "code": h["weather_code"][i],
        })

    ch = (a or {}).get("current") or {}
    pm25 = ch.get("pm2_5")
    pm10 = ch.get("pm10")
    aqi = cn_aqi(pm25)
    lvl, cls = aqi_level(aqi)

    cur = (w.get("current") or {})
    ctext, cicon = wmo(cur.get("weather_code"))
    return {
        "city": name, "lat": lat, "lon": lon,
        "current": {
            "temp": cur.get("temperature_2m"), "feel": cur.get("apparent_temperature"),
            "rh": cur.get("relative_humidity_2m"), "wind": cur.get("wind_speed_10m"),
            "text": ctext, "icon": cicon,
        },
        "days": days, "hours": hours,
        "air": {"aqi": aqi, "level": lvl, "cls": cls, "pm25": pm25, "pm10": pm10},
    }


def _wx_air_html(air):
    a = air or {}
    return (
        '<div class="aqbig"><b class="%s">%s</b><span>%s</span></div>'
        '<div class="aqgrid"><div><i>PM2.5</i><b>%.0f</b><small>μg/m³</small></div>'
        '<div><i>PM10</i><b>%.0f</b><small>μg/m³</small></div></div>'
        '<p class="note">AQI 按中国标准由 PM2.5 浓度换算，仅供参考</p>'
        % (a.get("cls", ""), a.get("aqi") if a.get("aqi") is not None else "—",
           a.get("level", "—"), a.get("pm25") or 0, a.get("pm10") or 0)
    )


def _wx_days_html(days):
    out = []
    wd = "一二三四五六日"
    for i, d in enumerate(days[:5]):
        dt = datetime.date.fromisoformat(d["date"])
        label = "今天" if i == 0 else ("明天" if i == 1 else "周" + wd[dt.weekday()])
        out.append(
            '<div class="drow"><div class="dlab">%s<small>%d/%d</small></div>'
            '<div class="dico">%s</div><div class="dtxt">%s</div>'
            '<div class="dpop">%s</div>'
            '<div class="dtemp"><b>%d°</b><span>%d°</span></div></div>'
            % (label, dt.month, dt.day, d["icon"], d["text"],
               ("💧%d%%" % d["pop"]) if d["pop"] is not None and d["pop"] >= 20 else "",
               round(d["tmax"]), round(d["tmin"]))
        )
    if days:
        out.append('<div class="sunline">日出 %s · 日落 %s</div>'
                   % (days[0]["sunrise"] or "--:--", days[0]["sunset"] or "--:--"))
    return "".join(out)


def _wx_hours_html(hours):
    """今天剩余小时 + 明天全天。"""
    now = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).replace(minute=0, second=0, microsecond=0)
    today_key = now.strftime("%Y-%m-%d")
    tomorrow_key = (now + datetime.timedelta(days=1)).strftime("%Y-%m-%d")
    blocks = []
    for title, key, start in [("今天", today_key, now.strftime("%Y-%m-%dT%H:00")),
                              ("明天", tomorrow_key, None)]:
        items = []
        for h in hours:
            if not h["t"].startswith(key):
                continue
            if start and h["t"] < start:
                continue
            hour = h["t"][11:13]
            items.append(
                '<div class="hcell"><i>%s</i><div class="hico">%s</div>'
                '<b>%d°</b><span class="hfeel">体感%d°</span>'
                '<span class="hwind">风%.1f</span><span class="hpop">%s</span></div>'
                % (hour, wmo(h["code"])[1], round(h["temp"]), round(h["feel"]),
                   h["wind"] or 0,
                   ("💧%d%%" % h["pop"]) if h["pop"] is not None and h["pop"] >= 20 else "—")
            )
        if items:
            blocks.append('<div class="hgroup"><div class="hlabel">%s</div>'
                          '<div class="hscroll">%s</div></div>' % (title, "".join(items)))
    return "".join(blocks)


def _wx_current_html(wx):
    c = wx["current"]
    today = wx["days"][0]
    return (
        '<div class="nowicon">%s</div>'
        '<div class="nowtemp">%d<span>°</span></div>'
        '<div class="nowtext">%s · 体感 %d°</div>'
        '<div class="nowmeta">最高 %d° / 最低 %d° · 湿度 %d%% · 风 %0.1f m/s</div>'
        % (c["icon"], round(c["temp"]), c["text"], round(c["feel"]),
           round(today["tmax"]), round(today["tmin"]),
           c["rh"] or 0, c["wind"] or 0)
    )


WTPL = """<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>天气 · __CITY__</title>
<style>
:root{color-scheme:light dark}
*{-webkit-tap-highlight-color:transparent}
body{margin:0;background:#f7f7f8;color:#16181c;font:16px/1.65 -apple-system,"Noto Sans CJK SC","PingFang SC",sans-serif}
@media (prefers-color-scheme:dark){body{background:#111214;color:#e6e8eb}}
a{color:inherit;text-decoration:none}
header{padding:18px 16px 4px;max-width:720px;margin:0 auto}
.back{font-size:13px;opacity:.5;display:inline-block;margin-bottom:10px}
h1{font-size:19px;margin:0 0 3px;font-weight:700;letter-spacing:.5px}
.city{font-size:15px;opacity:.8;font-weight:600}
.ts{font-size:12px;opacity:.45;margin-top:3px}
main{padding:6px 12px 48px;max-width:720px;margin:0 auto}
.hero{background:linear-gradient(135deg,rgba(90,140,255,.16),rgba(90,140,255,.05));border-radius:16px;padding:18px 16px 16px;margin:12px 0 6px}
.nowicon{font-size:34px;line-height:1}
.nowtemp{font-size:56px;font-weight:200;line-height:1.05;letter-spacing:-2px}
.nowtemp span{font-size:24px;vertical-align:super;opacity:.5;margin-left:-2px}
.nowtext{font-size:15px;opacity:.85;margin-top:2px}
.nowmeta{font-size:12px;opacity:.55;margin-top:6px}
.sec{font-size:12px;font-weight:600;opacity:.5;letter-spacing:1px;margin:22px 4px 8px}
.drow{display:flex;align-items:center;gap:8px;background:rgba(127,127,127,.10);border-radius:12px;padding:11px 14px;margin:8px 0}
.dlab{width:56px;font-size:14px;font-weight:600}
.dlab small{display:block;font-size:10.5px;opacity:.45;font-weight:400}
.dico{width:26px;font-size:18px;text-align:center}
.dtxt{flex:1;font-size:13.5px;opacity:.8}
.dpop{font-size:11px;opacity:.5;margin-right:2px}
.dtemp{width:76px;text-align:right;font-size:14px}
.dtemp b{font-weight:600}
.dtemp span{opacity:.5;margin-left:6px}
.sunline{font-size:11.5px;opacity:.45;margin:8px 6px 0}
.hgroup{margin:10px 0 4px}
.hlabel{font-size:12px;opacity:.55;margin:0 4px 6px}
.hscroll{display:flex;gap:8px;overflow-x:auto;padding:2px 2px 6px;-webkit-overflow-scrolling:touch}
.hcell{flex:0 0 62px;background:rgba(127,127,127,.10);border-radius:12px;padding:9px 6px;text-align:center}
.hcell i{font-style:normal;font-size:11px;opacity:.55}
.hico{font-size:16px;margin:3px 0}
.hcell b{display:block;font-size:14.5px}
.hfeel{display:block;font-size:10px;opacity:.5}
.hwind{display:block;font-size:10px;opacity:.45}
.hpop{display:block;font-size:10px;opacity:.6;color:#3b82f6}
.aqbig{display:flex;align-items:baseline;gap:10px;margin-bottom:10px}
.aqbig b{font-size:34px;font-weight:300;line-height:1}
.aqbig span{font-size:14px;opacity:.7}
.aqgrid{display:flex;gap:10px}
.aqgrid>div{flex:1;background:rgba(127,127,127,.10);border-radius:12px;padding:11px 12px}
.aqgrid i{font-style:normal;display:block;font-size:11px;opacity:.5}
.aqgrid b{font-size:20px;font-weight:500}
.aqgrid small{font-size:10.5px;opacity:.45;margin-left:3px}
.aq1{color:#16a34a}.aq2{color:#ca8a04}.aq3{color:#ea580c}.aq4{color:#dc2626}.aq5{color:#9333ea}.aq6{color:#7f1d1d}
.note{font-size:11px;opacity:.4;margin:10px 2px 0}
.switch{display:flex;gap:8px;flex-wrap:wrap;margin:8px 0 0}
.switch button{border:0;background:rgba(127,127,127,.12);color:inherit;font:13px/1 inherit;padding:8px 12px;border-radius:20px}
.switch button.on{background:rgba(90,140,255,.2);font-weight:600}
#find{flex:1;min-width:120px;border:0;background:rgba(127,127,127,.12);color:inherit;font:13px inherit;padding:8px 12px;border-radius:20px}
</style>
</head>
<body>
<header>
  <a class="back" href="index.html?d=__DATEKEY__">‹ 返回今日简报</a>
  <h1>天气</h1>
  <div class="city" id="cityname">__CITY__</div>
  <div class="ts">__UPDATED__ 数据 · 打开时会自动刷新</div>
</header>
<main>
  <div class="hero" id="cur">__CUR__</div>

  <div class="sec">未来 5 天</div>
  <div id="days">__DAYS__</div>

  <div class="sec">逐小时 · 今天与明天</div>
  <div id="hours">__HOURS__</div>

  <div class="sec">空气质量</div>
  <div class="card" id="air" style="background:rgba(127,127,127,.10);border-radius:14px;padding:16px">__AIR__</div>

  <div class="sec">切换地区</div>
  <div class="switch">
    <button data-name="涞源县" data-lat="39.35965" data-lon="114.69145">涞源县</button>
    <button data-name="保定" data-lat="38.8740" data-lon="115.4646">保定</button>
    <button data-name="北京" data-lat="39.9042" data-lon="116.4074">北京</button>
    <button data-name="石家庄" data-lat="38.0428" data-lon="114.5149">石家庄</button>
  </div>
  <div class="switch" style="margin-top:8px">
    <input id="find" placeholder="搜其他城市，回车确认">
  </div>
</main>
<script>
window.WX = __WXJSON__;

var DEF = {name:"__CITY__", lat:__LAT__, lon:__LON__};
var loc = DEF;
try { var s = localStorage.getItem("wxloc"); if (s) loc = JSON.parse(s); } catch(e) {}

var WMO = {0:["晴","☀️"],1:["晴间多云","🌤"],2:["多云","⛅"],3:["阴","☁️"],45:["雾","☁️"],48:["雾凇","☁️"],
51:["小毛雨","🌦"],53:["毛毛雨","🌦"],55:["大毛雨","🌧"],56:["冻毛雨","🌧"],57:["强冻毛雨","🌧"],
61:["小雨","🌦"],63:["中雨","🌧"],65:["大雨","🌧"],66:["冻雨","🌧"],67:["强冻雨","🌧"],
71:["小雪","🌨"],73:["中雪","🌨"],75:["大雪","❄️"],77:["雪粒","🌨"],80:["阵雨","🌦"],81:["强阵雨","🌧"],
82:["暴雨","⛈"],85:["阵雪","🌨"],86:["强阵雪","❄️"],95:["雷阵雨","⛈"],96:["雷雨冰雹","⛈"],99:["强雷雨冰雹","⛈"]};
function wmo(c){ var x = WMO[c]; return x || ["未知","🌡"]; }

function cnAqi(pm){
  if (pm === null || pm === undefined) return null;
  var bp = [[0,35,0,50],[35,75,50,100],[75,115,100,150],[115,150,150,200],[150,250,200,300],[250,350,300,400],[350,500,400,500]];
  for (var i=0;i<bp.length;i++){ var b=bp[i]; if (pm <= b[1]) return Math.round((b[3]-b[2])/(b[1]-b[0])*(pm-b[0])+b[2]); }
  return 500;
}
function aqiLv(a){
  if (a === null) return ["—",""];
  if (a<=50) return ["优","aq1"]; if (a<=100) return ["良","aq2"];
  if (a<=150) return ["轻度污染","aq3"]; if (a<=200) return ["中度污染","aq4"];
  if (a<=300) return ["重度污染","aq5"]; return ["严重污染","aq6"];
}
function r0(x){ return Math.round(x); }
function pad(n){ return n<10 ? "0"+n : ""+n; }
function nextDay(s){
  var y = +s.slice(0,4), m = +s.slice(5,7), d = +s.slice(8,10);
  var dt = new Date(y, m-1, d); dt.setDate(dt.getDate()+1);
  return dt.getFullYear()+"-"+pad(dt.getMonth()+1)+"-"+pad(dt.getDate());
}

function render(w, air){
  var d = w.daily, h = w.hourly, c = w.current;
  var cd = wmo(c.weather_code);
  document.getElementById("cityname").textContent = loc.name;
  document.getElementById("cur").innerHTML =
    '<div class="nowicon">'+cd[1]+'</div>'+
    '<div class="nowtemp">'+r0(c.temperature_2m)+'<span>°</span></div>'+
    '<div class="nowtext">'+cd[0]+' · 体感 '+r0(c.apparent_temperature)+'°</div>'+
    '<div class="nowmeta">最高 '+r0(d.temperature_2m_max[0])+'° / 最低 '+r0(d.temperature_2m_min[0])+
    '° · 湿度 '+r0(c.relative_humidity_2m)+'% · 风 '+c.wind_speed_10m.toFixed(1)+' m/s</div>';

  var wd = ["周一","周二","周三","周四","周五","周六","周日"];
  var html = "";
  for (var i=0;i<5 && i<d.time.length;i++){
    var dt = new Date(d.time[i]+"T00:00:00");
    var lab = i===0 ? "今天" : (i===1 ? "明天" : wd[(dt.getDay()+6)%7]);
    var ic = wmo(d.weather_code[i]);
    var pop = d.precipitation_probability_max[i];
    html += '<div class="drow"><div class="dlab">'+lab+'<small>'+(dt.getMonth()+1)+'/'+dt.getDate()+'</small></div>'+
      '<div class="dico">'+ic[1]+'</div><div class="dtxt">'+ic[0]+'</div>'+
      '<div class="dpop">'+(pop>=20 ? '💧'+pop+'%' : '')+'</div>'+
      '<div class="dtemp"><b>'+r0(d.temperature_2m_max[i])+'°</b><span>'+r0(d.temperature_2m_min[i])+'°</span></div></div>';
  }
  if (d.sunrise && d.sunrise[0]) {
    html += '<div class="sunline">日出 '+d.sunrise[0].slice(11,16)+' · 日落 '+d.sunset[0].slice(11,16)+'</div>';
  }
  document.getElementById("days").innerHTML = html;

  var ct = (c && c.time) ? c.time : "";
  var tk = ct ? ct.slice(0,10) : "";
  var mk = tk ? nextDay(tk) : "";
  var curHour = ct ? ct.slice(0,13) + ":00" : "";
  var blocks = "";
  [[ "今天", tk, curHour ], [ "明天", mk, null ]].forEach(function(g){
    var cells = "";
    for (var i=0;i<h.time.length;i++){
      var t = h.time[i];
      if (t.indexOf(g[1])!==0) continue;
      if (g[2] && t < g[2]) continue;
      var ic = wmo(h.weather_code[i]);
      var pop = h.precipitation_probability[i];
      cells += '<div class="hcell"><i>'+t.substr(11,2)+'</i><div class="hico">'+ic[1]+'</div>'+
        '<b>'+r0(h.temperature_2m[i])+'°</b><span class="hfeel">体感'+r0(h.apparent_temperature[i])+'°</span>'+
        '<span class="hwind">风'+h.wind_speed_10m[i].toFixed(1)+'</span>'+
        '<span class="hpop">'+(pop>=20 ? '💧'+pop+'%' : '—')+'</span></div>';
    }
    if (cells) blocks += '<div class="hgroup"><div class="hlabel">'+g[0]+'</div><div class="hscroll">'+cells+'</div></div>';
  });
  document.getElementById("hours").innerHTML = blocks;

  if (air && air.current){
    var pm25 = air.current.pm2_5, pm10 = air.current.pm10;
    var a = cnAqi(pm25), lv = aqiLv(a);
    document.getElementById("air").innerHTML =
      '<div class="aqbig"><b class="'+lv[1]+'">'+(a===null?'—':a)+'</b><span>'+lv[0]+'</span></div>'+
      '<div class="aqgrid"><div><i>PM2.5</i><b>'+r0(pm25)+'</b><small>μg/m³</small></div>'+
      '<div><i>PM10</i><b>'+r0(pm10)+'</b><small>μg/m³</small></div></div>'+
      '<p class="note">AQI 按中国标准由 PM2.5 浓度换算，仅供参考</p>';
  }
  var btns = document.querySelectorAll(".switch button");
  for (var i=0;i<btns.length;i++){
    btns[i].className = (btns[i].dataset.name === loc.name) ? "on" : "";
  }
}

function load(){
  var q = "latitude="+loc.lat+"&longitude="+loc.lon+"&timezone=Asia%2FShanghai&wind_speed_unit=ms";
  var u1 = "https://api.open-meteo.com/v1/forecast?"+q+
    "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,wind_speed_10m_max,sunrise,sunset"+
    "&hourly=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation_probability,wind_speed_10m,weather_code"+
    "&current=temperature_2m,apparent_temperature,relative_humidity_2m,wind_speed_10m,weather_code&forecast_days=6";
  var u2 = "https://air-quality-api.open-meteo.com/v1/air-quality?"+q+
    "&hourly=pm2_5,pm10&current=pm2_5,pm10&forecast_days=3";
  Promise.all([
    fetch(u1).then(function(r){return r.json();}),
    fetch(u2).then(function(r){return r.json();}).catch(function(){return null;})
  ]).then(function(res){ render(res[0], res[1]); }).catch(function(){});
}

var btns = document.querySelectorAll(".switch button[data-lat]");
for (var i=0;i<btns.length;i++){
  btns[i].onclick = function(){
    loc = {name:this.dataset.name, lat:parseFloat(this.dataset.lat), lon:parseFloat(this.dataset.lon)};
    try{ localStorage.setItem("wxloc", JSON.stringify(loc)); }catch(e){}
    load();
  };
}
var find = document.getElementById("find");
if (find) find.onkeydown = function(e){
  if (e.key !== "Enter") return;
  var kw = this.value.trim();
  if (!kw) return;
  fetch("https://geocoding-api.open-meteo.com/v1/search?name="+encodeURIComponent(kw)+"&count=1&language=zh&format=json")
    .then(function(r){return r.json();}).then(function(g){
      if (!g.results || !g.results.length){ alert("没找到这个地方"); return; }
      var x = g.results[0];
      loc = {name:x.name, lat:x.latitude, lon:x.longitude};
      try{ localStorage.setItem("wxloc", JSON.stringify(loc)); }catch(e){}
      find.value = ""; find.placeholder = "已切到 " + x.name + "，可继续搜";
      load();
    }).catch(function(){ alert("搜索失败，检查网络"); });
};

try { if (loc.lat !== DEF.lat) load(); } catch(e) {}
</script>
</body>
</html>
"""


def render_weather(wx, path):
    now = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8)))
    out = (WTPL.replace("__CITY__", wx["city"])
              .replace("__CUR__", _wx_current_html(wx))
              .replace("__DAYS__", _wx_days_html(wx["days"]))
              .replace("__HOURS__", _wx_hours_html(wx["hours"]))
              .replace("__AIR__", _wx_air_html(wx["air"]))
              .replace("__UPDATED__", now.strftime("%m-%d %H:%M"))
              .replace("__DATEKEY__", now.strftime("%Y%m%d%H"))
              .replace("__LAT__", str(wx["lat"]))
              .replace("__LON__", str(wx["lon"]))
              .replace("__WXJSON__", json.dumps({"city": wx["city"]}, ensure_ascii=False)))
    path.write_text(out, encoding="utf-8")


def main():
    key = os.environ.get("GEMINI_API_KEY")
    if not key:
        raise SystemExit("没有 GEMINI_API_KEY 环境变量")
    model = os.environ.get("GEMINI_MODEL", "gemini-3.5-flash")

    feeds = load_feeds()
    print("feeds: %d" % len(feeds))
    news = gather_news(feeds)
    print("news items: %d" % len(news))

    hot = gather_hot()
    print("hot words: %d" % len(hot))

    if not news and not hot:
        raise SystemExit("新闻和热榜都空了，检查网络")

    data = summarize({"news": news, "hot": hot}, key, model)
    (DOCS / "daily.json").write_text(
        json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    wx = fetch_weather()
    if wx:
        render_weather(wx, DOCS / "weather.html")
        print("天气: %s 当前 %s° %s" % (wx["city"], round(wx["current"]["temp"]),
                                      wx["current"]["text"]))
    else:
        print("[天气] 没取到，天气页保留上一次的")

    render(data, DOCS / "index.html", wx)
    print("done -> docs/index.html (%d bytes)" % (DOCS / "index.html").stat().st_size)


if __name__ == "__main__":
    main()