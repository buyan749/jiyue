package com.jiyue.reader;

final class RankBook {
    final String providerId;
    final String id;
    final String url;
    final int rank;
    final String title;
    final String author;
    final String cover;
    final String category;
    final String status;
    final String wordCount;
    final String intro;
    final String latestChapter;
    final String updateTime;
    final String score;

    RankBook(String providerId, String id, String url, int rank, String title, String author,
             String cover, String category, String status, String wordCount, String intro,
             String latestChapter, String updateTime, String score) {
        this.providerId = providerId;
        this.id = id;
        this.url = url;
        this.rank = rank;
        this.title = title;
        this.author = author;
        this.cover = cover;
        this.category = category;
        this.status = status;
        this.wordCount = wordCount;
        this.intro = intro;
        this.latestChapter = latestChapter;
        this.updateTime = updateTime;
        this.score = score;
    }

    RankBook withDetail(String title, String author, String cover, String category, String status,
                        String wordCount, String intro, String latestChapter, String updateTime) {
        return new RankBook(providerId, id, url, rank, value(title, this.title),
                value(author, this.author), value(cover, this.cover), value(category, this.category),
                value(status, this.status), value(wordCount, this.wordCount), value(intro, this.intro),
                value(latestChapter, this.latestChapter), value(updateTime, this.updateTime), score);
    }

    private static String value(String detail, String original) {
        return detail.isEmpty() ? original : detail;
    }

    String key() {
        return providerId + "/" + id;
    }

    RankBook merge(RankBook detail) {
        return withDetail(detail.title, detail.author, detail.cover, detail.category, detail.status,
                detail.wordCount, detail.intro, detail.latestChapter, detail.updateTime);
    }
}
