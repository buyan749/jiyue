package com.jiyue.reader;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DiscoverRankTest {
    private static final class Fixture extends RankHttp {
        String url, form, body;

        @Override JSONObject json(String url, String host, String form) throws IOException {
            this.url = url;
            this.form = form;
            try {
                return new JSONObject(body);
            } catch (Exception e) {
                throw new IOException(e);
            }
        }

        @Override Document html(String url, String host) {
            this.url = url;
            return Jsoup.parse(body, url);
        }

        @Override String jinjiangList(String url) {
            this.url = url;
            return body;
        }
    }

    private static RankQuery query(String provider, String board) {
        return new RankQuery(provider, board, Collections.emptyMap());
    }

    @Test public void fourSitesAndRestrictedAddresses() throws Exception {
        List<String> ids = RankProvider.builtIns().stream().map(RankProvider::id).collect(Collectors.toList());
        assertEquals(Arrays.asList("fanqie", "zongheng", "jjwxc", "sfacg"), ids);
        for (String invalid : Arrays.asList("http://fanqienovel.com/", "https://fanqienovel.com.test/",
                "https://user@fanqienovel.com/", "https://fanqienovel.com:8443/")) {
            assertThrows(IOException.class, () -> RankHttp.safeUrl(invalid, "fanqienovel.com"));
        }
    }

    @Test public void fanqieUsesVersionAndLoadsPlainTextFromDetail() throws Exception {
        Fixture http = new Fixture();
        FanqieRank provider = new FanqieRank(http);
        RankQuery query = new RankQuery(provider.id(), "1_1", Collections.singletonMap("category", "258"));
        http.body = "{code:0,data:{rankVersion:123,total_num:2,book_list:["
                + "{bookId:'7682352528746368025',currentPos:1,bookName:'旧\\ue423',author:'甲',wordNumber:99}]}}";
        RankPage first = provider.loadPage(query, null);
        assertEquals("1:123", first.nextCursor);
        assertEquals("", first.books.get(0).title);
        assertTrue(http.url.contains("category_id=258"));
        http.body = "{code:0,data:{rankVersion:123,total_num:2,book_list:["
                + "{bookId:'2',currentPos:2,bookName:'新书',author:'乙'}]}}";
        assertNull(provider.loadPage(query, first.nextCursor).nextCursor);
        assertTrue(http.url.contains("rank_version=123"));
        http.body = "<div class=info-name><h1>新书</h1></div><span class=author-name-text>作者</span>";
        RankBook detail = provider.loadDetail(first.books.get(0));
        assertEquals("新书", detail.title);
        assertEquals("作者", detail.author);
        assertEquals("99字", detail.wordCount);
    }

    @Test public void zonghengPreservesRankAndRecognizesEmptyResponse() throws Exception {
        Fixture http = new Fixture();
        ZonghengRank provider = new ZonghengRank(http);
        RankQuery query = new RankQuery(provider.id(), "5", Collections.singletonMap("period", "2"));
        http.body = "{code:0,result:{pageNum:2,pageSize:20,rankCount:21,resultList:["
                + "{bookId:8,orderNo:21,bookName:'作品',pseudonym:'作者',number:12}]}}";
        RankPage page = provider.loadPage(query, "2");
        assertEquals(21, page.books.get(0).rank);
        assertNull(page.nextCursor);
        assertTrue(http.form.contains("period=2"));
        http.body = "{code:0,result:{pageNum:1,pageSize:20,rankCount:0,resultList:[]}}";
        assertTrue(provider.loadPage(query, null).books.isEmpty());
        http.body = "{code:0,result:{pageNum:1}}";
        assertThrows(IOException.class, () -> provider.loadPage(query, null));
    }

    @Test public void jinjiangRetainsAllRowsAndSeparatesChannels() throws Exception {
        Fixture http = new Fixture();
        JinjiangRank provider = new JinjiangRank(http);
        StringBuilder rows = new StringBuilder();
        for (int i = 1; i <= 251; i++) {
            rows.append("<tr><td>").append(i).append("</td><td><a href='oneauthor.php?authorid=3'>甲</a></td>")
                    .append("<td><a href='onebook.php?novelid=").append(i).append("'>作品</a></td>")
                    .append("<td>都市</td><td>连载</td><td>100</td><td>200</td></tr>");
        }
        http.body = rows.toString();
        RankPage page = provider.loadPage(query(provider.id(), "5"), null);
        assertEquals(251, page.books.size());
        assertEquals(251, page.books.get(250).rank);
        http.body = "<div class=halfcol><span class=listtitle>【百合排行】</span><li><a href='/book2/9'>甲</a></li></div>"
                + "<div class=halfcol><span class=listtitle>【原创排行】</span><li><a href='/book2/1'>乙</a></li></div>";
        page = provider.loadPage(new RankQuery(provider.id(), "5", Collections.singletonMap("channel", "baihe")), null);
        assertEquals(1, page.books.size());
        assertEquals("9", page.books.get(0).id);
    }

    @Test public void sfacgReadsOnlySelectedBoardAndUpgradesBookLinks() throws Exception {
        Fixture http = new Fixture();
        SfacgRank provider = new SfacgRank(http);
        http.body = "<ul class=bd_PHB><li class=bd_PHB_li1>SF轻小说月度月票榜</li>"
                + "<li class=bd_PHB_list><span>1</span><span><a href='http://book.sfacg.com/Novel/9/'>甲</a></span>10</li></ul>"
                + "<ul class=bd_PHB><li class=bd_PHB_li1>SF轻小说月度热销榜</li>"
                + "<li class=bd_PHB_list><span>1</span><span><a href='http://book.sfacg.com/Novel/8/'>乙</a></span></li></ul>";
        RankPage page = provider.loadPage(query(provider.id(), "ticket"), null);
        assertEquals(1, page.books.size());
        assertEquals("https://book.sfacg.com/Novel/9/", page.books.get(0).url);
        assertEquals("10", page.books.get(0).score);
    }
}
