// Copyright (C) 2026 Christian Kierdorf
// SPDX-License-Identifier: GPL-3.0-or-later

package de.schliweb.makeacopy.utils.export;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;

/** Opens the package-private {@link PdfWriter}: black and white A4 pages with text runs. */
public final class ScanWriter {
  private static final double WIDTH = 595.28;
  private static final double HEIGHT = 841.89;

  /** A line: its text, its box's left and baseline in pixels from the top left, size, width. */
  public record Line(String text, float x, float y, float size, float width) {}

  private final PdfWriter out;

  public ScanWriter(OutputStream stream) throws IOException {
    out = new PdfWriter(stream, "FindAPage samples");
  }

  public void page(byte[] packedRows, int width, int height, List<Line> lines) throws IOException {
    StringBuilder c = new StringBuilder();
    c.append("q ").append(PdfWriter.num(WIDTH)).append(" 0 0 ").append(PdfWriter.num(HEIGHT));
    c.append(" 0 0 cm /Im0 Do Q\nq ");
    c.append(String.format(Locale.ROOT, "%.6f 0 0 %.6f 0 0 cm\n", WIDTH / width, HEIGHT / height));
    for (Line line : lines) {
      float scale = line.width / GlyphlessFont.width(line.text, line.size);
      c.append("BT 3 Tr /F1 ").append(PdfWriter.num(line.size)).append(" Tf ");
      c.append(String.format(Locale.ROOT, "%.4f 0 0 1 %.2f %.2f Tm <", scale, line.x, height - line.y));
      for (char ch : line.text.toCharArray()) c.append(String.format(Locale.ROOT, "%04X", (int) ch));
      c.append("> Tj ET\n");
    }
    c.append("Q\n");
    out.addPage(WIDTH, HEIGHT, PdfWriter.Image.bilevel(packedRows, width, height), c.toString());
  }

  public void finish() throws IOException {
    out.finish();
  }
}
