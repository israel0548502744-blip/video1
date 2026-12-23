package com.vidzy.app.engine;
import java.nio.*; import java.nio.file.*;
public class T5Native {
  static native float[] encode(String p, String t, int max, boolean pad, int threads, int[] info);
  static native String lastError();
  public static void main(String[] a) throws Exception {
    System.load(a[0]);
    int[] i = new int[3];
    float[] m = encode(a[1], a[2], 64, false, 4, i); if (m == null) { System.out.println("ERR " + lastError()); System.exit(1); }
    int rows = i[0], real = i[1], dim = i[2];
    float[] p = encode(a[1], a[2], 64, true, 4, i); if (p == null) { System.out.println("ERR " + lastError()); System.exit(1); }
    double d = 0; for (int k = 0; k < m.length; k++) d = Math.max(d, Math.abs(m[k] - p[k]));
    System.out.println("rows " + rows + " real " + real + " dim " + dim + "; padded rows " + i[0] + " real " + i[1] + "; max diff on real rows " + d);
    ByteBuffer b = ByteBuffer.allocate(m.length * 4).order(ByteOrder.LITTLE_ENDIAN); b.asFloatBuffer().put(m); Files.write(Paths.get(a[3]), b.array());
    float[] bad = encode("/nonexistent.gguf", "x", 64, false, 4, i); System.out.println("missing file -> " + (bad == null ? lastError() : "??"));
    float[] lng = encode(a[1], "fox ".repeat(300), 64, false, 4, i); System.out.println("long prompt rows " + i[0] + " " + (lng != null));
  }
}
