package com.github.catvod.spider;

import android.content.Context;
import android.net.Uri;
import android.util.Base64;
import com.github.catvod.crawler.Spider;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Aggregates the configured line through the exact Spider class loaders used by the host app. */
public final class GlobalDouban extends Spider {
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "GlobalDouban"); t.setDaemon(true); return t;
    });
    private static final Map<String, String> TITLES = Collections.synchronizedMap(new HashMap<>());
    private Context context;
    private String defaultSpider;
    private final List<JSONObject> providers = new ArrayList<>();
    private JSONObject douban;

    @Override public void init(Context context, String extend) throws Exception {
        super.init(context, extend);
        this.context = context.getApplicationContext();
        JSONObject root = new JSONObject(extend);
        defaultSpider = root.optString("defaultSpider", "");
        JSONArray rows = root.optJSONArray("providers");
        if (rows != null) for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.optInt("searchable", 1) == 0) continue;
            row.put("key", decode(row.optString("key")));
            row.put("name", decode(row.optString("name")));
            providers.add(row);
            if ("GlobalDouban".equals(row.optString("key"))) douban = row;
        }
        if (douban == null) throw new IllegalArgumentException("GlobalDouban provider config missing");
        // Keep the published order. GanFan and ChaoLiu are first by design.
        providers.sort(Comparator.comparingInt(o -> o.optInt("priority", 999)));
    }

    @Override public String homeContent(boolean filter) throws Exception {
        JSONObject home = json(call(douban, "homeContent", filter));
        if (home == null) return new JSONObject().put("class", new JSONArray()).put("list", new JSONArray()).toString();
        JSONArray classes = home.optJSONArray("class");
        JSONArray list = new JSONArray();
        if (classes != null) {
            for (int i = 0; i < Math.min(classes.length(), 1); i++) {
                JSONObject c = classes.optJSONObject(i);
                if (c == null) continue;
                appendDoubanList(list, call(douban, "categoryContent", c.optString("type_id"), "1", false, new HashMap<String,String>()));
                if (list.length() >= 32) break;
            }
        }
        home.put("list", list);
        return home.toString();
    }

    @Override public String homeVideoContent() throws Exception {
        JSONArray list = new JSONArray();
        JSONObject home = json(call(douban, "homeContent", false));
        JSONArray classes = home == null ? null : home.optJSONArray("class");
        if (classes != null) for (int i = 0; i < Math.min(1, classes.length()); i++) {
            JSONObject c = classes.optJSONObject(i);
            if (c != null) appendDoubanList(list, call(douban, "categoryContent", c.optString("type_id"), "1", false, new HashMap<String,String>()));
            if (list.length() >= 32) break;
        }
        return new JSONObject().put("list", list).toString();
    }

    @Override public String categoryContent(String tid, String pg, boolean filter, HashMap<String,String> filters) throws Exception {
        return call(douban, "categoryContent", tid, pg, filter, filters == null ? new HashMap<String,String>() : filters);
    }

    @Override public String searchContent(String query, boolean quick) throws Exception {
        return searchContent(query, quick, "1");
    }

    @Override public String searchContent(String query, boolean quick, String page) throws Exception {
        JSONArray out = new JSONArray();
        Set<String> seenTitles = new HashSet<>();
        List<JSONObject> selected = new ArrayList<>();
        int cap = quick ? Math.min(12, providers.size()) : providers.size();
        for (int i = 0; i < cap; i++) selected.add(providers.get(i));
        List<JSONObject> found = parallel(selected, p -> searchProvider(p, query, quick, page), 18);
        found.sort(Comparator.comparingInt(o -> o.optInt("_priority", 999)));
        for (JSONObject provider : found) {
            if (provider == null) continue;
            JSONArray rows = provider.optJSONArray("list");
            if (rows == null) continue;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject item = rows.optJSONObject(i);
                if (item == null) continue;
                JSONObject copy = new JSONObject(item.toString());
                String sourceId = copy.optString("vod_id");
                String itemTitle = copy.optString("vod_name");
                String resultId = token(provider.optString("_providerKey"), sourceId);
                if (!itemTitle.isEmpty() && !seenTitles.add(norm(itemTitle))) continue;
                TITLES.put(resultId, itemTitle);
                copy.put("vod_id", resultId);
                copy.put("vod_remarks", provider.optString("_providerName") + " · " + copy.optString("vod_remarks"));
                out.put(copy);
            }
        }
        return new JSONObject().put("list", out).toString();
    }

    @Override public String detailContent(List<String> ids) throws Exception {
        if (ids == null || ids.isEmpty()) return new JSONObject().put("list", new JSONArray()).toString();
        String id = ids.get(0);
        Decoded decoded = untoken(id);
        String title = TITLES.get(id);
        if (title == null && decoded != null) return directDetail(decoded);
        if (title == null || title.trim().isEmpty()) return new JSONObject().put("list", new JSONArray()).toString();
        List<JSONObject> results = parallel(providers, p -> detailForTitle(p, title), 35);
        results.sort(Comparator.comparingInt(o -> {
            JSONObject p = find(o.optString("provider"));
            return p == null ? 999 : p.optInt("priority", 999);
        }));
        return mergeDetails(title, results);
    }

    @Override public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        Decoded d = untoken(id);
        if (d == null) return new JSONObject().put("parse", 0).put("url", id).toString();
        JSONObject provider = find(d.key);
        if (provider == null) throw new IllegalArgumentException("Unknown source " + d.key);
        return call(provider, "playerContent", d.flag.isEmpty() ? flag : d.flag, d.id, vipFlags == null ? new ArrayList<String>() : vipFlags);
    }

    @Override public void destroy() { }

    private JSONObject searchProvider(JSONObject p, String q, boolean quick, String page) {
        try { JSONObject r=json(call(p, "searchContent", q, quick, page)); if(r!=null)r.put("_providerKey",p.optString("key")).put("_priority",p.optInt("priority",999)).put("_providerName",p.optString("name")); return r; }
        catch (Throwable ignored) { return null; }
    }

    private JSONObject detailForTitle(JSONObject p, String title) {
        try {
            JSONObject found = json(call(p, "searchContent", title, true, "1"));
            JSONArray rows = found == null ? null : found.optJSONArray("list");
            if (rows == null) return null;
            String normalized = norm(title);
            JSONObject best = null; int bestScore = 0;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject item = rows.optJSONObject(i); if (item == null) continue;
                String candidate = norm(item.optString("vod_name"));
                int score = candidate.equals(normalized) ? 100 : candidate.contains(normalized) || normalized.contains(candidate) ? 70 : 0;
                if (score > bestScore) { best = item; bestScore = score; }
            }
            if (best == null || bestScore < 70) return null;
            JSONObject detail = json(call(p, "detailContent", Collections.singletonList(best.optString("vod_id"))));
            if (detail == null) return null;
            JSONObject vod = firstVod(detail);
            if (vod == null || vod.optString("vod_play_url").isEmpty()) return null;
            return new JSONObject().put("provider", p.optString("key")).put("name", p.optString("name")).put("vod", vod);
        } catch (Throwable ignored) { return null; }
    }

    private String directDetail(Decoded d) throws Exception {
        JSONObject p = find(d.key);
        if (p == null) return new JSONObject().put("list", new JSONArray()).toString();
        JSONObject result = json(call(p, "detailContent", Collections.singletonList(d.id)));
        JSONObject vod = result == null ? null : firstVod(result);
        if (vod == null) return new JSONObject().put("list", new JSONArray()).toString();
        JSONArray list = new JSONArray().put(rewriteVod(vod, d.key));
        return new JSONObject().put("list", list).toString();
    }

    private String mergeDetails(String title, List<JSONObject> rows) throws Exception {
        JSONObject merged = new JSONObject().put("vod_id", title).put("vod_name", title);
        StringBuilder from = new StringBuilder(), urls = new StringBuilder();
        Set<String> seen = new HashSet<>();
        for (JSONObject row : rows) {
            if (row == null) continue;
            JSONObject vod = row.optJSONObject("vod"); if (vod == null) continue;
            String key = row.optString("provider"), source = row.optString("name");
            String[] groups = vod.optString("vod_play_from").split("\\$\\$\\$", -1);
            String[] plays = vod.optString("vod_play_url").split("\\$\\$\\$", -1);
            for (int g = 0; g < Math.min(groups.length, plays.length); g++) {
                String group = groups[g].trim(); if (group.isEmpty()) group = source;
                String label = source + " · " + group;
                StringBuilder eps = new StringBuilder();
                for (String episode : plays[g].split("#")) {
                    int at = episode.indexOf('$'); if (at <= 0 || at == episode.length()-1) continue;
                    String epName = episode.substring(0, at).trim(), epId = episode.substring(at+1).trim();
                    String uniq = key + "|" + group + "|" + epName + "|" + epId;
                    if (!seen.add(uniq)) continue;
                    if (eps.length() > 0) eps.append('#');
                    eps.append(epName).append('$').append(token(key, group, epId));
                }
                if (eps.length() == 0) continue;
                if (from.length() > 0) { from.append("$$$"); urls.append("$$$"); }
                from.append(label); urls.append(eps);
            }
            for (String field : new String[]{"vod_pic", "vod_remarks", "vod_year", "vod_area", "vod_actor", "vod_director", "vod_content"})
                if (merged.optString(field).isEmpty() && !vod.optString(field).isEmpty()) merged.put(field, vod.optString(field));
        }
        merged.put("vod_play_from", from.toString()).put("vod_play_url", urls.toString());
        if (from.length() == 0) return new JSONObject().put("list", new JSONArray()).toString();
        return new JSONObject().put("list", new JSONArray().put(merged)).toString();
    }

    private JSONObject rewriteVod(JSONObject vod, String key) throws Exception {
        JSONObject out = new JSONObject(vod.toString());
        String[] groups = out.optString("vod_play_from").split("\\$\\$\\$", -1);
        String[] plays = out.optString("vod_play_url").split("\\$\\$\\$", -1);
        for (int g = 0; g < Math.min(groups.length, plays.length); g++) {
            StringBuilder eps = new StringBuilder();
            for (String episode : plays[g].split("#")) {
                int at = episode.indexOf('$'); if (at <= 0) continue;
                if (eps.length() > 0) eps.append('#');
                eps.append(episode, 0, at+1).append(token(key, groups[g], episode.substring(at+1)));
            }
            plays[g] = eps.toString();
        }
        out.put("vod_play_url", join(plays));
        return out;
    }

    private void appendDoubanList(JSONArray into, String raw) throws Exception {
        JSONObject result = json(raw); JSONArray rows = result == null ? null : result.optJSONArray("list");
        if (rows == null) return;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < into.length(); i++) { JSONObject old = into.optJSONObject(i); if (old != null) seen.add(old.optString("vod_id")); }
        for (int i = 0; i < rows.length() && into.length() < 32; i++) {
            JSONObject vod = rows.optJSONObject(i); if (vod == null) continue;
            String id = vod.optString("vod_id"), name = vod.optString("vod_name");
            if (id.isEmpty() || name.isEmpty() || !seen.add(id)) continue;
            TITLES.put(id, name);
            into.put(vod);
        }
    }

    private String call(JSONObject p, String method, Object... args) throws Exception {
        if (p == null) throw new IllegalStateException("Missing provider");
        String api = p.optString("api");
        if (!api.startsWith("csp_")) throw new IllegalArgumentException("Unsupported provider API " + api);
        String jar = p.optString("jar", ""); if (jar.isEmpty()) jar = defaultSpider;
        ClassLoader loader = loader(jar);
        Class<?> clazz = loader.loadClass("com.github.catvod.spider." + api.substring(4));
        Spider spider = (Spider) clazz.getDeclaredConstructor().newInstance();
        spider.siteKey = p.optString("key");
        Object ext = p.opt("ext");
        spider.init(context, ext == null || ext == JSONObject.NULL ? "" : ext instanceof String ? (String) ext : String.valueOf(ext));
        try {
            String value = invoke(spider, clazz, method, args);
            if (value != null) return value;
            if ("searchContent".equals(method) && args.length == 3)
                return invoke(spider, clazz, method, new Object[]{args[0], args[1]});
            if ("playerContent".equals(method) && args.length == 3)
                return invoke(spider, clazz, method, new Object[]{args[0], args[1]});
            throw new NoSuchMethodException(api + "." + method);
        } finally { try { spider.destroy(); } catch (Throwable ignored) { } }
    }

    private String invoke(Spider spider, Class<?> clazz, String name, Object[] args) throws Exception {
        for (Method m : clazz.getMethods()) if (m.getName().equals(name) && m.getParameterTypes().length == args.length) {
            try { Object value = m.invoke(spider, args); return value == null ? "" : String.valueOf(value); }
            catch (IllegalArgumentException ignored) { }
        }
        return null;
    }

    private ClassLoader loader(String url) throws Exception {
        ClassLoader app = context.getClassLoader();
        Class<?> hashClass = Class.forName("pr3", true, app);
        String hash = String.valueOf(hashClass.getMethod("g", String.class).invoke(null, url));
        Class<?> holderClass = Class.forName("fi", true, app);
        Field holderField = holderClass.getField("a"); Object holder = holderField.get(null);
        Field registryField = holder.getClass().getField("i"); Object registry = registryField.get(holder);
        Method load = registry.getClass().getMethod("b", String.class, String.class);
        load.invoke(registry, hash, url);
        Object classLoader = ((Map<?,?>) registry.getClass().getField("a").get(registry)).get(hash);
        if (!(classLoader instanceof ClassLoader)) throw new ClassNotFoundException("Spider class loader unavailable for " + url);
        return (ClassLoader) classLoader;
    }

    private JSONObject find(String key) { for (JSONObject p : providers) if (key.equals(p.optString("key"))) return p; return null; }
    private static JSONObject json(String s) { try { return new JSONObject(s); } catch (Throwable e) { return null; } }
    private static JSONObject firstVod(JSONObject o) { if (o == null) return null; JSONArray a = o.optJSONArray("list"); if (a != null && a.length() > 0) return a.optJSONObject(0); JSONObject v=o.optJSONObject("vod"); return v == null ? o : v; }
    private static String norm(String s) { return s == null ? "" : s.toLowerCase().replaceAll("[\\s\\p{Punct}·，。！？：；（）《》【】]+", "").replaceAll("(高清|蓝光|超清|全集|完整版)$", ""); }
    private static String decode(String s) { return s != null && s.matches(".*%[0-9a-fA-F]{2}.*") ? Uri.decode(s) : s; }
    private static String join(String[] a) { StringBuilder s=new StringBuilder(); for(String v:a){if(s.length()>0)s.append("$$$");s.append(v);} return s.toString(); }
    private static String token(String key, String id) { return token(key, "", id); }
    private static String token(String key, String flag, String id) { try { JSONObject o=new JSONObject().put("k",key).put("f",flag).put("i",id); return "gd:"+Base64.encodeToString(o.toString().getBytes(StandardCharsets.UTF_8),Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING); } catch(Exception e){return id;} }
    private static Decoded untoken(String token) { try { if(!token.startsWith("gd:"))return null; JSONObject o=new JSONObject(new String(Base64.decode(token.substring(3),Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING),StandardCharsets.UTF_8)); return new Decoded(o.optString("k"),o.optString("f"),o.optString("i")); } catch(Throwable e){return null;} }
    private static final class Decoded { final String key,flag,id; Decoded(String k,String f,String i){key=k;flag=f;id=i;} }

    private interface Work { JSONObject run(JSONObject p) throws Exception; }
    private List<JSONObject> parallel(List<JSONObject> list, Work work, int deadlineSeconds) throws Exception {
        CompletionService<JSONObject> cs = new ExecutorCompletionService<>(WORKERS);
        int n=Math.min(list.size(), 30); ArrayList<Future<JSONObject>> jobs=new ArrayList<>();
        for(int i=0;i<n;i++){final JSONObject p=list.get(i); jobs.add(cs.submit(() -> work.run(p)));}
        ArrayList<JSONObject> out=new ArrayList<>(); long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(deadlineSeconds);
        int completed=0;
        try { for(;completed<n;completed++){long left=end-System.nanoTime(); if(left<=0)break; Future<JSONObject> f=cs.poll(left,TimeUnit.NANOSECONDS); if(f==null)break; try{JSONObject v=f.get();if(v!=null)out.add(v);}catch(Throwable ignored){}} }
        finally { if(completed<n) for(Future<JSONObject> f:jobs) if(!f.isDone())f.cancel(true); }
        return out;
    }
}
