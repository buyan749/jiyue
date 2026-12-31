package com.jiyue.reader;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.nodes.Document;

import java.io.IOException;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ZonghengRank extends SiteRank {
    private static final RankFilter CATEGORY = new RankFilter("category", "分类",
            "0", "全部", "8101", "玄幻奇幻", "8102", "武侠仙侠", "8103", "都市",
            "8104", "历史", "8105", "科幻", "8106", "奇闻异事", "8109", "现实题材");
    private static final RankFilter PERIOD = new RankFilter("period", "周期",
            "0", "周榜", "1", "日榜", "2", "月榜");
    private static final RankFilter MONTH = new RankFilter("date", "月份", "", "当月");
    private static final RankFilter WEEK = new RankFilter("date", "日期", "", "最新");

    ZonghengRank() { this(new RankHttp()); }
    ZonghengRank(RankHttp http) { super("www.zongheng.com", http); }

    @Override public String id() { return "zongheng"; }
    @Override public String name() { return "纵横中文网"; }
    @Override String bookPath(String id) { return "/detail/" + id; }

    @Override public List<RankBoard> catalog() {
        return Arrays.asList(new RankBoard("1", "月票榜", CATEGORY, MONTH),
                new RankBoard("3", "24小时畅销榜", CATEGORY), new RankBoard("4", "新书榜", CATEGORY, WEEK),
                new RankBoard("5", "点击榜", CATEGORY, PERIOD), new RankBoard("6", "推荐榜", CATEGORY, PERIOD),
                new RankBoard("7", "打赏榜", CATEGORY), new RankBoard("8", "完结榜", CATEGORY),
                new RankBoard("9", "新书订阅榜", CATEGORY), new RankBoard("10", "24小时更新榜", CATEGORY));
    }

    @Override public RankPage loadPage(RankQuery query, String cursor) throws IOException {
        RankBoard board = board(query);
        int page = cursor == null || cursor.isEmpty() ? 1 : rank(cursor);
        if (page <= 0) throw new IOException("纵横榜单页码无效");
        String category = option(query, CATEGORY);
        String period = board.filters.contains(PERIOD) ? option(query, PERIOD) : "0";
        String date = query.filters.getOrDefault("date", "");
        if (!date.isEmpty() && !(board.filters.contains(MONTH) && date.matches("[0-9]{6}"))
                && !(board.filters.contains(WEEK) && date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) {
            throw new IOException("纵横榜单日期无效");
        }
        String form = "cateFineId=" + category + "&cateType=0&pageNum=" + page
                + "&pageSize=20&period=" + period + "&rankNo=" + date + "&rankType=" + board.id;
        JSONObject response = http.json(base + "/api/rank/details", host, form);
        JSONObject result = response.optJSONObject("result");
        JSONArray rows = result == null ? null : result.optJSONArray("resultList");
        if (response.optInt("code", -1) != 0 || rows == null || result.optInt("pageNum") != page) {
            throw new IOException("纵横榜单不可用");
        }
        List<RankBook> books = new ArrayList<>();
        if (page == 1 && result.optInt("rankCount", -1) == 0 && rows.length() == 0) {
            return new RankPage(books, null, filters(board, result));
        }
        if (result.optInt("rankCount", -1) < rows.length() || result.optInt("pageSize") <= 0) {
            throw new IOException("纵横榜单数据不完整");
        }
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String id = field(row, "bookId");
            int rank = row.optInt("orderNo");
            if (rank <= 0 || !id.matches("[0-9]+")) continue;
            String status = field(row, "serialStatus");
            books.add(new RankBook(id(), id, base + bookPath(id), rank, field(row, "bookName"),
                    field(row, "pseudonym"), image(field(row, "bookCover")), field(row, "cateFineName"),
                    status.equals("0") ? "连载中" : status.equals("1") ? "已完结" : "", "",
                    field(row, "description"), field(row, "latestChapterName"),
                    field(row, "latestChapterTime"), field(row, "number")));
        }
        String next = (long) page * result.optInt("pageSize") < result.optInt("rankCount")
                ? String.valueOf(page + 1) : null;
        return page(books, next, filters(board, result));
    }

    private List<RankFilter> filters(RankBoard board, JSONObject result) {
        List<RankFilter> filters = new ArrayList<>(board.filters);
        Map<String, String> dates = new LinkedHashMap<>();
        if (filters.contains(MONTH)) {
            int year = result.optInt("currentYear");
            int month = result.optInt("currentMonth");
            if (year > 0 && month >= 1 && month <= 12) {
                dates.put("", "当月");
                YearMonth current = YearMonth.of(year, month);
                for (int i = 1; i <= 24; i++) {
                    YearMonth previous = current.minusMonths(i);
                    dates.put(previous.toString().replace("-", ""),
                            previous.getYear() + "年" + previous.getMonthValue() + "月");
                }
                filters.set(1, new RankFilter("date", "月份", dates));
            }
        } else if (filters.contains(WEEK)) {
            JSONArray weeks = result.optJSONArray("rankNoList");
            if (weeks != null && weeks.length() > 0) {
                dates.put("", "最新");
                for (int i = 0; i < weeks.length(); i++) {
                    String value = weeks.optString(i);
                    if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) dates.put(value, value);
                }
                filters.set(1, new RankFilter("date", "日期", dates));
            }
        }
        return filters;
    }

    @Override String image(String url) {
        return cover(url, "static.zongheng.com");
    }

    @Override RankBook detail(RankBook book, Document doc) throws IOException {
        String words = text(doc, ".book-info--nums > div:has(i:contains(字数))")
                .replace(" ", "").replace("字数", "字");
        String intro = meta(doc, "og:description");
        int start = intro.indexOf("观看小说：");
        if (start >= 0) intro = intro.substring(start + "观看小说：".length()).replaceFirst("\"$", "");
        else intro = "";
        return novelDetail(book, doc, words, intro, image(meta(doc, "og:image")));
    }
}
