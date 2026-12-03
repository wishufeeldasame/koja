package koja.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 7단계 번역 응답 검증과 반영(D-080). LLM은 행 id와 ja만 돌려주고, 시간·원문·segIds는 코드가 행에서 그대로 옮긴다(절대 규칙 1).
 */
public final class TranslationValidator {
    // 한 객체에 id가 두 번 오면 Jackson은 마지막 값만 남겨 엉뚱한 행이 검증을 통과한다.
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    /**
     * ja는 요청 id 순서. 틀리면 error에 다시 물을 때 덧붙일 이유가 있다. id가 틀리면 ja가 null이고,
     * id는 맞는데 일부 행 번역만 틀리면(번역 불량) ja에서 그 행만 null이다(한 행 때문에 묶음의 다른 번역을 버리지 않으려고).
     */
    public record Parsed(List<String> ja, String error) {}

    // 뜻 없는 머뭇거림 음절. 네·응처럼 답으로 쓰는 음절은 넣지 않는다.
    private static final String HESITATION = "어음아으흠엄에";

    private TranslationValidator() {}

    /**
     * 번역 대상: 한국어 행 중 원문이 있고 ja가 아직 없는 것. 검수 화면은 비운 셀을 빈 문자열로 저장하므로 공백도 없음으로 본다.
     * QUESTION_JA와 사람이 채운 ja는 건드리지 않는다.
     */
    public static boolean needsTranslation(Row r) {
        return (r.kind() == RowKind.LINE || r.kind() == RowKind.QUESTION_KO) && blank(r.ja()) && !blank(r.ko());
    }

    /**
     * {"items":[{"id","ja"}]}가 요청 id를 같은 순서로 한 번씩 담고 행마다 번역 불량(rowError)이 없을 때만 받아들인다.
     * ko는 ids와 같은 순서의 원문, glossary는 프롬프트에 준 용어집이다.
     */
    public static Parsed parse(String content, List<String> ids, List<String> ko, Glossary glossary) {
        JsonNode items;
        try {
            items = JSON.readTree(content).path("items");
        } catch (JacksonException e) {
            return fail("JSON이 아닙니다.");
        }
        if (!items.isArray()) {
            return fail("items 배열이 없습니다.");
        }
        List<String> got = new ArrayList<>();
        List<String> ja = new ArrayList<>();
        for (JsonNode n : items) {
            // 숫자 1을 문자열 "1"로 바꿔 받아들이지 않는다.
            if (!n.path("id").isString()) {
                return fail("id는 문자열이어야 합니다: " + n.path("id"));
            }
            got.add(n.path("id").asString());
            ja.add(n.path("ja").isString() ? n.path("ja").asString().strip() : "");
        }
        if (!got.equals(ids)) {
            return fail(idError(got, ids));
        }
        List<String> errors = new ArrayList<>();
        String[] partial = ja.toArray(String[]::new);
        for (int i = 0; i < ja.size(); i++) {
            String e = rowError(ko.get(i), ja.get(i), glossary);
            if (e != null) {
                errors.add("행 " + ids.get(i) + "의 ja" + e);
                partial[i] = null;
            }
        }
        if (!errors.isEmpty()) {
            return new Parsed(Collections.unmodifiableList(Arrays.asList(partial)), String.join(" ", errors));
        }
        return new Parsed(List.copyOf(ja), null);
    }

    /**
     * 번역 불량이면 이유, 아니면 null. 확실한 것만 본다(D-089): 비었거나, 한글이 남았거나(원문 복사·일부만 번역·한글을 인용한 해설문),
     * 원문에 글자·숫자가 있는데 번역에 하나도 없는 것(`.`·`。`만 돌려줌). 라틴·숫자·괄호·※는 정당한 번역에도 나와 보지 않는다.
     * 원문에 나온 용어의 용어집 표기는 한글이어도 지시대로 쓴 것이라 한글 검사에서 뺀다.
     * 원문 글자가 모두 머뭇거림 음절이면 말줄임표 번역을 받아들인다.
     */
    static String rowError(String ko, String ja, Glossary glossary) {
        if (blank(ja)) {
            return "가 비었습니다.";
        }
        boolean[] term = new boolean[ja.length()];
        // 원래 ja에서 긴 표기부터 구간을 잡는다. 지우고 다시 찾으면 지운 자리에 새로 생긴 문자열까지 예외가 된다.
        glossary.matching(ko).stream().map(Glossary.Term::ja).filter(t -> !t.isEmpty()).distinct()
                .sorted(Comparator.comparingInt(String::length).reversed()).forEach(t -> {
                    for (int i = ja.indexOf(t); i >= 0; i = ja.indexOf(t, i + 1)) {
                        boolean free = true;
                        for (int k = i; k < i + t.length(); k++) {
                            free &= !term[k];
                        }
                        if (free) {
                            Arrays.fill(term, i, i + t.length(), true);
                        }
                    }
                });
        for (int i = 0; i < ja.length(); i++) {
            if (!term[i] && Character.UnicodeScript.of(ja.charAt(i)) == Character.UnicodeScript.HANGUL) {
                return "에 한글이 남았습니다.";
            }
        }
        boolean hesitation = ko.codePoints().filter(TranslationValidator::content).allMatch(c -> HESITATION.indexOf(c) >= 0)
                && (ja.contains("…") || ja.contains("‥") || ja.contains("..."));
        if (ko.codePoints().anyMatch(TranslationValidator::content) && ja.codePoints().noneMatch(TranslationValidator::content)
                && !hesitation) {
            return "에 글자가 없습니다.";
        }
        return null;
    }

    // 원 숫자(①)·로마 숫자(Ⅳ)는 isLetterOrDigit 밖이라 숫자 범주를 함께 본다.
    private static boolean content(int c) {
        int t = Character.getType(c);
        return Character.isLetterOrDigit(c) || t == Character.LETTER_NUMBER || t == Character.OTHER_NUMBER;
    }

    /**
     * 번역을 ja에만 넣은 새 행 목록. 번역 대상이 아닌 행(QUESTION_JA, 이미 ja가 있는 행)이나 없는 id를 가리키면 거부한다.
     */
    public static List<Row> apply(List<Row> rows, Map<String, String> ja) {
        Set<String> used = new HashSet<>();
        List<Row> out = new ArrayList<>(rows.size());
        for (Row r : rows) {
            String t = ja.get(r.id());
            if (t == null) {
                out.add(r);
                continue;
            }
            if (!needsTranslation(r) || !used.add(r.id())) {
                throw new IllegalArgumentException("번역 대상이 아닌 행입니다: " + r.id());
            }
            out.add(new Row(r.id(), r.kind(), r.startMs(), r.speakerId(), r.ko(), t, r.segIds(), r.flags()));
        }
        if (!used.equals(ja.keySet())) {
            throw new IllegalArgumentException("없는 행 id입니다: " + ja.keySet().stream().filter(id -> !used.contains(id)).toList());
        }
        return List.copyOf(out);
    }

    // String.isBlank는 줄 바꿈 없는 공백(U+00A0) 같은 문자를 공백으로 보지 않는다.
    private static boolean blank(String s) {
        return s == null || s.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c));
    }

    private static String idError(List<String> got, List<String> ids) {
        Set<String> seen = new HashSet<>();
        List<String> dup = got.stream().filter(id -> !seen.add(id)).distinct().toList();
        List<String> missing = ids.stream().filter(id -> !got.contains(id)).toList();
        List<String> unknown = got.stream().filter(id -> !ids.contains(id)).distinct().toList();
        List<String> parts = new ArrayList<>();
        if (!missing.isEmpty()) {
            parts.add("빠진 id " + missing);
        }
        if (!dup.isEmpty()) {
            parts.add("중복 id " + dup);
        }
        if (!unknown.isEmpty()) {
            parts.add("요청에 없는 id " + unknown);
        }
        return (parts.isEmpty() ? "id 순서가 다릅니다" : String.join(", ", parts)) + ".";
    }

    private static Parsed fail(String error) {
        return new Parsed(null, error);
    }
}
