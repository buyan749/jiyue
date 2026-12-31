package com.jiyue.reader;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.util.Collections;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ReaderTextTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private static TextPaint paint() {
        TextPaint paint = new TextPaint();
        paint.setTextSize(20);
        return paint;
    }

    private static void assertHeading(String original, String expected) {
        String body = "🌙山路上起了风。";
        String source = original + body;
        ReaderText section = new ReaderText(source, "第一章 风起", paint(), 320);
        Spanned text = (Spanned) section.styled;
        assertEquals(expected + body, text.toString());
        StyleSpan[] bold = text.getSpans(0, text.length(), StyleSpan.class);
        RelativeSizeSpan[] size = text.getSpans(0, text.length(), RelativeSizeSpan.class);
        assertEquals(1, bold.length);
        assertEquals(Typeface.BOLD, bold[0].getStyle());
        assertEquals(1, size.length);
        assertEquals(1.3f, size[0].getSizeChange(), 0f);
        assertEquals(expected.length() - 1, text.getSpanEnd(size[0]));
        assertEquals(text.getSpanEnd(size[0]), text.getSpanEnd(bold[0]));
        assertEquals(expected.length(), section.layoutOffset(original.length()));
        for (int i = 0; i <= source.length(); i++) {
            assertEquals(i, section.sourceOffset(section.layoutOffset(i)));
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "mdpi")
    public void newDefaultsAndSavedTypographyUseTheRightUnits() {
        Context context = RuntimeEnvironment.getApplication();
        ReadingSettings defaults = new ReadingSettings(context);
        assertEquals(20, defaults.size);
        assertEquals(20, defaults.marginDp);
        assertEquals(20, ReadingSettings.MARGINS[defaults.marginStep()]);
        assertEquals(1.4f, defaults.lineHeight(context), 0f);

        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit()
                .putInt("size", 25).putInt("margin", 36).putInt("lineStep", 5).apply();
        ReadingSettings saved = new ReadingSettings(context);
        assertEquals(25, saved.size);
        assertEquals(36, saved.marginDp);
        TextPaint paint = paint();
        paint.setTextSize(25);
        Paint.FontMetricsInt fm = paint.getFontMetricsInt();
        float expected = (fm.descent - fm.ascent) * 1.65f;
        saved.toggleNight();
        assertEquals(expected, new ReadingSettings(context).lineHeight(context) * 25, .01f);
        saved.selectLineStep(2);
        saved.save();
        assertEquals(1.6f, new ReadingSettings(context).lineHeight(context), 0f);
    }

    @Test public void reusesOpeningHeadingAcrossSpacingNumberAndLineBreakVariations() {
        for (String heading : new String[]{"第一章 风起\n", "\n　第一章　风 起 \n",
                "第１章：风起\n", "第一章\n风起\n", "第一章\n\n　风起\n"}) {
            assertHeading(heading, heading);
        }
    }

    @Test public void suppliesOnlyTheMissingPartAndLeavesProseAlone() {
        assertHeading("", "第一章 风起\n");
        assertHeading("第一章\n", "第一章 风起\n");
        assertHeading("风起\n", "第一章 风起\n");
        String prose = "第一章讲的是山路。\n第二章才讲起风。";
        ReaderText chapter = new ReaderText(prose, "第一章 风起", paint(), 320);
        assertEquals("第一章 风起\n" + prose, chapter.styled.toString());
    }

    @Test public void unnumberedTitlesUseDirectoryOrderAndChunkBoundariesAreNotChapters() throws Exception {
        File dir = temp.newFolder();
        ChapterWriter writer = new ChapterWriter(dir);
        writer.start("序章");
        writer.append("那年夏天。");
        writer.start("风起");
        writer.append("风起\n" + String.join("", Collections.nCopies(4000, "山路上起了风。")));
        writer.finish("山间");
        Book book = Book.load(dir);
        assertEquals(3, book.chapterCount());
        assertEquals("序章\n那年夏天。", new ReaderText(book, 0, book.readChapter(0), paint(), 320, 1.4f).styled.toString());
        ReaderText chapter = new ReaderText(book, 1, book.readChapter(1), paint(), 320, 1.4f);
        assertTrue(chapter.styled.toString().startsWith("第2章 风起\n山路"));
        ReaderText rest = new ReaderText(book, 2, book.readChapter(2), paint(), 320, 1.4f);
        assertFalse(rest.hasHeading);
        assertEquals(rest.source, rest.styled.toString());
    }
}
