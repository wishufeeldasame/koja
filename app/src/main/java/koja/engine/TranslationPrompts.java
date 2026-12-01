package koja.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import koja.core.Glossary;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import koja.core.Project.Speaker;
import koja.engine.LlmClient.Message;
import koja.engine.LlmClient.Role;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 7단계 번역 프롬프트와 JSON 스키마. 문구는 poc/translate.py(설계 7.2 측정판)에 용어집·화자를 더한 것이다.
 * 바꿀 때는 eval/로 다시 잰다. LLM에는 행 id·화자·ko만 보여 주고 시간·segIds는 보내지 않는다(절대 규칙 1).
 */
final class TranslationPrompts {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TranslationPrompts() {}

    static String system(Glossary glossary) {
        String game = glossary.name() == null ? "" : "(" + glossary.name() + ")";
        return "あなたは韓国語から日本語への字幕翻訳者です。韓国のeスポーツ" + game + "プロ選手へのインタビュー回答を翻訳します。"
                + "話し言葉の内容を省略・追加せず、自然な日本語の丁寧語(です・ます)にしてください。"
                + "チーム名・選手名・大会名・ゲーム用語は一般的な表記(英字表記があれば英字)にしてください。"
                + "出力は指定のJSONだけにしてください。";
    }

    /** batch는 번역할 행의 rows 인덱스(오름차순). 문맥은 첫 행 바로 앞 context개 행이다(번역이 있으면 함께). */
    static List<Message> messages(List<Row> rows, List<Integer> batch, List<Speaker> speakers, Glossary glossary,
            int context) {
        Map<String, String> names = names(speakers);
        StringBuilder user = new StringBuilder();
        StringBuilder src = new StringBuilder();
        StringBuilder ko = new StringBuilder();
        for (int i : batch) {
            Row r = rows.get(i);
            src.append('[').append(r.id()).append("] ").append(label(r, names)).append(r.ko()).append('\n');
            ko.append(r.ko()).append('\n');
        }
        // 행 id·화자 이름이 용어로 잘못 걸리지 않게 원문만 본다.
        List<Glossary.Term> terms = glossary.matching(ko.toString());
        if (!terms.isEmpty()) {
            user.append("用語集(韓国語 → 日本語。該当する語はこの表記にしてください):\n");
            terms.forEach(t -> user.append(t.ko()).append(" → ").append(t.ja()).append('\n'));
            user.append('\n');
        }
        int first = batch.getFirst();
        if (first > 0 && context > 0) {
            user.append("直前の文脈:\n");
            for (int i = Math.max(0, first - context); i < first; i++) {
                Row r = rows.get(i);
                if (r.kind() == RowKind.QUESTION_JA) {
                    user.append('[').append(r.id()).append("] (質問) ").append(nz(r.ja())).append('\n');
                } else {
                    user.append('[').append(r.id()).append("] ").append(label(r, names)).append(nz(r.ko()))
                            .append("\n→ ").append(r.ja() == null ? "(未翻訳)" : r.ja()).append('\n');
                }
            }
            user.append('\n');
        }
        user.append("次の各行を日本語に翻訳し、{\"items\": [{\"id\": 行ID, \"ja\": 訳文}]} で返してください。")
                .append("訳文に行IDや話者名を入れないでください。\n").append(src);
        return List.of(new Message(Role.SYSTEM, system(glossary)), new Message(Role.USER, user.toString().strip()));
    }

    static Message retry(String error, List<String> ids) {
        return new Message(Role.USER, "前回の出力は検証に失敗しました: " + error + "\n行ID " + ids
                + " をこの順番で一つずつ、空でない訳文と一緒に出力してください。");
    }

    static String schema(List<String> ids) {
        ObjectNode root = JSON.createObjectNode();
        root.put("type", "object");
        root.putArray("required").add("items");
        ObjectNode arr = root.putObject("properties").putObject("items");
        arr.put("type", "array").put("minItems", ids.size()).put("maxItems", ids.size());
        ObjectNode item = arr.putObject("items");
        item.put("type", "object");
        item.putArray("required").add("id").add("ja");
        ObjectNode props = item.putObject("properties");
        ObjectNode id = props.putObject("id");
        id.put("type", "string");
        ArrayNode e = id.putArray("enum");
        // enum은 집합이라 중복 id를 넣지 않는다(순서·중복은 TranslationValidator가 본다).
        Set<String> unique = new LinkedHashSet<>(ids);
        unique.forEach(e::add);
        props.putObject("ja").put("type", "string").put("minLength", 1);
        return JSON.writeValueAsString(root);
    }

    // 미확정 화자는 "화자 미확인 N" 같은 자리표시라 이름처럼 번역하지 않게 id만 보인다.
    // 화자를 모르면 라벨을 뺀다. "(?)"를 붙이면 번역이 가나 없이 나오는 행이 늘었다(eval 2026-12-01).
    private static String label(Row r, Map<String, String> names) {
        if (r.speakerId() == null) {
            return "";
        }
        return "(" + names.getOrDefault(r.speakerId(), r.speakerId()) + ") ";
    }

    private static Map<String, String> names(List<Speaker> speakers) {
        Map<String, String> out = new HashMap<>();
        for (Speaker s : speakers) {
            if (s.confirmed() && s.name() != null && !s.name().isBlank()) {
                out.put(s.id(), s.name());
            }
        }
        return out;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    static List<String> ids(List<Row> rows, List<Integer> batch) {
        List<String> out = new ArrayList<>(batch.size());
        batch.forEach(i -> out.add(rows.get(i).id()));
        return out;
    }
}
