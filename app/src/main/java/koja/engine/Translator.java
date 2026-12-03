package koja.engine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.DoubleConsumer;
import koja.core.Glossary;
import koja.core.Project.Row;
import koja.core.Project.Speaker;
import koja.core.TranslationValidator;
import koja.engine.LlmClient.ContextLengthExceededException;
import koja.engine.LlmClient.Message;
import koja.engine.LlmClient.OutputTruncatedException;
import koja.engine.LlmClient.Request;

/**
 * 7단계 번역(D-080): 번역할 한국어 행을 이어진 것끼리 8행까지 묶어 앞 4행 문맥·용어집·화자와 함께 묻는다(poc/translate.py와 같은 크기).
 * 응답은 TranslationValidator로 검증하고, 틀리면 최신 오류를 덧붙여 한 번 더 묻고, 그래도 틀리면 행 하나씩 묻는다
 * (id는 맞고 일부 행 번역만 불량이면 그 행만, D-089).
 * 그래도 못 받은 행은 ja를 비워 둔다(모르면 비움, 절대 규칙 2).
 */
public final class Translator {
    static final int BATCH = 8;
    static final int CONTEXT = 4;
    static final int TRIES = 2;
    static final int MAX_TOKENS = 2048;

    /** 실행 통계. 평가·로그용이다. */
    public record Stats(int batches, int firstTry, int retries, int fallbackBatches, int failedRows) {}

    /** rows는 입력 행에 ja만 채운 것, translations는 이번에 채운 행 id → ja(행 순서). */
    public record Result(List<Row> rows, Map<String, String> translations, Stats stats) {}

    private Translator() {}

    public static Result run(LlmClient llm, List<Row> rows, List<Speaker> speakers, Glossary glossary,
            DoubleConsumer progress) throws IOException, InterruptedException {
        List<List<Integer>> batches = batches(rows);
        int total = batches.stream().mapToInt(List::size).sum();
        // 다음 묶음의 문맥에 앞 묶음 번역이 보이도록 진행하면서 고친다.
        List<Row> working = new ArrayList<>(rows);
        Map<String, String> done = new LinkedHashMap<>();
        int[] st = new int[5];
        int finished = 0;
        for (List<Integer> batch : batches) {
            if (Thread.interrupted()) {
                throw new InterruptedException("취소");
            }
            progress.accept((double) finished / total);
            st[0]++;
            List<String> ja;
            boolean overflow = false;
            try {
                ja = ask(llm, working, batch, speakers, glossary, CONTEXT, st);
            } catch (ContextLengthExceededException | OutputTruncatedException e) {
                ja = null;
                overflow = true;
            }
            if (ja != null && ja.stream().allMatch(Objects::nonNull)) {
                for (int k = 0; k < batch.size(); k++) {
                    fill(working, done, batch.get(k), ja.get(k));
                }
            } else {
                st[3]++;
                // 번역 불량으로 막힌 행만 하나씩 묻고, 같은 묶음에서 검증을 통과한 번역은 그대로 쓴다.
                for (int k = 0; k < batch.size(); k++) {
                    int i = batch.get(k);
                    String t = ja == null ? null : ja.get(k);
                    if (t == null) {
                        List<String> one = askOne(llm, working, i, speakers, glossary, overflow && batch.size() == 1);
                        t = one == null ? null : one.getFirst();
                    }
                    if (t == null) {
                        st[4]++;
                    } else {
                        fill(working, done, i, t);
                    }
                }
            }
            finished += batch.size();
        }
        progress.accept(1);
        return new Result(TranslationValidator.apply(rows, done), Collections.unmodifiableMap(done),
                new Stats(st[0], st[1], st[2], st[3], st[4]));
    }

    private static void fill(List<Row> working, Map<String, String> done, int i, String ja) {
        Row r = working.get(i);
        done.put(r.id(), ja);
        working.set(i, TranslationValidator.apply(List.of(r), Map.of(r.id(), ja)).getFirst());
    }

    /**
     * 번역할 행 인덱스를 최대 BATCH개씩 묶는다. 사이에 번역하지 않는 행(일본어 질문 등)이 끼면 묶음을 끊어,
     * 그 행이 다음 묶음의 직전 문맥으로 보이게 한다.
     */
    static List<List<Integer>> batches(List<Row> rows) {
        List<List<Integer>> out = new ArrayList<>();
        List<Integer> cur = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (!TranslationValidator.needsTranslation(rows.get(i))) {
                continue;
            }
            if (!cur.isEmpty() && (cur.size() == BATCH || cur.getLast() != i - 1)) {
                out.add(cur);
                cur = new ArrayList<>();
            }
            cur.add(i);
        }
        if (!cur.isEmpty()) {
            out.add(cur);
        }
        return out;
    }

    /**
     * 행 하나를 한 번 묻는다. 컨텍스트를 넘거나 응답이 잘리면(긴 문맥이 출력 자리를 먹은 경우) 원문은 그대로 두고 앞 문맥만 빼서 한 번 더 묻는다.
     * contextFailed면 문맥을 넣은 같은 요청이 이미 넘친 것이라 바로 문맥 없이 묻는다(D-067).
     */
    private static List<String> askOne(LlmClient llm, List<Row> rows, int i, List<Speaker> speakers, Glossary glossary,
            boolean contextFailed) throws IOException, InterruptedException {
        if (!contextFailed) {
            try {
                return ask(llm, rows, List.of(i), speakers, glossary, CONTEXT, null);
            } catch (ContextLengthExceededException | OutputTruncatedException e) {
                // 아래에서 문맥을 빼고 다시 묻는다.
            }
        }
        // 첫 행은 앞 문맥이 없어 문맥을 빼도 같은 요청이다.
        if (i == 0) {
            return null;
        }
        try {
            return ask(llm, rows, List.of(i), speakers, glossary, 0, null);
        } catch (ContextLengthExceededException | OutputTruncatedException e) {
            return null;
        }
    }

    /**
     * 번역(batch 순서). 끝까지 검증을 통과하지 못한 행은 null이다. id·순서가 맞은 응답에서 통과한 행은 다음 시도가 깨져도(id 오류·출력 잘림·
     * 재시도 문구로 인한 컨텍스트 초과) 남긴다(D-089). 첫 요청의 컨텍스트 초과는 같은 요청을 다시 보내지 않고 그대로 던진다(D-067).
     * 출력 잘림은 여러 행 묶음이면 검증 실패로 다시 묻고, 한 행이면 던진다.
     * st가 null이면 행 하나씩 묻는 대체 경로라 한 번만 묻고 통계를 세지 않는다.
     */
    private static List<String> ask(LlmClient llm, List<Row> rows, List<Integer> batch, List<Speaker> speakers,
            Glossary glossary, int context, int[] st) throws IOException, InterruptedException {
        List<String> ids = TranslationPrompts.ids(rows, batch);
        String schema = TranslationPrompts.schema(ids);
        List<Message> base = TranslationPrompts.messages(rows, batch, speakers, glossary, context);
        List<Message> messages = base;
        List<String> ko = batch.stream().map(i -> rows.get(i).ko()).toList();
        int tries = st == null ? 1 : TRIES;
        String[] passed = new String[ids.size()];
        for (int attempt = 0; attempt < tries; attempt++) {
            String error;
            try {
                TranslationValidator.Parsed p = TranslationValidator.parse(
                        llm.complete(Request.withSchema(messages, schema, MAX_TOKENS)).content(), ids, ko, glossary);
                if (p.error() == null) {
                    if (st != null && attempt == 0) {
                        st[1]++;
                    }
                    return p.ja();
                }
                if (p.ja() != null) {
                    for (int k = 0; k < passed.length; k++) {
                        if (p.ja().get(k) != null) {
                            passed[k] = p.ja().get(k);
                        }
                    }
                }
                error = p.error();
            } catch (OutputTruncatedException e) {
                // 한 행 요청이 잘리면 앞 문맥이 출력 자리를 먹은 것이라 같은 요청을 다시 보내지 않고 askOne이 문맥을 빼고 묻게 넘긴다.
                if (batch.size() == 1) {
                    throw e;
                }
                error = "出力が長さ制限で切れました。";
            } catch (ContextLengthExceededException e) {
                // 재시도 문구를 붙여 넘친 것이면 앞 응답에서 통과한 행을 살리고 나머지만 하나씩 묻게 한다.
                if (Arrays.stream(passed).allMatch(Objects::isNull)) {
                    throw e;
                }
                break;
            }
            if (st != null && attempt < tries - 1) {
                st[2]++;
            }
            List<Message> retry = new ArrayList<>(base);
            retry.add(TranslationPrompts.retry(error, ids));
            messages = retry;
        }
        return Arrays.asList(passed);
    }
}
