package com.jiyue.reader;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 发现页的独立数据源。列表和详情在后台线程加载，游标只用于原查询。 */
interface RankProvider {
    String id();
    String name();
    List<RankBoard> catalog();
    RankPage loadPage(RankQuery query, String cursor) throws IOException;
    RankBook loadDetail(RankBook book) throws IOException;
    byte[] loadCover(RankBook book) throws IOException;

    static List<RankProvider> builtIns() {
        return Collections.unmodifiableList(Arrays.asList(
                new FanqieRank(), new ZonghengRank(),
                new JinjiangRank(), new SfacgRank()));
    }
}
