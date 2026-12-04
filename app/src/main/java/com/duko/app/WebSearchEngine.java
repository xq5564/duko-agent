package com.duko.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * 督客端侧多引擎联网搜索与网页正文提取器（WebSearchEngine）：
 * - 默认零配置开箱即用：内置必应 CN RSS 实时搜索 + 必应 HTML + DuckDuckGo Lite 自动降级链
 * - 支持可选升级专业搜索 API：博查 (Bocha)、Tavily、Serper、自建 SearXNG（失败时自动回退内置引擎）
 * - 内置安全网页正文提取（web_fetch）：防 SSRF、自动识别 UTF-8/GBK 编码、自动解压 gzip、清洗标签
 */
public final class WebSearchEngine {
    private static final String DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    private static final Pattern XML_ITEM = Pattern.compile("<item>(.*?)</item>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern BING_ALGO = Pattern.compile("<li\\s+class=\"b_algo\"[^>]*>(.*?)</li>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern BING_H2_LINK = Pattern.compile("<h2[^>]*>.*?<a[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern BING_P = Pattern.compile("<p[^>]*>(.*?)</p>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern DDG_LINK = Pattern.compile("<a[^>]+href=['\"]([^'\"]+)['\"][^>]*class=['\"]result-link['\"][^>]*>(.*?)</a>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern DDG_LINK_ALT = Pattern.compile("<a[^>]+class=['\"]result-link['\"][^>]+href=['\"]([^'\"]+)['\"][^>]*>(.*?)</a>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern DDG_SNIPPET = Pattern.compile("class=['\"]result-snippet['\"][^>]*>(.*?)</td>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_TITLE = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern META_CHARSET = Pattern.compile("charset\\s*=\\s*['\"]?([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(x?[0-9A-Fa-f]+);");

    public static final class SearchItem {
        public final String title;
        public final String url;
        public final String snippet;
        public final String date;

        public SearchItem(String title, String url, String snippet, String date) {
            this.title = title == null ? "" : title.trim();
            this.url = url == null ? "" : url.trim();
            this.snippet = snippet == null ? "" : snippet.trim();
            this.date = date == null ? "" : date.trim();
        }
    }

    public static final class SearchResult {
        public final String engine;
        public final String directAnswer;
        public final List<SearchItem> items;

        public SearchResult(String engine, String directAnswer, List<SearchItem> items) {
            this.engine = engine;
            this.directAnswer = directAnswer == null ? "" : directAnswer.trim();
            this.items = items != null ? items : new ArrayList<>();
        }
    }

    private WebSearchEngine() {}

    public static String searchFormatted(DukoApi api, String query, int count, String freshness) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return "搜索关键词不能为空。";
        int limit = Math.max(1, Math.min(10, count <= 0 ? 6 : count));

        SearchResult res = search(api, q, limit, freshness);
        if (res == null || (res.items.isEmpty() && res.directAnswer.isEmpty())) {
            return "未检索到与「" + q + "」相关的公开网页结果（请检查手机网络连接，或更换更精炼的关键词重试）。";
        }

        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date());
        StringBuilder sb = new StringBuilder();
        sb.append("[联网搜索结果 · 引擎: ").append(res.engine)
          .append(" · 时间: ").append(now).append("]\n");
        sb.append("查询词: ").append(q).append("\n\n");
        if (!res.directAnswer.isEmpty()) {
            sb.append("【摘要直答】\n").append(res.directAnswer).append("\n\n");
        }
        int idx = 1;
        for (SearchItem it : res.items) {
            sb.append("[").append(idx++).append("] ").append(it.title).append("\n");
            if (!it.url.isEmpty()) sb.append("链接: ").append(it.url).append("\n");
            if (!it.date.isEmpty()) sb.append("日期: ").append(it.date).append("\n");
            if (!it.snippet.isEmpty()) sb.append("摘要: ").append(it.snippet).append("\n");
            sb.append("\n");
        }
        sb.append("提示：如需某条网页的完整详细正文，可继续调用 web_fetch(url=...) 读取，并在回答中用 Markdown 链接标注关键来源。");
        return sb.toString().trim();
    }

    public static SearchResult search(DukoApi api, String query, int limit, String freshness) {
        String provider = api != null ? api.getWebSearchProvider() : "auto";
        String apiKey = api != null ? api.getWebSearchApiKey().trim() : "";
        String customUrl = api != null ? api.getWebSearchBaseUrl().trim() : "";

        // 1. 若用户配置了专业搜索 API，优先使用
        if ("tavily".equals(provider) && !apiKey.isEmpty()) {
            SearchResult r = tryProvider("Tavily", () -> searchTavily(query, limit, freshness, apiKey));
            if (r != null && (!r.items.isEmpty() || !r.directAnswer.isEmpty())) return r;
        } else if ("bocha".equals(provider) && !apiKey.isEmpty()) {
            SearchResult r = tryProvider("博查 Bocha", () -> searchBocha(query, limit, freshness, apiKey));
            if (r != null && !r.items.isEmpty()) return r;
        } else if ("serper".equals(provider) && !apiKey.isEmpty()) {
            SearchResult r = tryProvider("Serper", () -> searchSerper(query, limit, freshness, apiKey));
            if (r != null && !r.items.isEmpty()) return r;
        } else if ("searxng".equals(provider) && !customUrl.isEmpty()) {
            SearchResult r = tryProvider("SearXNG", () -> searchSearxng(query, limit, customUrl));
            if (r != null && !r.items.isEmpty()) return r;
        }

        // 2. 内置免 Key 多引擎自动降级链（中国大陆与海外均可用）
        SearchResult bingRss = tryProvider("Bing RSS", () -> searchBingRss(query, limit));
        if (bingRss != null && !bingRss.items.isEmpty()) return bingRss;

        SearchResult bingHtml = tryProvider("Bing Web", () -> searchBingHtml(query, limit));
        if (bingHtml != null && !bingHtml.items.isEmpty()) return bingHtml;

        SearchResult ddg = tryProvider("DuckDuckGo", () -> searchDuckDuckGoLite(query, limit));
        if (ddg != null && !ddg.items.isEmpty()) return ddg;

        return new SearchResult("none", "", new ArrayList<>());
    }

    private interface ProviderCall {
        SearchResult call() throws Exception;
    }

    private static SearchResult tryProvider(String name, ProviderCall call) {
        try {
            SearchResult res = call.call();
            if (res != null) {
                DukoLogger.log("WEB_SEARCH", name + " returned " + res.items.size() + " items");
            }
            return res;
        } catch (Exception e) {
            DukoLogger.log("WEB_SEARCH", name + " failed: " + e.getMessage());
            return null;
        }
    }

    private static SearchResult searchBingRss(String query, int limit) throws Exception {
        String url = "https://cn.bing.com/search?q=" + URLEncoder.encode(query, "UTF-8") + "&format=rss";
        String xml = httpGetText(url, 10000, 160 * 1024);
        List<SearchItem> items = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        Matcher m = XML_ITEM.matcher(xml);
        while (m.find() && items.size() < limit) {
            String block = m.group(1);
            String title = cleanText(extractXmlTag(block, "title"));
            String link = cleanText(extractXmlTag(block, "link"));
            String desc = cleanText(extractXmlTag(block, "description"));
            String pubDate = cleanText(extractXmlTag(block, "pubDate"));
            if (title.isEmpty() || link.isEmpty() || !seenUrls.add(link)) continue;
            items.add(new SearchItem(title, link, trimLen(desc, 260), pubDate));
        }
        return new SearchResult("必应实时搜索", "", items);
    }

    private static SearchResult searchBingHtml(String query, int limit) throws Exception {
        String url = "https://cn.bing.com/search?q=" + URLEncoder.encode(query, "UTF-8") + "&setlang=zh-Hans";
        String html = httpGetText(url, 10000, 260 * 1024);
        List<SearchItem> items = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        Matcher m = BING_ALGO.matcher(html);
        while (m.find() && items.size() < limit) {
            String block = m.group(1);
            Matcher lm = BING_H2_LINK.matcher(block);
            if (!lm.find()) continue;
            String link = decodeEntities(lm.group(1)).trim();
            String title = cleanText(lm.group(2));
            if (title.isEmpty() || !link.startsWith("http") || !seenUrls.add(link)) continue;
            String snippet = "";
            Matcher pm = BING_P.matcher(block);
            if (pm.find()) snippet = cleanText(pm.group(1));
            items.add(new SearchItem(title, link, trimLen(snippet, 260), ""));
        }
        return new SearchResult("必应网页搜索", "", items);
    }

    private static SearchResult searchDuckDuckGoLite(String query, int limit) throws Exception {
        String url = "https://lite.duckduckgo.com/lite/?q=" + URLEncoder.encode(query, "UTF-8");
        String html = httpGetText(url, 10000, 180 * 1024);
        List<String[]> links = new ArrayList<>();
        Matcher m = DDG_LINK.matcher(html);
        while (m.find() && links.size() < limit) {
            links.add(new String[]{unwrapDdgUrl(decodeEntities(m.group(1))), cleanText(m.group(2))});
        }
        if (links.isEmpty()) {
            Matcher m2 = DDG_LINK_ALT.matcher(html);
            while (m2.find() && links.size() < limit) {
                links.add(new String[]{unwrapDdgUrl(decodeEntities(m2.group(1))), cleanText(m2.group(2))});
            }
        }
        List<String> snippets = new ArrayList<>();
        Matcher sm = DDG_SNIPPET.matcher(html);
        while (sm.find() && snippets.size() < limit) {
            snippets.add(cleanText(sm.group(1)));
        }
        List<SearchItem> items = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        for (int i = 0; i < links.size() && items.size() < limit; i++) {
            String u = links.get(i)[0];
            String t = links.get(i)[1];
            String s = i < snippets.size() ? snippets.get(i) : "";
            if (t.isEmpty() || u.isEmpty() || !seenUrls.add(u)) continue;
            items.add(new SearchItem(t, u, trimLen(s, 260), ""));
        }
        return new SearchResult("DuckDuckGo", "", items);
    }

    private static SearchResult searchTavily(String query, int limit, String freshness, String apiKey) throws Exception {
        JSONObject body = new JSONObject()
            .put("api_key", apiKey)
            .put("query", query)
            .put("max_results", limit)
            .put("include_answer", true);
        if ("day".equalsIgnoreCase(freshness) || "week".equalsIgnoreCase(freshness) || "month".equalsIgnoreCase(freshness)) {
            body.put("time_range", freshness.toLowerCase(Locale.US));
        }
        JSONObject res = new JSONObject(httpPostJson("https://api.tavily.com/search", body.toString(), null, null, 12000));
        String answer = res.optString("answer", "");
        JSONArray arr = res.optJSONArray("results");
        List<SearchItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length() && items.size() < limit; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                items.add(new SearchItem(
                    o.optString("title", ""),
                    o.optString("url", ""),
                    trimLen(o.optString("content", ""), 320),
                    o.optString("published_date", "")
                ));
            }
        }
        return new SearchResult("Tavily AI", answer, items);
    }

    private static SearchResult searchBocha(String query, int limit, String freshness, String apiKey) throws Exception {
        JSONObject body = new JSONObject()
            .put("query", query)
            .put("summary", true)
            .put("count", limit);
        if ("day".equalsIgnoreCase(freshness)) body.put("freshness", "oneDay");
        else if ("week".equalsIgnoreCase(freshness)) body.put("freshness", "oneWeek");
        else if ("month".equalsIgnoreCase(freshness)) body.put("freshness", "oneMonth");

        JSONObject res = new JSONObject(httpPostJson(
            "https://api.bochaai.com/v1/web-search", body.toString(), "Authorization", "Bearer " + apiKey, 12000
        ));
        JSONObject data = res.optJSONObject("data");
        JSONObject webPages = data != null ? data.optJSONObject("webPages") : null;
        JSONArray arr = webPages != null ? webPages.optJSONArray("value") : null;
        List<SearchItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length() && items.size() < limit; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String snip = o.optString("summary", "");
                if (snip.isEmpty()) snip = o.optString("snippet", "");
                items.add(new SearchItem(
                    o.optString("name", ""),
                    o.optString("url", ""),
                    trimLen(snip, 320),
                    o.optString("datePublished", "")
                ));
            }
        }
        return new SearchResult("博查 Bocha AI", "", items);
    }

    private static SearchResult searchSerper(String query, int limit, String freshness, String apiKey) throws Exception {
        JSONObject body = new JSONObject()
            .put("q", query)
            .put("num", limit)
            .put("hl", "zh-cn");
        if ("day".equalsIgnoreCase(freshness)) body.put("tbs", "qdr:d");
        else if ("week".equalsIgnoreCase(freshness)) body.put("tbs", "qdr:w");
        else if ("month".equalsIgnoreCase(freshness)) body.put("tbs", "qdr:m");

        JSONObject res = new JSONObject(httpPostJson(
            "https://google.serper.dev/search", body.toString(), "X-API-KEY", apiKey, 12000
        ));
        JSONObject ab = res.optJSONObject("answerBox");
        String answer = ab != null ? ab.optString("snippet", ab.optString("answer", "")) : "";
        JSONArray arr = res.optJSONArray("organic");
        List<SearchItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length() && items.size() < limit; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                items.add(new SearchItem(
                    o.optString("title", ""),
                    o.optString("link", ""),
                    trimLen(o.optString("snippet", ""), 300),
                    o.optString("date", "")
                ));
            }
        }
        return new SearchResult("Serper Google", answer, items);
    }

    private static SearchResult searchSearxng(String query, int limit, String baseUrl) throws Exception {
        String cleanBase = baseUrl.replaceAll("/+$", "");
        String url = cleanBase + "/search?q=" + URLEncoder.encode(query, "UTF-8") + "&format=json&language=zh-CN";
        JSONObject res = new JSONObject(httpGetText(url, 10000, 260 * 1024));
        JSONArray arr = res.optJSONArray("results");
        List<SearchItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length() && items.size() < limit; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                items.add(new SearchItem(
                    o.optString("title", ""),
                    o.optString("url", ""),
                    trimLen(o.optString("content", ""), 300),
                    o.optString("publishedDate", "")
                ));
            }
        }
        return new SearchResult("SearXNG", "", items);
    }

    /**
     * 安全抓取公开网页并提取可读正文（带 SSRF 防护、编码自动探测与 HTML 清洗）
     */
    public static String fetchPage(String rawUrl, int maxChars) {
        String urlStr = rawUrl == null ? "" : rawUrl.trim();
        if (urlStr.isEmpty() || (!urlStr.startsWith("http://") && !urlStr.startsWith("https://"))) {
            return "抓取失败：仅支持 http:// 或 https:// 公开网页链接。";
        }
        int limit = Math.max(800, Math.min(12000, maxChars <= 0 ? 6000 : maxChars));
        try {
            String currentUrl = urlStr;
            HttpURLConnection conn = null;
            for (int hop = 0; hop < 4; hop++) {
                URL u = new URL(currentUrl);
                assertPublicHost(u.getHost());
                conn = (HttpURLConnection) u.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(12000);
                conn.setRequestProperty("User-Agent", DESKTOP_UA);
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,text/plain,application/json;q=0.9,*/*;q=0.5");
                conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
                conn.setRequestProperty("Accept-Encoding", "gzip");

                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null || loc.trim().isEmpty()) break;
                    currentUrl = new URL(u, loc.trim()).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    conn.disconnect();
                    return "网页抓取失败（HTTP " + code + "）：" + currentUrl;
                }

                String contentType = conn.getContentType();
                String lowerCt = contentType != null ? contentType.toLowerCase(Locale.US) : "";
                if (!lowerCt.isEmpty() && !lowerCt.contains("text") && !lowerCt.contains("html")
                    && !lowerCt.contains("xml") && !lowerCt.contains("json") && !lowerCt.contains("javascript")) {
                    conn.disconnect();
                    return "不支持提取非文本内容（Content-Type: " + contentType + "）：" + currentUrl;
                }

                byte[] rawBytes = readBytesLimited(conn, 512 * 1024);
                conn.disconnect();
                Charset cs = detectCharset(contentType, rawBytes);
                String body = new String(rawBytes, cs);

                if (lowerCt.contains("json") || lowerCt.contains("text/plain")) {
                    String plain = body.trim();
                    return "[网页正文 · " + currentUrl + "]\n\n" + trimLen(plain, limit);
                }

                String title = "";
                Matcher tm = HTML_TITLE.matcher(body);
                if (tm.find()) title = cleanText(tm.group(1));
                String readable = htmlToReadableText(body);
                if (readable.isEmpty()) {
                    return "已访问网页「" + (title.isEmpty() ? currentUrl : title) + "」，但页面正文可能依赖前端 JS 动态渲染，未能提取到有效文本。";
                }
                StringBuilder out = new StringBuilder();
                out.append("[网页正文提取]\n");
                if (!title.isEmpty()) out.append("标题: ").append(title).append("\n");
                out.append("链接: ").append(currentUrl).append("\n\n");
                out.append(trimLen(readable, limit));
                return out.toString();
            }
            return "网页抓取失败：重定向次数过多。";
        } catch (Exception e) {
            DukoLogger.log("WEB_FETCH", "fetch failed " + urlStr + ": " + e.getMessage());
            return "网页抓取异常：" + e.getMessage();
        }
    }

    private static void assertPublicHost(String host) throws Exception {
        if (host == null || host.trim().isEmpty()) throw new IllegalArgumentException("无效主机名");
        String h = host.trim().toLowerCase(Locale.US);
        if ("localhost".equals(h) || h.endsWith(".local") || h.endsWith(".internal")) {
            throw new SecurityException("已拦截内网地址访问：" + host);
        }
        InetAddress[] addrs = InetAddress.getAllByName(h);
        for (InetAddress a : addrs) {
            if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) {
                throw new SecurityException("已拦截内网或回环 IP 访问：" + host);
            }
        }
    }

    private static String httpGetText(String urlStr, int timeoutMs, int maxBytes) throws Exception {
        URL u = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", DESKTOP_UA);
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml,application/json;q=0.9,*/*;q=0.8");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code);
            }
            byte[] bytes = readBytesLimited(conn, maxBytes);
            return new String(bytes, detectCharset(conn.getContentType(), bytes));
        } finally {
            conn.disconnect();
        }
    }

    private static String httpPostJson(String urlStr, String jsonBody, String authHeader, String authValue, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setDoOutput(true);
        conn.setRequestProperty("User-Agent", DESKTOP_UA);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "application/json");
        if (authHeader != null && authValue != null) {
            conn.setRequestProperty(authHeader, authValue);
        }
        try {
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
            }
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + ": " + trimLen(sb.toString(), 140));
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readBytesLimited(HttpURLConnection conn, int maxBytes) throws Exception {
        InputStream raw = conn.getInputStream();
        String enc = conn.getContentEncoding();
        InputStream is = (enc != null && enc.toLowerCase(Locale.US).contains("gzip")) ? new GZIPInputStream(raw) : raw;
        try (InputStream in = is; ByteArrayOutputStream baos = new ByteArrayOutputStream(16 * 1024)) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                int remain = maxBytes - total;
                if (remain <= 0) break;
                int take = Math.min(n, remain);
                baos.write(buf, 0, take);
                total += take;
            }
            return baos.toByteArray();
        }
    }

    private static Charset detectCharset(String contentType, byte[] raw) {
        if (contentType != null) {
            Matcher m = META_CHARSET.matcher(contentType);
            if (m.find()) {
                try { return Charset.forName(m.group(1)); } catch (Exception ignored) {}
            }
        }
        int headLen = Math.min(raw.length, 4096);
        String head = new String(raw, 0, headLen, StandardCharsets.ISO_8859_1);
        Matcher m = META_CHARSET.matcher(head);
        if (m.find()) {
            String name = m.group(1).trim();
            if ("gb2312".equalsIgnoreCase(name)) name = "GB18030";
            try { return Charset.forName(name); } catch (Exception ignored) {}
        }
        return StandardCharsets.UTF_8;
    }

    private static String htmlToReadableText(String html) {
        if (html == null || html.isEmpty()) return "";
        String s = html;
        s = s.replaceAll("(?is)<!--.*?-->", " ");
        s = s.replaceAll("(?is)<(script|style|noscript|svg|iframe|canvas|nav|footer|aside)\\b[^>]*>.*?</\\1>", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|li|tr|h[1-6]|article|section|blockquote|pre)>", "\n");
        s = s.replaceAll("(?s)<[^>]+>", " ");
        s = decodeEntities(s);
        String[] lines = s.split("\\r?\\n");
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            String clean = line.replaceAll("[ \\t\\u00A0]+", " ").trim();
            if (clean.length() < 2) continue;
            if (out.length() > 0) out.append("\n");
            out.append(clean);
        }
        return out.toString();
    }

    private static String extractXmlTag(String block, String tag) {
        Pattern p = Pattern.compile("<" + tag + "[^>]*>(.*?)</" + tag + ">", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(block);
        if (!m.find()) return "";
        String v = m.group(1).trim();
        if (v.startsWith("<![CDATA[") && v.endsWith("]]>")) {
            v = v.substring(9, v.length() - 3);
        }
        return v;
    }

    private static String unwrapDdgUrl(String raw) {
        if (raw == null) return "";
        String u = raw.trim();
        if (u.startsWith("//")) u = "https:" + u;
        int idx = u.indexOf("uddg=");
        if (idx >= 0) {
            int start = idx + 5;
            int end = u.indexOf('&', start);
            String enc = end >= 0 ? u.substring(start, end) : u.substring(start);
            try { return URLDecoder.decode(enc, "UTF-8"); } catch (Exception ignored) {}
        }
        return u;
    }

    private static String cleanText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.replaceAll("(?s)<[^>]+>", " ");
        s = decodeEntities(s);
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String decodeEntities(String s) {
        if (s == null || s.isEmpty()) return "";
        String out = s
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&middot;", "·");
        Matcher m = NUMERIC_ENTITY.matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String tok = m.group(1);
            try {
                int cp = (tok.startsWith("x") || tok.startsWith("X"))
                    ? Integer.parseInt(tok.substring(1), 16)
                    : Integer.parseInt(tok, 10);
                m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
            } catch (Exception ignored) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String trimLen(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > max ? (t.substring(0, max) + "…") : t;
    }
}
