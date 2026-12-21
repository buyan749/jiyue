package com.jiyue.reader;

import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.LeadingMarginSpan;
import android.text.style.LineHeightSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;

/** Layout-only styling keeps page anchors and spoken ranges in the original text. */
final class ReaderText {
    static CharSequence style(String text, String title, TextPaint paint, int width) {
        SpannableString styled = new SpannableString(text);
        int firstEnd = text.indexOf('\n');
        if (firstEnd < 0) firstEnd = text.length();
        title = title.replace('　', ' ').trim();
        int body = 0;
        if (!title.isEmpty() && title.equals(text.substring(0, firstEnd).replace('　', ' ').trim())) {
            styled.setSpan(new StyleSpan(Typeface.BOLD), 0, firstEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            styled.setSpan(new RelativeSizeSpan(1.16f), 0, firstEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            body = firstEnd + 1;
        }
        if (body >= text.length()) return styled;

        int indent = Math.round(2 * paint.getTextSize());
        if (width > 0) indent = Math.min(indent, width / 2);
        styled.setSpan(new ParagraphSpacing(Math.round(paint.getTextSize() * .25f)),
                body, text.length(), Spanned.SPAN_PARAGRAPH);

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
        return styled;
    }

    private static final class ParagraphSpacing implements LineHeightSpan {
        final int gap;

        ParagraphSpacing(int gap) { this.gap = gap; }

        @Override public void chooseHeight(CharSequence text, int start, int end, int spanTop,
                                           int lineTop, Paint.FontMetricsInt fm) {
            if (!betweenParagraphs(text, start, end)) return;
            fm.descent += gap;
            fm.bottom += gap;
        }
    }

    // Layout excludes line spacing from highlights, but counts LineHeightSpan as part of the glyphs.
    static int paragraphGap(Layout layout, int line) {
        CharSequence text = layout.getText();
        int end = layout.getLineEnd(line);
        if (!(text instanceof Spanned) || !betweenParagraphs(text, layout.getLineStart(line), end)) return 0;
        ParagraphSpacing[] spans = ((Spanned) text).getSpans(end - 1, end, ParagraphSpacing.class);
        return spans.length == 0 ? 0 : spans[0].gap;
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
