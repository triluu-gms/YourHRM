package vn.yourhrm.attendance.internal.web.capture;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

/**
 * P2C Dev3 (BR-ATT-021): the JSON events of a multipart device post (Hikvision ISAPI "HTTP listening"), joined into one
 * JSON array. Text fields and file parts are taken when they hold JSON ({@code {} / []} or an {@code application/json}
 * part); picture parts are skipped unread, so a face snapshot never reaches YourHRM's storage (NFR-ATT-008).
 */
final class MultipartEvents {

    static final int MAX_PART_BYTES = 256 * 1024;

    private MultipartEvents() {
    }

    static byte[] jsonArray(MultipartHttpServletRequest request) throws IOException {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String[]> p : request.getParameterMap().entrySet()) {
            if ("batchId".equals(p.getKey()) || "deviceTime".equals(p.getKey())) {
                continue;
            }
            for (String v : p.getValue()) {
                if (json(v)) {
                    parts.add(v.strip());
                }
            }
        }
        for (List<MultipartFile> files : request.getMultiFileMap().values()) {
            for (MultipartFile f : files) {
                String type = f.getContentType() == null ? "" : f.getContentType().toLowerCase(java.util.Locale.ROOT);
                if (type.startsWith("image/") || f.getSize() > MAX_PART_BYTES) {
                    continue;
                }
                String v = new String(f.getBytes(), StandardCharsets.UTF_8);
                if (type.contains("json") || json(v)) {
                    parts.add(v.strip());
                }
            }
        }
        return ("[" + String.join(",", parts) + "]").getBytes(StandardCharsets.UTF_8);
    }

    private static boolean json(String v) {
        String s = v == null ? "" : v.strip();
        return s.startsWith("{") || s.startsWith("[");
    }
}
