package com.notifyhub.core.batch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 面向流式逐行读取的人群包 CSV/TXT 行解析器（每个文件创建一个实例，不缓存全量行数据）。
 *
 * <p>支持两种常见运营人群包格式，并在首个非空行自动识别：</p>
 * <ul>
 *   <li>带表头 CSV：首行首列为 {@code receiver}（忽略大小写），如 {@code receiver,name,code}</li>
 *   <li>无表头 TXT/CSV：单列手机号 {@code 13800138000}，或键值列 {@code 13800138000,name=张三,code=8888}</li>
 * </ul>
 */
public class BatchLineParser {

    private static final String HEADER_RECEIVER_COLUMN = "receiver";
    private static final char UTF8_BOM = '\uFEFF';

    private boolean firstLineProcessed = false;
    private boolean headerResolved = false;
    private boolean headerMode = false;
    private List<String> paramColumns = Collections.emptyList();

    /**
     * 解析单行文本。
     */
    public ParseOutcome parseLine(String rawLine) {
        if (rawLine == null) {
            return ParseOutcome.skip();
        }
        String line = rawLine;
        if (!firstLineProcessed) {
            firstLineProcessed = true;
            if (!line.isEmpty() && line.charAt(0) == UTF8_BOM) {
                line = line.substring(1);
            }
        }
        if (line.isBlank()) {
            return ParseOutcome.skip();
        }

        List<String> columns = splitCsvLine(line);
        if (columns == null || columns.isEmpty()) {
            return ParseOutcome.invalid("CSV 引号未闭合或格式错误");
        }

        if (!headerResolved) {
            headerResolved = true;
            if (HEADER_RECEIVER_COLUMN.equalsIgnoreCase(columns.get(0).trim())) {
                return resolveHeader(columns);
            }
            headerMode = false;
        }

        return headerMode ? parseHeaderRow(columns) : parseHeaderlessRow(columns);
    }

    private ParseOutcome resolveHeader(List<String> columns) {
        headerMode = true;
        if (columns.size() == 1) {
            paramColumns = Collections.emptyList();
            return ParseOutcome.header();
        }
        List<String> names = new ArrayList<>(columns.size() - 1);
        for (int i = 1; i < columns.size(); i++) {
            String name = columns.get(i).trim();
            if (name.isEmpty()) {
                return ParseOutcome.invalidHeader("CSV 表头存在空列名");
            }
            names.add(name);
        }
        paramColumns = Collections.unmodifiableList(names);
        return ParseOutcome.header();
    }

    private ParseOutcome parseHeaderRow(List<String> columns) {
        if (columns.size() > paramColumns.size() + 1) {
            return ParseOutcome.invalid("CSV 列数超出表头定义");
        }
        String receiver = columns.get(0).trim();
        if (receiver.isEmpty()) {
            return ParseOutcome.invalid("接收人为空");
        }

        if (paramColumns.isEmpty()) {
            return ParseOutcome.data(receiver, Collections.emptyMap());
        }

        Map<String, Object> params = new LinkedHashMap<>(paramColumns.size());
        for (int i = 0; i < paramColumns.size(); i++) {
            int colIdx = i + 1;
            if (colIdx < columns.size()) {
                String value = columns.get(colIdx).trim();
                if (!value.isEmpty()) {
                    params.put(paramColumns.get(i), value);
                }
            }
        }
        return ParseOutcome.data(receiver, params);
    }

    private ParseOutcome parseHeaderlessRow(List<String> columns) {
        String receiver = columns.get(0).trim();
        if (receiver.isEmpty()) {
            return ParseOutcome.invalid("接收人为空");
        }
        if (columns.size() == 1) {
            return ParseOutcome.data(receiver, Collections.emptyMap());
        }

        Map<String, Object> params = new LinkedHashMap<>(columns.size() - 1);
        for (int i = 1; i < columns.size(); i++) {
            String token = columns.get(i).trim();
            if (token.isEmpty()) {
                continue;
            }
            int eqIndex = token.indexOf('=');
            if (eqIndex <= 0) {
                return ParseOutcome.invalid("无表头扩展列必须为 key=value 格式");
            }
            String key = token.substring(0, eqIndex).trim();
            String value = token.substring(eqIndex + 1).trim();
            if (key.isEmpty()) {
                return ParseOutcome.invalid("无表头扩展列存在空变量名");
            }
            if (!value.isEmpty()) {
                params.put(key, value);
            }
        }
        return ParseOutcome.data(receiver, params);
    }

    /**
     * 轻量级 RFC-4180 CSV 行拆分器：支持双引号包裹逗号与 {@code ""} 转义，引号未闭合时返回 {@code null}。
     */
    static List<String> splitCsvLine(String line) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        boolean fieldStarted = false;

        int len = line.length();
        for (int i = 0; i < len; i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < len && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    current.append(c);
                }
            } else {
                if (c == ',') {
                    result.add(current.toString());
                    current.setLength(0);
                    fieldStarted = false;
                } else if (c == '"' && !fieldStarted && current.toString().isBlank()) {
                    current.setLength(0);
                    inQuotes = true;
                    fieldStarted = true;
                } else {
                    current.append(c);
                    if (!Character.isWhitespace(c)) {
                        fieldStarted = true;
                    }
                }
            }
        }
        if (inQuotes) {
            return null;
        }
        result.add(current.toString());
        return result;
    }

    public enum OutcomeType {
        SKIP,
        HEADER,
        INVALID_HEADER,
        DATA,
        INVALID_ROW
    }

    public record ParseOutcome(
            OutcomeType type,
            String receiver,
            Map<String, Object> params,
            String reason) {

        public static ParseOutcome skip() {
            return new ParseOutcome(OutcomeType.SKIP, null, Collections.emptyMap(), null);
        }

        public static ParseOutcome header() {
            return new ParseOutcome(OutcomeType.HEADER, null, Collections.emptyMap(), null);
        }

        public static ParseOutcome invalidHeader(String reason) {
            return new ParseOutcome(OutcomeType.INVALID_HEADER, null, Collections.emptyMap(), reason);
        }

        public static ParseOutcome data(String receiver, Map<String, Object> params) {
            return new ParseOutcome(OutcomeType.DATA, receiver, params, null);
        }

        public static ParseOutcome invalid(String reason) {
            return new ParseOutcome(OutcomeType.INVALID_ROW, null, Collections.emptyMap(), reason);
        }
    }
}
