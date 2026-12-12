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
</style>
</head>
<body>
<header><h1>今日简报</h1><div class="date">__DATE__</div><div class="ts">__TIME__ 更新</div></header>
<main>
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


def render(data, path):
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
    out = (TPL.replace("__DATE__", date_text)
              .replace("__TIME__", now.strftime("%H:%M"))
              .replace("__BODY__", "\n".join(parts)))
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
    render(data, DOCS / "index.html")
    print("done -> docs/index.html (%d bytes)" % (DOCS / "index.html").stat().st_size)


if __name__ == "__main__":
    main()