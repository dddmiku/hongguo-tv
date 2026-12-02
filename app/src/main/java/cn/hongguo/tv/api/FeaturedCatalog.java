package cn.hongguo.tv.api;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** First-page hot rail on the TV home screen. */
public final class FeaturedCatalog {
    private static final int MAX_HTML_BYTES = 1024 * 1024;
    private static final Pattern ROUTER_SCRIPT = Pattern.compile(
            "<script\\b[^>]*>\\s*(?:window\\.)?_ROUTER_DATA\\s*=\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern SERIES_ID = Pattern.compile("[0-9]{8,24}");

    private FeaturedCatalog() {}

    public interface Source {
        List<Api.Series> read() throws IOException;
    }

    public static List<Api.Series> hot(Source category, Source website) throws IOException {
        try {
            List<Api.Series> items = category.read();
            if (!items.isEmpty()) return items;
        } catch (IOException unavailable) {
            // Both guest rails normally use the same category service. The public
            // website provides an independent hot rail when that service is down.
        }
        return website.read();
    }

    public static List<Api.Series> officialHot(int genre) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL("https://hongguoduanju.com/").openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(6000);
        connection.setRequestProperty("Accept", "text/html");
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("官网片单暂时不可用");
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (bytes.size() + count > MAX_HTML_BYTES) throw new IOException("官网片单超出大小限制");
                    bytes.write(buffer, 0, count);
                }
                return parseHot(bytes.toString(StandardCharsets.UTF_8.name()), genre);
            }
        } finally {
            connection.disconnect();
        }
    }

    static List<Api.Series> parseHot(String html, int genre) throws IOException {
        String tab = genre == 0 ? "human" : genre == 1 ? "comic" : genre == 2 ? "ai" : "";
        Matcher script = ROUTER_SCRIPT.matcher(html);
        if (!script.find()) throw new IOException("官网没有返回片单");
        int end = html.indexOf("</script>", script.end());
        if (end < 0) throw new IOException("官网片单不完整");
        try {
            JSONObject data = new JSONObject(html.substring(script.end(), end).trim());
            JSONArray sections = data.getJSONObject("loaderData").getJSONObject("page").getJSONArray("homeSections");
            for (int i = 0; i < sections.length(); i++) {
                JSONObject section = sections.optJSONObject(i);
                if (section == null || !tab.equals(section.optString("tab_type"))) continue;
                return parseWorks(section.getJSONArray("video_list"));
            }
            throw new IOException("官网没有返回此类型的热播片单");
        } catch (JSONException malformed) {
            throw new IOException("官网片单格式不正确", malformed);
        }
    }

    private static List<Api.Series> parseWorks(JSONArray rows) {
        List<Api.Series> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < rows.length() && items.size() < 18; i++) {
            JSONObject row = rows.optJSONObject(i);
            Api.Series series = Api.Series.from(row);
            if (series == null || !SERIES_ID.matcher(series.seriesId).matches() || !seen.add(series.seriesId)) continue;
            String cover = row.optString("series_cover", "");
            series.cover = cover.startsWith("https://") ? cover : "";
            items.add(series);
        }
        return items;
    }
}
