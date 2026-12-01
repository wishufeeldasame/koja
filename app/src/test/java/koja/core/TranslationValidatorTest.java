package koja.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import koja.core.Project.Flag;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import org.junit.jupiter.api.Test;

class TranslationValidatorTest {
    static final List<String> IDS = List.of("r1", "r3");

    static String items(String... idJa) {
        StringBuilder sb = new StringBuilder("{\"items\":[");
        for (int i = 0; i < idJa.length; i += 2) {
            sb.append(i == 0 ? "" : ",").append("{\"id\":\"").append(idJa[i]).append("\",\"ja\":\"").append(idJa[i + 1])
                    .append("\"}");
        }
        return sb.append("]}").toString();
    }

    @Test
    void acceptsExactIdsInOrder() {
        TranslationValidator.Parsed p = TranslationValidator.parse(items("r1", " 一 ", "r3", "三"), IDS);
        assertNull(p.error());
        assertEquals(List.of("一", "三"), p.ja());
    }

    @Test
    void rejectsMissingDuplicateUnknownOrderAndBlank() {
        assertTrue(TranslationValidator.parse(items("r1", "一"), IDS).error().contains("빠진 id [r3]"));
        assertTrue(TranslationValidator.parse(items("r1", "一", "r1", "一"), IDS).error().contains("중복 id [r1]"));
        assertTrue(TranslationValidator.parse(items("r1", "一", "r9", "九"), IDS).error().contains("요청에 없는 id [r9]"));
        assertTrue(TranslationValidator.parse(items("r3", "三", "r1", "一"), IDS).error().contains("순서"));
        assertTrue(TranslationValidator.parse(items("r1", "一", "r3", " "), IDS).error().contains("r3"));
        assertTrue(TranslationValidator.parse(items("r1", "一", "r3", "\u00a0\u3000"), IDS).error().contains("r3"));
        assertTrue(TranslationValidator.parse("[", IDS).error().contains("JSON"));
        assertTrue(TranslationValidator.parse("{\"items\":[{\"id\":1,\"ja\":\"一\"}]}", List.of("1")).error()
                .contains("문자열"));
        assertTrue(TranslationValidator.parse("{\"items\":[{\"id\":\"r3\",\"id\":\"r1\",\"ja\":\"一\"},"
                + "{\"id\":\"r3\",\"ja\":\"三\"}]}", IDS).error().contains("JSON"));
        assertTrue(TranslationValidator.parse("{\"rows\":[]}", IDS).error().contains("items"));
        assertTrue(TranslationValidator.parse("{\"items\":[{\"id\":1,\"ja\":\"一\"},{\"id\":\"r3\",\"ja\":\"三\"}]}", IDS)
                .error() != null);
    }

    static Row row(String id, RowKind kind, String ko, String ja) {
        return new Row(id, kind, kind == RowKind.QUESTION_JA ? null : 1_000L, kind == RowKind.QUESTION_JA ? null : "S1",
                ko, ja, List.of(7), List.of(Flag.TEXT_UNSURE));
    }

    @Test
    void onlyKoreanRowsWithoutJaNeedTranslation() {
        assertTrue(TranslationValidator.needsTranslation(row("r1", RowKind.LINE, "가", null)));
        assertTrue(TranslationValidator.needsTranslation(row("r1", RowKind.QUESTION_KO, "가", null)));
        assertFalse(TranslationValidator.needsTranslation(row("r1", RowKind.QUESTION_JA, null, null)));
        assertFalse(TranslationValidator.needsTranslation(row("r1", RowKind.LINE, "가", "사람이 고침")));
        // 검수 화면에서 비운 셀은 빈 문자열로 저장된다.
        assertTrue(TranslationValidator.needsTranslation(row("r1", RowKind.LINE, "가", "")));
        assertTrue(TranslationValidator.needsTranslation(row("r1", RowKind.LINE, "가", " ")));
        assertTrue(TranslationValidator.needsTranslation(row("r1", RowKind.LINE, "가", "\u00a0")));
        assertFalse(TranslationValidator.needsTranslation(row("r1", RowKind.LINE, " ", null)));
    }

    @Test
    void applyChangesOnlyJaAndKeepsJapaneseQuestion() {
        List<Row> rows = List.of(row("r1", RowKind.QUESTION_JA, null, "質問です"), row("r2", RowKind.LINE, "답변", null));

        List<Row> out = TranslationValidator.apply(rows, Map.of("r2", "回答"));

        assertEquals(rows.get(0), out.get(0));
        Row r2 = rows.get(1);
        assertEquals(new Row(r2.id(), r2.kind(), r2.startMs(), r2.speakerId(), r2.ko(), "回答", r2.segIds(), r2.flags()),
                out.get(1));
        assertThrows(IllegalArgumentException.class, () -> TranslationValidator.apply(rows, Map.of("r1", "上書き")));
        assertThrows(IllegalArgumentException.class, () -> TranslationValidator.apply(rows, Map.of("r9", "九")));
    }
}
