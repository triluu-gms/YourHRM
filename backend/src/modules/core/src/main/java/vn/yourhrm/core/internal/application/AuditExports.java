package vn.yourhrm.core.internal.application;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.internal.application.AuditQueryService.AuditEventView;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The files of an audit export (US-CORE-094): one row per event with the time in Vietnam, the actor, the action, the
 * record, the request origin and the (already masked) change as JSON. Excel streams its rows (SXSSF); CSV is UTF-8
 * with a BOM so Excel opens Vietnamese text correctly, and cells that a spreadsheet would run as a formula are
 * prefixed with an apostrophe.
 */
@Component
class AuditExports {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
    /** Excel's limit for one cell. */
    private static final int MAX_CELL = 32_767;
    static final String[] HEADERS_VI = {"Thời điểm (giờ VN)", "Thời điểm (UTC)", "Loại người thực hiện",
        "Người thực hiện", "ID người thực hiện", "Thay mặt cho", "Operator", "Quyền hỗ trợ", "Hành động", "Module",
        "Đối tượng", "ID bản ghi", "Pháp nhân", "Kênh", "Địa chỉ IP", "User agent", "Correlation ID", "Request ID",
        "Mục đích", "Đọc dữ liệu nhạy cảm", "Số thứ tự chuỗi", "Đã che giá trị", "Thay đổi"};
    static final String[] HEADERS_EN = {"Time (Vietnam)", "Time (UTC)", "Actor type", "Actor", "Actor ID",
        "On behalf of", "Operator", "Support grant", "Action", "Module", "Entity", "Record ID", "Legal entity",
        "Channel", "Client IP", "User agent", "Correlation ID", "Request ID", "Purpose", "Sensitive read",
        "Chain sequence", "Values masked", "Change"};

    private final CoreJson json;

    AuditExports(CoreJson json) {
        this.json = json;
    }

    byte[] xlsx(List<AuditEventView> events, boolean english, Instant from, Instant to) {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(500); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle header = wb.createCellStyle();
            Font bold = wb.createFont();
            bold.setBold(true);
            header.setFont(bold);
            header.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            header.setBorderBottom(BorderStyle.THIN);
            Sheet sheet = wb.createSheet(english ? "Audit log" : "Nhat ky kiem toan");
            Row period = sheet.createRow(0);
            period.createCell(0).setCellValue((english ? "Period (Vietnam time): " : "Khoảng thời gian (giờ VN): ")
                    + local(from) + " – " + local(to));
            Row h = sheet.createRow(1);
            String[] headers = english ? HEADERS_EN : HEADERS_VI;
            for (int i = 0; i < headers.length; i++) {
                Cell c = h.createCell(i);
                c.setCellValue(headers[i]);
                c.setCellStyle(header);
                sheet.setColumnWidth(i, (i == headers.length - 1 ? 80 : 20) * 256);
            }
            sheet.createFreezePane(0, 2);
            int r = 2;
            for (AuditEventView e : events) {
                Row row = sheet.createRow(r++);
                String[] values = values(e, english);
                for (int i = 0; i < values.length; i++) {
                    if (values[i] != null && !values[i].isEmpty()) {
                        String v = values[i].length() > MAX_CELL ? values[i].substring(0, MAX_CELL) : values[i];
                        row.createCell(i).setCellValue(v);
                    }
                }
            }
            wb.write(out);
            wb.dispose();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    byte[] csv(List<AuditEventView> events, boolean english) {
        StringBuilder sb = new StringBuilder("﻿");
        line(sb, english ? HEADERS_EN : HEADERS_VI);
        for (AuditEventView e : events) {
            line(sb, values(e, english));
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    String[] values(AuditEventView e, boolean english) {
        return new String[] {TIME.format(e.occurredAtLocal()), e.occurredAt().toString(), e.actorType(),
            e.actorLogin(), id(e.actorId()), id(e.onBehalfOfId()), id(e.operatorId()), id(e.supportGrantId()),
            e.action(), e.module(), e.objectType(), id(e.objectId()), id(e.legalEntityId()), e.channel(), e.clientIp(),
            e.userAgent(), e.correlationId(), e.requestId(), e.purpose(), yesNo(e.sensitiveRead(), english),
            e.chainSeq() == null ? "" : e.chainSeq().toString(), yesNo(e.masked(), english),
            e.change() == null || e.change().isEmpty() ? "" : json.write(e.change())};
    }

    private static String local(Instant at) {
        return TIME.format(LocalDateTime.ofInstant(at, BusinessClock.VIETNAM));
    }

    private static String id(UUID id) {
        return id == null ? "" : id.toString();
    }

    private static String yesNo(boolean b, boolean english) {
        return b ? (english ? "Yes" : "Có") : "";
    }

    private static void line(StringBuilder sb, String[] cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(cell(cells[i]));
        }
        sb.append("\r\n");
    }

    /** RFC 4180 quoting; a leading = + - @ (or tab / CR) would make a spreadsheet run the cell as a formula. */
    static String cell(String v) {
        if (v == null || v.isEmpty()) {
            return "";
        }
        String s = "=+-@\t\r".indexOf(v.charAt(0)) >= 0 ? "'" + v : v;
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return '"' + s.replace("\"", "\"\"") + '"';
        }
        return s;
    }
}
