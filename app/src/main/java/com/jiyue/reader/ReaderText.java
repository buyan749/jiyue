package com.jiyue.reader;

import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.LeadingMarginSpan;
import android.text.style.LineHeightSpan;
import android.text.style.MetricAffectingSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.ScaleXSpan;
import android.text.style.StyleSpan;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A missing heading or part of it is added only to the layout, never to the book. */
final class ReaderText {
    private static final float TITLE_SCALE = 1.3f;
    private static final Pattern NUMBER = Pattern.compile(
            "^(?:第\\s*[零〇一二两三四五六七八九十百千万0-9０-９]+\\s*[章节節卷回部篇]|chapter\\s*(?:[0-9]+|[ivxlcdm]+))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}\uFEFF\u200B]+");
    private static final Pattern PART = Pattern.compile("(.+)（([0-9]{1,5})）$");

    final String source;
    final CharSequence styled;
    final boolean hasHeading;
    private final int insertAt, added, headingEnd;

    ReaderText(Book book, int chapter, String source, TextPaint paint, int width, float lineHeight) {
        this(source, chapterTitle(book, chapter), paint, width, lineHeight);
    }

    ReaderText(String source, String title, TextPaint paint, int width) {
        this(source, title, paint, width, ReadingSettings.DEFAULT_LINE_HEIGHT);
    }

    private ReaderText(String source, String title, TextPaint paint, int width, float lineHeight) {
        this.source = source;
        Heading heading = heading(source, title);
        insertAt = heading.insertAt;
        added = heading.extra.length();
        headingEnd = heading.end;
        hasHeading = headingEnd > 0;
        String display = source;
        if (added > 0) display = source.substring(0, insertAt) + heading.extra + source.substring(insertAt);
        styled = style(display, headingEnd, paint, width, lineHeight);
    }

    int sourceOffset(int displayed) {
        return displayed < insertAt ? displayed : Math.max(insertAt, displayed - added);
    }

    int layoutOffset(int original) {
        return original < insertAt ? original : original + added;
    }

    private static String chapterTitle(Book book, int chapter) {
        String title = book.chapterTitle(chapter).replace('　', ' ').trim();
        // ChapterWriter splits long local chapters into numbered storage chunks.
        if (!book.isOnline() && chapter > 0 && book.chapterLength(chapter - 1) >= Book.CHUNK_SIZE / 2) {
            Matcher part = PART.matcher(title);
            if (part.matches()) {
                int previous = Integer.parseInt(part.group(2)) - 1;
                String base = part.group(1);
                String before = previous == 1 ? base : base + "（" + previous + "）";
                if (before.equals(book.chapterTitle(chapter - 1).replace('　', ' ').trim())) return "";
            }
        }
        if (title.isEmpty() || "正文".equals(title)) return "";
        if (book.chapterCount() > 1 && !NUMBER.matcher(title).find()
                && !title.matches("^(?:[0-9０-９]|序|前言|楔子|引子|尾声|后记|番外|终章|卷|附录|目录|完本).*")) {
            return "第" + (chapter + 1) + "章 " + title;
        }
        return title;
    }

    private static String compact(String value) {
        return SPACES.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC))
                .replaceAll("").toLowerCase(Locale.ROOT);
    }

    private static final class Heading {
        final int end, insertAt;
        final String extra;

        Heading(int end) { this(end, 0, ""); }

        Heading(int end, int insertAt, String extra) {
            this.end = end;
            this.insertAt = insertAt;
            this.extra = extra;
        }
    }

    private static int lineEnd(String text, int start) {
        int end = text.indexOf('\n', start);
        return end < 0 ? text.length() : end;
    }

    // Only inspect the opening lines. Do not normalize or copy a whole long paragraph.
    private static Heading heading(String text, String title) {
        int start = 0;
        while (start < text.length() && (Character.isWhitespace(text.charAt(start))
                || Character.isSpaceChar(text.charAt(start)) || text.charAt(start) == '\uFEFF')) start++;
        int end = lineEnd(text, start);
        String first = end - start > 300 ? "" : compact(text.substring(start, end));
        if (!first.isEmpty() && first.equals(compact(title))) return new Heading(end);

        Matcher number = NUMBER.matcher(title);
        String label = number.find() ? number.group() : "";
        String name = title.substring(label.length()).replaceFirst("^[\\s:：、.·—-]+", "");
        String key = compact(name);
        if (!label.isEmpty() && !key.isEmpty() && first.equals(key)) {
            // The body already starts with the name, but only the directory has the number.
            String prefix = label + " ";
            return new Heading(end + prefix.length(), start, prefix);
        }
        Matcher embedded = NUMBER.matcher(first);
        if (embedded.find()) {
            String rest = first.substring(embedded.end()).replaceFirst("^[:、.·—-]+", "");
            if (rest.isEmpty() && !key.isEmpty()) {
                // Some EPUBs put the number and name on separate lines.
                int next = end;
                while (next < text.length() && Character.isWhitespace(text.charAt(next))) next++;
                int last = lineEnd(text, next);
                if (last - next <= 300 && compact(text.substring(next, last)).equals(key)) return new Heading(last);
                return new Heading(end + 1 + name.length(), end, " " + name);
            }
            if (rest.equals(key) || !first.matches(".*[。！？!?；;，,]$")) return new Heading(end);
        }
        if (title.isEmpty()) return new Heading(0);
        return new Heading(title.length(), 0, title + "\n");
    }

    private static CharSequence style(String text, int heading, TextPaint paint, int width, float lineHeight) {
        SpannableString styled = new SpannableString(text);
        int body = 0;
        if (heading > 0) {
            styled.setSpan(new StyleSpan(Typeface.BOLD), 0, heading, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new RelativeSizeSpan(TITLE_SCALE), 0, heading, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            // Suppress imported paragraph indents in the title without removing source characters.
            for (int start = 0; start < heading; start = lineEnd(text, start) + 1) {
                int first = skipSpaces(text, start);
                if (first > start) styled.setSpan(new ScaleXSpan(0), start, first, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            body = Math.min(heading + 1, text.length());
        }
        styled.setSpan(new ParagraphSpacing(heading, paint.getTextSize(), lineHeight),
                0, text.length(), Spanned.SPAN_PARAGRAPH);
        if (body >= text.length()) return styled;

        int indent = Math.round(2 * paint.getTextSize());
        if (width > 0) indent = Math.min(indent, width / 2);

        // A single span can indent a run of paragraphs with the same existing whitespace.
        int run = body, margin = 0;
        for (int start = body; start < text.length(); ) {
            int first = skipSpaces(text, start);
            int existing = first == start ? 0 : Math.round(Layout.getDesiredWidth(text, start, first, paint));
            int needed = Math.max(0, indent - existing);
            if (needed != margin) {
                if (margin > 0) styled.setSpan(new LeadingMarginSpan.Standard(margin, 0),
                        run, start, Spanned.SPAN_PARAGRAPH);
                run = start;
                margin = needed;
            }
            int end = text.indexOf('\n', first);
            if (end < 0) break;
            start = end + 1;
        }
        if (margin > 0) styled.setSpan(new LeadingMarginSpan.Standard(margin, 0),
                run, text.length(), Spanned.SPAN_PARAGRAPH);
        return width > 0 ? justify(styled, body, paint, width) : styled;
    }

    static StaticLayout layout(CharSequence text, TextPaint paint, int width) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build();
    }

    // Measure natural wraps first. Metric spans keep drawing, selection and speech on the
    // same Android layout without adding space characters to the book or splitting emoji.
    private static CharSequence justify(SpannableString natural, int body, TextPaint paint, int width) {
        Layout lines = layout(natural, paint, width);
        SpannableString result = null;
        String text = natural.toString();
        for (int line = 0; line < lines.getLineCount() - 1; line++) {
            int start = lines.getLineStart(line), end = lines.getLineEnd(line);
            if (start < body || end <= start || text.charAt(end - 1) == '\n'
                    || lines.getParagraphDirection(line) != Layout.DIR_LEFT_TO_RIGHT
                    || lines.getLineContainsTab(line)) continue;
            start = skipSpaces(text, start);
            end = lines.getLineVisibleEnd(line);
            if (start >= end) continue;
            // getLineRight counts the leading margin twice on Android 8.
            float spare = width - lines.getLineMax(line);
            int count = text.codePointCount(start, end);
            if (count < 2 || spare < .5f) continue;
            // Leave a subpixel for rounding. Avoid large gaps on narrow columns or before long words.
            float extra = Math.min(.25f, (spare - .25f) / (count * paint.getTextSize()));
            if (result == null) result = new SpannableString(natural);
            result.setSpan(new Tracking(extra), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return result == null ? natural : result;
    }

    private static final class Tracking extends MetricAffectingSpan {
        private final float extra;

        Tracking(float extra) { this.extra = extra; }

        @Override public void updateMeasureState(TextPaint paint) {
            paint.setLetterSpacing(paint.getLetterSpacing() + extra);
        }

        @Override public void updateDrawState(TextPaint paint) { updateMeasureState(paint); }
    }

    private static final class ParagraphSpacing implements LineHeightSpan {
        final int heading, height, gap, titleGap;

        ParagraphSpacing(int heading, float size, float lineHeight) {
            this.heading = heading;
            height = Math.round(size * lineHeight);
            gap = Math.round(size * .7f);
            titleGap = Math.round(size);
        }

        @Override public void chooseHeight(CharSequence text, int start, int end, int spanTop,
                                           int lineTop, Paint.FontMetricsInt fm) {
            int extra = 0;
            if (start < heading) {
                if (end > heading && end < text.length()) extra = titleGap;
            } else {
                // Line height is measured in em, independent of the font's built-in leading.
                extra = Math.max(0, height - (fm.descent - fm.ascent));
                if (betweenParagraphs(text, start, end)) extra += gap;
            }
            fm.descent += extra;
            fm.bottom += extra;
        }
    }

    // Android includes LineHeightSpan whitespace in its selection path.
    int glyphBottom(Layout layout, int line) {
        float scale = layout.getLineStart(line) < headingEnd ? TITLE_SCALE : 1f;
        return Math.min(layout.getLineBottom(line), layout.getLineBaseline(line)
                + (int) Math.ceil(layout.getPaint().descent() * scale));
    }

    private static boolean betweenParagraphs(CharSequence text, int start, int end) {
        if (end <= start + 1 || end >= text.length() || text.charAt(end - 1) != '\n') return false;
        int next = skipSpaces(text, end);
        return next < text.length() && text.charAt(next) != '\n' && skipSpaces(text, start) < end - 1;
    }

    private static int skipSpaces(CharSequence text, int at) {
        while (at < text.length()) {
            char c = text.charAt(at);
            if (c == '\n' || !(Character.isWhitespace(c) || Character.isSpaceChar(c))) break;
            at++;
        }
        return at;
    }
}
