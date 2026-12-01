package koja.engine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import koja.core.Project;
import koja.core.Project.Speaker;
import koja.core.Project.SttSegment;
import koja.core.StageStore.DiarResult;
import koja.core.StageStore.SttResult;
import koja.core.StageStore.Turn;

/** 3단계 뒤 STT 구간에 화자 구분 턴을 붙이는 규칙(설계 4장, D-064). Pipeline에서 떼어 냈다. */
final class SpeakerMatching {
    private SpeakerMatching() {}

    /**
     * 구간마다 겹치는 시간이 가장 긴 화자를 붙인다(설계 4장 3단계, D-064).
     * 단어 시간({@code words})이 있으면 단어 구간 합집합과 화자 턴의 겹침을 먼저 보고, 단어가 없거나 겹침이 0이면
     * 전체 구간 {@code [startMs, endMs]}로 폴백한다. 같은 화자의 턴끼리 겹친 시간은 한 번만 센다.
     * 겹침이 없으면 null(모르면 비움, 절대 규칙 2). 화자 라벨은 처음 나온 순서로 S1, S2 …가 된다.
     * 화자 구분을 새로 돌렸으면(newDiar) 라벨과 사람이 같다는 보장이 없어 그 id들의 화자표 항목을 미확인으로 다시 만든다.
     * 같은 diar.json이면 매핑도 같으므로 사람이 고친 이름을 그대로 둔다.
     */
    static Project withSpeakers(Project p, SttResult stt, DiarResult diar, boolean newDiar) {
        List<Turn> turns = new ArrayList<>(diar.turns());
        turns.sort(Comparator.comparingLong(Turn::startMs));
        Map<String, String> ids = speakerIds(turns);

        List<SttSegment> segments = new ArrayList<>();
        for (SttSegment s : stt.segments()) {
            String best = bestSpeaker(s, turns, ids);
            segments.add(s.withSpeaker(best == null ? null : ids.get(best)));
        }

        Map<String, Speaker> speakers = new LinkedHashMap<>();
        for (Speaker s : p.speakers()) {
            speakers.put(s.id(), s);
        }
        int n = 0;
        for (String id : ids.values()) {
            Speaker unknown = new Speaker(id, "화자 미확인 " + ++n, false);
            if (newDiar) {
                speakers.put(id, unknown);
            } else {
                speakers.putIfAbsent(id, unknown);
            }
        }
        return new Project(p.version(), p.source(), p.meta(), p.videoType(), List.copyOf(speakers.values()),
                List.copyOf(segments), p.rows(), p.ignoredSegIds(), p.glossary(), p.stages());
    }

    /** 화자 라벨 → 화자표 id. 시작 시각 순으로 처음 나온 라벨부터 S1, S2 …. */
    static Map<String, String> speakerIds(List<Turn> turns) {
        List<Turn> sorted = new ArrayList<>(turns);
        sorted.sort(Comparator.comparingLong(Turn::startMs));
        Map<String, String> ids = new LinkedHashMap<>();
        for (Turn t : sorted) {
            ids.computeIfAbsent(t.speaker(), k -> "S" + (ids.size() + 1));
        }
        return ids;
    }

    private static String bestSpeaker(SttSegment s, List<Turn> turns, Map<String, String> ids) {
        List<long[]> wordSpans = mergedWordSpans(s);
        if (!wordSpans.isEmpty()) {
            String best = bestSpeakerForSpans(wordSpans, turns, ids);
            if (best != null) {
                return best;
            }
        }
        return bestSpeakerForSpans(List.of(new long[] { s.startMs(), s.endMs() }), turns, ids);
    }

    private static String bestSpeakerForSpans(List<long[]> spans, List<Turn> turns, Map<String, String> ids) {
        String best = null;
        long bestMs = 0;
        for (String speaker : ids.keySet()) {
            long ms = overlapSpans(spans, turns, speaker);
            if (ms > bestMs) {
                best = speaker;
                bestMs = ms;
            }
        }
        return best;
    }

    /** 단어 시각을 부모 STT 구간 안으로 자른 뒤 정렬·병합해 겹치지 않는 [startMs, endMs] 목록으로 만든다. */
    private static List<long[]> mergedWordSpans(SttSegment segment) {
        List<Project.Word> words = segment.words();
        if (words == null || words.isEmpty()) {
            return List.of();
        }
        List<long[]> raw = new ArrayList<>(words.size());
        for (Project.Word w : words) {
            if (w == null) {
                continue;
            }
            long start = Math.max(segment.startMs(), w.startMs());
            long end = Math.min(segment.endMs(), w.endMs());
            if (end > start) {
                raw.add(new long[] { start, end });
            }
        }
        if (raw.isEmpty()) {
            return List.of();
        }
        raw.sort(Comparator.comparingLong(a -> a[0]));
        List<long[]> merged = new ArrayList<>(raw.size());
        long[] cur = raw.get(0);
        for (int i = 1; i < raw.size(); i++) {
            long[] next = raw.get(i);
            if (next[0] <= cur[1]) {
                cur[1] = Math.max(cur[1], next[1]);
            } else {
                merged.add(cur);
                cur = next;
            }
        }
        merged.add(cur);
        return merged;
    }

    /** turns와 spans 모두 startMs 순(비겹침 spans). 각 span 안으로 자른 그 화자 턴들의 합집합 길이 합. */
    private static long overlapSpans(List<long[]> spans, List<Turn> turns, String speaker) {
        long total = 0;
        for (long[] span : spans) {
            long covered = span[0];
            for (Turn t : turns) {
                if (!t.speaker().equals(speaker)) {
                    continue;
                }
                if (t.startMs() >= span[1]) {
                    break;
                }
                long from = Math.max(covered, t.startMs());
                long to = Math.min(span[1], t.endMs());
                if (to > from) {
                    total += to - from;
                    covered = to;
                }
            }
        }
        return total;
    }
}
