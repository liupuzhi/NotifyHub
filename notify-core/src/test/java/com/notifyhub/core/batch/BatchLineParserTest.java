package com.notifyhub.core.batch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchLineParserTest {

    @Test
    void shouldParseCsvWithHeaderBomAndQuotedFields() {
        BatchLineParser parser = new BatchLineParser();

        BatchLineParser.ParseOutcome header = parser.parseLine("\uFEFFreceiver, name , msg ");
        assertEquals(BatchLineParser.OutcomeType.HEADER, header.type());

        assertEquals(BatchLineParser.OutcomeType.SKIP, parser.parseLine("   ").type());

        BatchLineParser.ParseOutcome row = parser.parseLine("13800138000, \"张三, VIP\", \"满100减\"\"50\"\"\"");
        assertEquals(BatchLineParser.OutcomeType.DATA, row.type());
        assertEquals("13800138000", row.receiver());
        assertEquals("张三, VIP", row.params().get("name"));
        assertEquals("满100减\"50\"", row.params().get("msg"));
    }

    @Test
    void shouldParseSingleColumnHeaderAndHeaderlessTxt() {
        BatchLineParser withHeader = new BatchLineParser();
        assertEquals(BatchLineParser.OutcomeType.HEADER, withHeader.parseLine("receiver").type());
        BatchLineParser.ParseOutcome row1 = withHeader.parseLine("13800138001");
        assertEquals(BatchLineParser.OutcomeType.DATA, row1.type());
        assertEquals("13800138001", row1.receiver());
        assertTrue(row1.params().isEmpty());

        BatchLineParser headerless = new BatchLineParser();
        BatchLineParser.ParseOutcome row2 = headerless.parseLine("13800138002");
        assertEquals(BatchLineParser.OutcomeType.DATA, row2.type());
        assertEquals("13800138002", row2.receiver());
        assertTrue(row2.params().isEmpty());
    }

    @Test
    void shouldParseHeaderlessKeyValueRows() {
        BatchLineParser parser = new BatchLineParser();

        BatchLineParser.ParseOutcome row = parser.parseLine("13800138000,name=Alice,url=https://example.com?a=1");
        assertEquals(BatchLineParser.OutcomeType.DATA, row.type());
        assertEquals("13800138000", row.receiver());
        assertEquals("Alice", row.params().get("name"));
        assertEquals("https://example.com?a=1", row.params().get("url"));
    }

    @Test
    void shouldRejectMalformedRowsAndHeaders() {
        BatchLineParser badHeader = new BatchLineParser();
        assertEquals(BatchLineParser.OutcomeType.INVALID_HEADER,
                badHeader.parseLine("receiver,,code").type());

        BatchLineParser parser = new BatchLineParser();
        assertEquals(BatchLineParser.OutcomeType.HEADER, parser.parseLine("receiver,code").type());
        // 列数超出表头
        assertEquals(BatchLineParser.OutcomeType.INVALID_ROW,
                parser.parseLine("13800138000,123,extra").type());
        // 引号未闭合
        assertEquals(BatchLineParser.OutcomeType.INVALID_ROW,
                parser.parseLine("13800138000,\"unclosed").type());

        BatchLineParser badKv = new BatchLineParser();
        assertEquals(BatchLineParser.OutcomeType.INVALID_ROW,
                badKv.parseLine("13800138000,not_key_value").type());
    }
}
