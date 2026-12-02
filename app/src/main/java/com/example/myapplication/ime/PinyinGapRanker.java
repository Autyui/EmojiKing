package com.example.myapplication.ime;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StreamCorruptedException;
import java.util.Arrays;

/** PGM1 漏键评分器。一次查询内复用拼音编码，查询之间只保留权重与工作缓冲。 */
final class PinyinGapRanker {
    private static final int STEPS = 18, EMBED = 24, CHANNELS = 64, LETTERS = 26;
    private final byte[] embedding = new byte[29 * EMBED];
    private final float embeddingScale, cutoff, calibration;
    private final Layer first, second, gaps, hidden, output;
    private final float[] work = new float[STEPS * CHANNELS];
    private final byte[] quantized = new byte[(STEPS + 2) * CHANNELS];
    private final float[] lifts = new float[(STEPS - 1) * LETTERS];
    private String previous;

    PinyinGapRanker(InputStream input, float calibration) throws IOException {
        DataInputStream in = new DataInputStream(input);
        if (in.readInt() != 0x50474d31) throw new StreamCorruptedException("Invalid PGM1 header");
        cutoff = number(in);
        this.calibration = calibration;
        embeddingScale = scale(in);
        in.readFully(embedding);
        first = new Layer(in, EMBED, CHANNELS, 3);
        second = new Layer(in, CHANNELS, CHANNELS, 3);
        gaps = new Layer(in, 2 * CHANNELS, LETTERS, 1);
        hidden = new Layer(in, 9, 16, 1);
        output = new Layer(in, 16, 1, 1);
        if (in.read() != -1) throw new StreamCorruptedException("Trailing PGM1 data");
    }

    private static float number(DataInputStream in) throws IOException {
        float value = Float.intBitsToFloat(Integer.reverseBytes(in.readInt()));
        if (Float.isNaN(value) || Float.isInfinite(value))
            throw new StreamCorruptedException("Non-finite PGM1 value");
        return value;
    }

    private static float scale(DataInputStream in) throws IOException {
        float value = number(in);
        if (value <= 0) throw new StreamCorruptedException("Invalid PGM1 scale");
        return value;
    }

    private static final class Layer {
        final int width;
        final float weightScale;
        final byte[] weight;
        final float[] bias;

        Layer(DataInputStream in, int inputs, int outputs, int kernel) throws IOException {
            width = inputs * kernel;
            weightScale = scale(in);
            weight = new byte[outputs * width];
            in.readFully(weight);
            // PyTorch 卷积权重顺序为 [输出,输入,卷积位置]，按连续窗口排列以复用点积。
            if (kernel > 1) {
                byte[] block = new byte[width];
                for (int o = 0; o < outputs; o++) {
                    int start = o * width;
                    for (int i = 0; i < inputs; i++)
                        for (int k = 0; k < kernel; k++)
                            block[k * inputs + i] = weight[start + i * kernel + k];
                    System.arraycopy(block, 0, weight, start, width);
                }
            }
            float biasScale = scale(in);
            bias = new float[outputs];
            for (int o = 0; o < outputs; o++) bias[o] = in.readByte() * biasScale;
        }

        void apply(byte[] input, float inputScale, int rows, int stride, float[] dest, boolean relu) {
            float multiplier = inputScale * weightScale;
            int offset = 0;
            for (int r = 0; r < rows; r++) {
                int start = r * stride;
                for (int o = 0; o < bias.length; o++) {
                    int w = o * width, sum = 0;
                    for (int i = 0; i < width; i++) sum += input[start + i] * weight[w + i];
                    float value = sum * multiplier + bias[o];
                    dest[offset++] = relu ? Math.max(0, value) : value;
                }
            }
        }
    }

    private float quantize(int length, int pad) {
        float maximum = 0;
        for (int i = 0; i < length; i++) maximum = Math.max(maximum, Math.abs(work[i]));
        float scale = Math.max(maximum / 127f, 1e-9f);
        Arrays.fill(quantized, 0, pad, (byte) 0);
        for (int i = 0; i < length; i++)
            quantized[pad + i] = (byte) Math.rint(work[i] / scale);
        Arrays.fill(quantized, pad + length, pad * 2 + length, (byte) 0);
        return scale;
    }

    private void encode(String raw) {
        for (int i = 0; i < STEPS; i++) {
            int id = i == 0 ? 27 : i <= raw.length() ? raw.charAt(i - 1) - 'a' + 1
                    : i == raw.length() + 1 ? 28 : 0;
            for (int c = 0; c < EMBED; c++)
                work[i * EMBED + c] = embedding[id * EMBED + c] * embeddingScale;
        }
        first.apply(quantized, quantize(STEPS * EMBED, EMBED), STEPS, EMBED, work, true);
        second.apply(quantized, quantize(STEPS * CHANNELS, CHANNELS), STEPS, CHANNELS, work, true);
        int positions = raw.length() + 1, count = positions * LETTERS;
        gaps.apply(quantized, quantize(STEPS * CHANNELS, 0), positions, CHANNELS, lifts, false);
        float highest = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) highest = Math.max(highest, lifts[i]);
        double sum = 0;
        for (int i = 0; i < count; i++) sum += Math.exp(lifts[i] - highest);
        float meanLog = (float) Math.log(sum / count);
        for (int i = 0; i < count; i++)
            lifts[i] = Math.max(-6, Math.min(6, (lifts[i] - highest) - meanLog));
        previous = raw;
    }

    double score(String raw, PinyinCorrection.Hit hit, int boundaryMask, double logShare) {
        String reading = hit.reading;
        if (hit.features[7] != 1 || reading.startsWith(raw)) return hit.score;
        if (!raw.equals(previous)) encode(raw);
        int length = raw.length(), pos = 0;
        while (reading.charAt(pos) == raw.charAt(pos)) pos++;
        char inserted = reading.charAt(pos);
        // 删除一段连续相同字母的任一位置，都会产生同一个输入串。
        int firstPos = pos;
        while (firstPos > 0 && reading.charAt(firstPos - 1) == inserted) firstPos--;
        int chosen = firstPos;
        float bonus = lifts[firstPos * LETTERS + inserted - 'a'];
        for (int p = firstPos + 1; p <= pos; p++) {
            float value = lifts[p * LETTERS + inserted - 'a'];
            if (value > bonus) {
                chosen = p;
                bonus = value;
            }
        }
        work[0] = bonus / 6;
        work[1] = (float) chosen / length;
        work[2] = (float) length / 16;
        work[3] = hit.features[1];
        work[4] = hit.features[4];
        work[5] = (boundaryMask >>> chosen) & 1;
        work[6] = (boundaryMask >>> (chosen + 1)) & 1;
        work[7] = chosen == 0 || chosen == length ? 1 : 0;
        work[8] = firstPos != pos ? 1 : 0;
        hidden.apply(quantized, quantize(9, 0), 1, 9, work, true);
        output.apply(quantized, quantize(16, 0), 1, 16, work, false);
        double base = hit.score + work[0] - cutoff;
        double updated = base + calibration * logShare;
        return base >= 0 ? Math.max(0, updated) : Math.min(-1e-8, updated);
    }

    void finishQuery() {
        previous = null;
    }
}
