package com.jiyue.reader;

import org.jsoup.nodes.Document;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

final class FanqieRank extends SiteRank {
    private static final int PAGE_SIZE = 10;
    private static final Pattern PRIVATE_CHAR = Pattern.compile("\\p{Co}");
    private static final RankFilter MALE = new RankFilter("category", "分类",
            "1141", "西方奇幻", "1140", "东方仙侠", "8", "科幻末世", "261", "都市日常",
            "124", "都市修真", "1014", "都市高武", "273", "历史古代", "27", "战神赘婿",
            "263", "都市种田", "258", "传统玄幻", "272", "历史脑洞", "539", "悬疑脑洞",
            "262", "都市脑洞", "257", "玄幻脑洞", "751", "悬疑灵异", "504", "抗战谍战",
            "746", "游戏体育", "718", "动漫衍生", "1016", "男频衍生");
    private static final RankFilter FEMALE = new RankFilter("category", "分类",
            "1139", "古风世情", "8", "科幻末世", "746", "游戏体育", "1015", "女频衍生",
            "248", "玄幻言情", "23", "种田", "79", "年代", "267", "现言脑洞",
            "246", "宫斗宅斗", "539", "悬疑脑洞", "253", "古言脑洞", "24", "快穿",
            "749", "青春甜宠", "745", "星光璀璨", "747", "女频悬疑", "750", "职场婚恋",
            "748", "豪门总裁", "1017", "民国言情");

    FanqieRank() { this(new RankHttp()); }
    FanqieRank(RankHttp http) { super("fanqienovel.com", http); }

    @Override public String id() { return "fanqie"; }
    @Override public String name() { return "番茄小说"; }
    @Override String bookPath(String id) { return "/page/" + id; }

    @Override public List<RankBoard> catalog() {
        return Arrays.asList(new RankBoard("1_2", "男频阅读榜", MALE),
                new RankBoard("1_1", "男频新书榜", MALE),
                new RankBoard("0_2", "女频阅读榜", FEMALE),
                new RankBoard("0_1", "女频新书榜", FEMALE));
    }

    @Override public RankPage loadPage(RankQuery query, String cursor) throws IOException {
        RankBoard board = board(query);
        RankFilter category = board.filters.get(0);
        String value = option(query, category);
        String[] parts = cursor == null || cursor.isEmpty() ? new String[]{"0", ""} : cursor.split(":");
        if (parts.length != 2 || (!parts[1].isEmpty() && !parts[1].matches("[0-9]+"))) {
            throw new IOException("番茄榜单页码无效");
        }
        int offset = rank(parts[0]);
        if (offset < 0 || !parts[0].equals(String.valueOf(offset))) throw new IOException("番茄榜单页码无效");
        String url = base + "/api/rank/category/list?app_id=2503&rank_list_type=3&offset=" + offset
                + "&limit=" + PAGE_SIZE + "&category_id=" + value + "&rank_version=" + parts[1]
                + "&gender=" + board.id.charAt(0) + "&rankMold=" + board.id.charAt(2);
        JSONObject response = http.json(url, host, null);
        JSONObject data = response.optJSONObject("data");
        JSONArray rows = data == null ? null : data.optJSONArray("book_list");
        if (response.optInt("code", -1) != 0 || rows == null) throw new IOException("番茄榜单不可用");
        if (offset == 0 && data.optInt("total_num", -1) == 0 && rows.length() == 0) {
            return new RankPage(new ArrayList<>(), null, board.filters);
        }
        String version = field(data, "rankVersion");
        if (!parts[1].isEmpty() && !version.equals(parts[1])) throw new IOException("番茄榜单已更新，请刷新");
        List<RankBook> books = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String id = field(row, "bookId");
            int rank = row.optInt("currentPos");
            if (rank <= offset || !id.matches("[0-9]+")) continue;
            String status = field(row, "creationStatus");
            String words = field(row, "wordNumber");
            books.add(new RankBook(id(), id, base + bookPath(id), rank, readable(field(row, "bookName")),
                    readable(field(row, "author")), image(field(row, "thumbUri")), category.options.get(value),
                    status.equals("1") ? "连载中" : status.equals("0") ? "已完结" : "",
                    words.isEmpty() ? "" : words + "字", readable(field(row, "abstract")),
                    chapter(field(row, "lastChapterTitle")), "", field(row, "read_count")));
        }
        int next = offset + rows.length();
        if (data.optInt("total_num", -1) < next) throw new IOException("番茄榜单数据不完整");
        String nextCursor = next < data.optInt("total_num") ? next + ":" + version : null;
        return page(books, nextCursor, board.filters);
    }

    // 榜单使用私用区字形，详情页提供明文。缺失字段由详情加载补齐。
    private static String readable(String value) {
        return PRIVATE_CHAR.matcher(value).find() ? "" : value;
    }

    private static String chapter(String title) {
        return readable(title).replaceFirst("^最近更新[:：]\\s*", "");
    }

    @Override String image(String url) {
        if (url.contains("/origin/novel-static/")) return "";
        return cover(url, "p3-novel.byteimg.com", "p6-novel.byteimg.com", "p9-novel.byteimg.com",
                "p3-novel-sign.byteimg.com", "p6-novel-sign.byteimg.com", "p9-novel-sign.byteimg.com",
                "p3-reading-sign.fqnovelpic.com", "p6-reading-sign.fqnovelpic.com",
                "p9-reading-sign.fqnovelpic.com");
    }

    @Override RankBook detail(RankBook book, Document doc) throws IOException {
        String title = readable(text(doc, ".info-name h1"));
        String author = readable(text(doc, ".author-name-text"));
        if (title.isEmpty() || author.isEmpty()) throw new IOException("番茄作品详情无法识别");
        return book.withDetail(title, author, image(attr(doc, ".book-cover-img", "src")), text(doc, ".info-label-grey"),
                text(doc, ".info-label-yellow"), text(doc, ".info-count-word").replace(" ", ""),
                readable(text(doc, ".page-abstract-content")), chapter(text(doc, ".info-last-title")),
                text(doc, ".info-last-time"));
    }
}
