package com.example.myapplication.ime;

import java.io.*;
import java.util.List;

/** CPU reference inference for the weight-quantized experimental ranker. */
final class QuantizedCorrection implements PinyinCorrection.Ranker {
    private final float[] letters, conv1, bias1, conv2, bias2, hanzi, hidden, bias, out;
    private final float intercept;

    QuantizedCorrection(InputStream input) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(input))) {
            if (in.readInt() != 0x50435231) throw new IOException("Unknown correction model");
            float threshold = in.readFloat();
            letters = read(in,27*8);
            conv1 = read(in,8*8*3);
            bias1 = read(in,8);
            conv2 = read(in,8*8*3);
            bias2 = read(in,8);
            hanzi = read(in,256*8);
            hidden = read(in,42*16);
            bias = read(in,16);
            out = read(in,16);
            intercept = read(in,1)[0] - threshold;
            if (in.read() != -1) throw new IOException("Invalid correction model length");
        }
    }

    private static float[] read(DataInputStream in, int size) throws IOException {
        float scale = in.readFloat();
        float[] result = new float[size];
        for (int i=0; i<size; i++) result[i] = scale * in.readByte();
        return result;
    }

    private static float[] convolve(float[] x, float[] kernel, float[] bias) {
        float[] result = new float[16*8];
        for (int t=0; t<16; t++) {
            for (int o=0; o<8; o++) {
                float sum = bias[o];
                for (int k=0; k<3; k++) {
                    int pos=t+k-1;
                    if (pos<0 || pos>=16) continue;
                    for (int i=0; i<8; i++) sum += x[pos*8+i]*kernel[(o*8+i)*3+k];
                }
                result[t*8+o] = Math.max(0,sum);
            }
        }
        return result;
    }

    private void encode(String key, float[] dest, int offset) {
        float[] sequence = new float[16*8];
        for (int i=0; i<key.length() && i<16; i++) {
            System.arraycopy(letters,(key.charAt(i)-'a'+1)*8,sequence,i*8,8);
        }
        float[] values = convolve(convolve(sequence,conv1,bias1),conv2,bias2);
        for (int i=0; i<8; i++) {
            float max = 0;
            for (int t=0; t<16; t++) max = Math.max(max,values[t*8+i]);
            dest[offset+i] = max;
        }
    }

    private void encodeWord(String text, float[] dest, int offset) {
        for (int j=0; j<8; j++) dest[offset+j]=0;
        int pos=0;
        for (int i=0; pos<text.length() && i<8; i++) {
            int c=text.codePointAt(pos);
            int bucket=(1+c%255)*8;
            for (int j=0; j<8; j++) dest[offset+j]+=hanzi[bucket+j]/8;
            pos += Character.charCount(c);
        }
    }

    @Override public void rank(String input, String previous, List<PinyinCorrection.Hit> hits) {
        if (hits.isEmpty()) return;
        float[] x = new float[42];
        encode(input,x,0);
        encodeWord(previous,x,24);
        for (PinyinCorrection.Hit hit : hits) {
            encode(hit.reading,x,8);
            encodeWord(hit.text,x,16);
            System.arraycopy(hit.features,0,x,32,10);
            double score = intercept + 8*hit.features[1];
            for (int i=0; i<16; i++) {
                float sum = bias[i];
                for (int j=0; j<42; j++) sum += x[j]*hidden[i*42+j];
                score += Math.max(0,sum)*out[i];
            }
            hit.score = score;
        }
    }
}
