package com.jiyue.reader;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SfacgRank extends SiteRank {
    private static final Pattern BOOK = Pattern.compile("/Novel/([0-9]+)/?", Pattern.CASE_INSENSITIVE);
    private static final Pattern COUNT = Pattern.compile("字数[:：]([^\\s\\[]+)(?:\\[([^\\]]+)\\])?");

    SfacgRank() { this(new RankHttp()); }
    SfacgRank(RankHttp http) { super("book.sfacg.com", http); }

    @Override public String id() { return "sfacg"; }
    @Override public String name() { return "菠萝包"; }
    @Override String bookPath(String id) { return "/Novel/" + id + "/"; }

    @Override public List<RankBoard> catalog() {
        return Arrays.asList(new RankBoard("ticket", "月度月票榜"),
                new RankBoard("reward", "月度打赏榜"), new RankBoard("sales", "月度热销榜"));
    }

    @Override public RankPage loadPage(RankQuery query, String cursor) throws IOException {
        firstPage(cursor);
        RankBoard board = board(query);
        Document doc = http.html(base + "/rank/", host);
        List<RankBook> books = new ArrayList<>();
        for (Element table : doc.select(".bd_PHB")) {
            if (!text(table, ".bd_PHB_li1").endsWith(board.name)) continue;
            for (Element row : table.select(".bd_PHB_list")) {
                Element link = row.selectFirst("a[href]");
                String id = bookId(link, BOOK);
                int rank = rank(text(row, "span"));
                if (rank <= 0 || id.isEmpty()) continue;
                books.add(new RankBook(id(), id, base + bookPath(id), rank, link.text(), "",
                        "", "", "", "", "", "", "", row.ownText()));
            }
        }
        return page(books, null, board.filters);
    }

    @Override RankBook detail(RankBook book, Document doc) throws IOException {
        Element title = doc.selectFirst(".summary-content h1 .text");
        String author = text(doc, ".summary-content .author-name");
        if (title == null || author.isEmpty()) throw new IOException("菠萝包作品详情无法识别");
        String info = text(doc, ".count-detail");
        Matcher count = COUNT.matcher(info);
        String wordCount = "";
        String status = "";
        if (count.find()) {
            wordCount = count.group(1);
            if (count.group(2) != null) status = count.group(2);
        }
        String category = text(doc, ".count-detail .text").replaceFirst("^类型[:：]", "");
        String image = image(attr(doc, ".summary-pic img", "src"));
        return book.withDetail(title.ownText(), author, image, category, status, wordCount,
                text(doc, ".summary-content .introduce"), text(doc, ".chapter-title a"), "");
    }

    @Override String image(String url) {
        return cover(url, "rs.sfacg.com", "rss.sfacg.com");
    }
}
