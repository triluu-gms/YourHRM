package vn.yourhrm.saas.internal.application.reporting;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import vn.yourhrm.saas.internal.domain.reporting.Cells;

/**
 * CSV, UTF-8 with a BOM so Excel opens Vietnamese text correctly, RFC 4180 quoting, formula-injection guard. Streams
 * straight to its target; the title lines are not written (a CSV is one table for machines and spreadsheets).
 */
final class CsvTableWriter implements TableWriter {

    private final boolean english;
    private final BufferedWriter out;
    private List<Header> headers = List.of();

    CsvTableWriter(boolean english, OutputStream target) {
        this.english = english;
        this.out = new BufferedWriter(new OutputStreamWriter(target, StandardCharsets.UTF_8));
    }

    @Override
    public void begin(List<String> titleLines, List<Header> headers) throws IOException {
        this.headers = headers;
        out.write('﻿');
        line(headers.stream().map(Header::label).toList());
    }

    @Override
    public void row(List<Object> values) throws IOException {
        List<String> cells = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            cells.add(Cells.text(values.get(i), headers.get(i).type(), english, false));
        }
        line(cells);
    }

    private void line(List<String> cells) throws IOException {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                out.write(',');
            }
            out.write(Cells.csv(cells.get(i)));
        }
        out.write("\r\n");
    }

    @Override
    public void finish(OutputStream ignored) throws IOException {
        out.flush();
    }

    @Override
    public void close() {
        try {
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public String mediaType() {
        return "text/csv; charset=UTF-8";
    }

    @Override
    public String extension() {
        return "csv";
    }
}
