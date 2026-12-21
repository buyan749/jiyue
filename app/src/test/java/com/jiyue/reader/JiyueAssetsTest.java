package com.jiyue.reader;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class JiyueAssetsTest {
    private static final String[] LABELS = {"小燕 · 讯飞", "小张 · 讯飞", "一菲 · 讯飞",
            "云龙 · 搜狗", "诡叔 · 搜狗", "嘉林 · 搜狗", "铃兰 · 搜狗", "雅欣 · 搜狗",
            "师兄 · 腾讯", "师妹 · 腾讯"};
    private static final int[] IDS = {50001, 50002, 50003, 10001, 10002, 10003, 20001, 20002,
                                      100001, 100002};

    @Test public void packagedVoiceIdentitiesAndSeekablePreviews() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        assertEquals("com.jiyue.reader", context.getPackageName());
        AssetManager assets = context.getAssets();
        assertEquals(10, ReadingVoice.COUNT);
        assertEquals("jiyue-tts/shixiong.jyt", JiyueVoiceData.asset(8));
        assertEquals("jiyue-tts/shimei.jyt", JiyueVoiceData.asset(9));
        assertEquals(ReadingVoice.local(0), ReadAloudPreferences.selectedVoice(context));
        for (int sid = 0; sid < ReadingVoice.COUNT; sid++) {
            ReadingVoice voice = ReadingVoice.local(sid);
            assertEquals(LABELS[sid], voice.label());
            assertEquals(IDS[sid], JiyueVoiceData.id(sid));
            assertEquals(sid, JiyueVoiceData.slot(JiyueVoiceData.position(sid)));
            ReadAloudPreferences.saveSelectedVoice(context, voice);
            assertEquals(voice, ReadAloudPreferences.selectedVoice(context));
            try (DataInputStream in = new DataInputStream(assets.open(JiyueVoiceData.asset(sid)))) {
                byte[] header = new byte[16];
                in.readFully(header);
                ByteBuffer bytes = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
                assertEquals(sid < 3 ? "JYX1" : sid < 8 ? "JYS1" : "JYT1",
                        new String(header, 0, 4, StandardCharsets.US_ASCII));
                assertEquals(IDS[sid], bytes.getInt(4));
                assertEquals(bytes.getInt(8), in.available());
            }
            try (AssetFileDescriptor clip = assets.openFd("voice-previews/" + sid + ".wav")) {
                assertTrue(clip.getLength() > 32000);
            }
        }
    }

    @Test public void streamedVoiceAcceptsShortReadsAndRejectsInvalidData() throws Exception {
        System.loadLibrary("jiyue_tts");
        AssetManager assets = RuntimeEnvironment.getApplication().getAssets();
        int id = JiyueVoiceData.id(0);
        try (InputStream in = new FilterInputStream(assets.open(JiyueVoiceData.asset(0))) {
            @Override public int available() { return 0; }
            @Override public int read(byte[] data, int offset, int length) throws IOException {
                return super.read(data, offset, Math.min(length, 4093));
            }
        }; JiyueTts voice = JiyueTts.fromStream(id, in)) {
            assertEquals(16000, voice.sampleRate());
        }
        byte[] sample = new byte[32];
        try (DataInputStream in = new DataInputStream(assets.open(JiyueVoiceData.asset(0)))) {
            in.readFully(sample);
        }
        assertThrows(IOException.class, () -> JiyueTts.fromStream(id + 1, new ByteArrayInputStream(sample)));
        assertThrows(IOException.class, () -> JiyueTts.fromStream(id, new ByteArrayInputStream(sample)));
        ByteBuffer header = ByteBuffer.wrap(sample).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(8, Integer.MAX_VALUE);
        assertThrows(IOException.class, () -> JiyueTts.fromStream(id, new ByteArrayInputStream(sample)));
        header.putInt(8, 15);
        assertThrows(IOException.class, () -> JiyueTts.fromStream(id, new ByteArrayInputStream(sample)));
    }

    @Test public void nativeBatchReportsEachSentenceInTheSubmittedUtf16Text() throws Exception {
        JiyueSpeech.NativeModel model = new JiyueSpeech.NativeModel(
                RuntimeEnvironment.getApplication().getAssets());
        String chapter = "　他说：“好！”  🌙天色暗了……\r\n　价钱是12.50元。";
        try {
            for (int sid : new int[] {0, 3, 8}) {
                ReadingVoice voice = ReadingVoice.local(sid);
                SpeechSegmenter.Batch batch = new SpeechSegmenter.Batch(chapter,
                        SpeechSegmenter.firstAtOrAfter(chapter, 0, 0, voice), voice);
                assertEquals("他说：“好！”\n🌙天色暗了……\n价钱是12.50元。", batch.text);
                Set<Integer> starts = new HashSet<>();
                assertTrue(model.generate(batch.text, sid, 1f, (pcm, begin, end) -> {
                    assertTrue(begin >= 0 && begin < end && end <= batch.text.length());
                    assertFalse(batch.text.substring(begin, end).contains("\n"));
                    starts.add(begin);
                    return true;
                }));
                for (SpeechSegmenter.Segment segment : batch.sentences) {
                    assertTrue(voice.label() + " " + segment.text, starts.contains(batch.text.indexOf(segment.text)));
                }
            }
        } finally {
            model.release();
        }
    }

    @Test public void tencentRateMatchesPreviewAndJoinedPcmForEachVariant() throws Exception {
        AssetManager assets = RuntimeEnvironment.getApplication().getAssets();
        String text = "雨停了。" + SpeechSegmenter.JOIN + "出发吧。";
        for (int rate : new int[]{16000, 22050}) {
            JiyueSpeech.NativeModel model = new JiyueSpeech.NativeModel(assets, () -> rate);
            try {
                assertEquals(16000, model.sampleRate(0));
                assertEquals(16000, model.sampleRate(3));
                for (int sid : new int[]{8, 9}) {
                    assertEquals(rate, model.sampleRate(sid));
                    try (AssetFileDescriptor fd = assets.openFd(JiyueVoiceData.preview(sid, rate));
                         InputStream input = fd.createInputStream()) {
                        byte[] header = new byte[44];
                        assertEquals(44, input.read(header));
                        assertEquals(rate, ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(24));
                    }
                    Set<Integer> starts = new HashSet<>();
                    assertTrue(model.generate(text, sid, 1.25f, (pcm, begin, end) -> {
                        assertEquals(begin == 0 ? 4 : 9, end);
                        starts.add(begin);
                        return true;
                    }));
                    assertEquals(2, starts.size());
                    assertTrue(starts.contains(0) && starts.contains(5));
                }
            } finally {
                model.release();
            }
        }
    }

    @Test public void sogouNativePacketsMatchArm64ForAllFiveVoices() throws Exception {
        // Full native_read PCM16 sequences from the five original backends at 1x.
        int[] packets = {18, 17, 18, 19, 17};
        long[] checksums = {0x61976f6aL, 0xec9b7369L, 0x7ee4b2efL, 0x74735a57L, 0x4297d944L};
        String text = "今天天气很好，我们一起去公园散步。";
        JiyueSpeech.NativeModel model = new JiyueSpeech.NativeModel(
                RuntimeEnvironment.getApplication().getAssets());
        try {
            for (int i = 0; i < packets.length; i++) {
                CRC32 crc = new CRC32();
                int[] count = {0};
                assertTrue(model.generate(text, i + 3, 1f, (pcm, begin, end) -> {
                    assertEquals(0, begin);
                    assertEquals(text.length(), end);
                    assertEquals(3200, pcm.length);
                    count[0]++;
                    for (short sample : pcm) {
                        crc.update(sample);
                        crc.update(sample >> 8);
                    }
                    return true;
                }));
                assertEquals(packets[i], count[0]);
                assertEquals(checksums[i], crc.getValue());
            }
        } finally {
            model.release();
        }
    }

    @Test public void assetLoadingAndNativeRenderingAcrossAllTenVoices() throws Exception {
        JiyueSpeech.NativeModel model = new JiyueSpeech.NativeModel(
                RuntimeEnvironment.getApplication().getAssets());
        Set<Long> rendered = new HashSet<>();
        String text = "风吹过山谷，溪水静静流淌。";
        try {
            for (int sid : new int[] {8, 0, 3, 9, 1, 4, 2, 5, 6, 7}) {
                CRC32 crc = new CRC32();
                int[] frames = {0};
                assertTrue(model.generate(text, sid, 1f, (pcm, begin, end) -> {
                    assertEquals(0, begin);
                    assertEquals(text.length(), end);
                    frames[0] += pcm.length;
                    for (short sample : pcm) {
                        crc.update(sample);
                        crc.update(sample >> 8);
                    }
                    return true;
                }));
                assertTrue("Empty voice " + sid, frames[0] > 16000);
                assertTrue("Duplicate voice " + sid, rendered.add(crc.getValue()));
            }
            int[] calls = {0};
            assertFalse(model.generate(text, 8, 1.25f, (pcm, begin, end) -> ++calls[0] < 1));
            assertEquals(1, calls[0]);
            assertTrue(model.generate("继续。", 9, 1.5f, (pcm, begin, end) -> true));
        } finally {
            model.release();
        }
    }
}
