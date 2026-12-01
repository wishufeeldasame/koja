package koja.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import koja.core.Project;
import koja.core.Project.Flag;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import koja.core.Project.SttSegment;
import koja.core.Project.Word;

/**
 * 검수 행 분리·인접 행 병합의 순수 편집 연산(JavaFX 비의존).
 * segIds 순서·합집합, 타임라인(startMs), 텍스트, 플래그 일관성을 유지한다.
 */
final class RowSplitMerge {
    /** 행 분리 대화상자에 미리 채울 초안. */
    record SplitPlan(
            int segSplitIndex,
            String firstKo,
            String secondKo,
            String firstJa,
            String secondJa,
            Long secondStartMs) {}

    private RowSplitMerge() {}

    /** 행 분리 대화상자에서 기본으로 제안할 분리 지점과 앞/뒤 텍스트를 계산한다. */
    static SplitPlan defaultSplitPlan(Project project, int rowIndex) {
        Row row = ReviewEdits.rowAt(project, rowIndex);
        if (row.segIds().size() >= 2) {
            return splitPlanAtSegment(project, rowIndex, row.segIds().size() / 2);
        }
        if (row.kind() == RowKind.QUESTION_JA) {
            String[] jaParts = splitTextNaturally(row.ja());
            return new SplitPlan(0, null, null, jaParts[0], jaParts[1], null);
        }
        String[] koParts = splitTextNaturally(row.ko());
        String[] jaParts = ReviewEdits.isBlank(row.ja()) ? new String[] { row.ja(), null } : splitTextNaturally(row.ja());
        Long secondStart = estimateSecondStartMs(project, row, 0, koParts[0]);
        return new SplitPlan(0, koParts[0], koParts[1], jaParts[0], jaParts[1], secondStart);
    }

    /** 복수 STT 구간으로 묶인 행에서 특정 구간 경계 기준의 분리 초안을 만든다. */
    static SplitPlan splitPlanAtSegment(Project project, int rowIndex, int segSplitIndex) {
        Row row = ReviewEdits.rowAt(project, rowIndex);
        if (row.segIds().size() < 2) {
            throw new IllegalArgumentException("구간 경계 분리는 2개 이상의 구간을 가진 행에서만 가능합니다");
        }
        if (segSplitIndex <= 0 || segSplitIndex >= row.segIds().size()) {
            throw new IllegalArgumentException("잘못된 구간 분리 위치입니다: " + segSplitIndex);
        }
        List<Integer> firstSegIds = row.segIds().subList(0, segSplitIndex);
        List<Integer> secondSegIds = row.segIds().subList(segSplitIndex, row.segIds().size());
        List<SttSegment> firstSegs = ReviewEdits.lookupSegments(project, firstSegIds);
        List<SttSegment> secondSegs = ReviewEdits.lookupSegments(project, secondSegIds);
        if (row.kind() == RowKind.QUESTION_JA) {
            String firstJa = ReviewEdits.joinSegmentText(project, firstSegIds);
            String secondJa = ReviewEdits.joinSegmentText(project, secondSegIds);
            if (firstJa.isEmpty() && secondJa.isEmpty()) {
                String[] parts = splitTextNaturally(row.ja());
                firstJa = parts[0];
                secondJa = parts[1];
            }
            return new SplitPlan(segSplitIndex, null, null, firstJa, secondJa, null);
        }
        String firstKo = ReviewEdits.joinSegmentKo(firstSegs);
        String secondKo = ReviewEdits.joinSegmentKo(secondSegs);
        if (firstKo.isEmpty() && secondKo.isEmpty()) {
            String[] parts = splitTextNaturally(row.ko());
            firstKo = parts[0];
            secondKo = parts[1];
        }
        String[] jaParts = ReviewEdits.isBlank(row.ja()) ? new String[] { row.ja(), null } : splitTextNaturally(row.ja());
        Long secondStart = secondSegs.isEmpty() ? row.startMs() : ReviewEdits.firstKoStartMs(secondSegs);
        return new SplitPlan(segSplitIndex, firstKo, secondKo, jaParts[0], jaParts[1], secondStart);
    }

    /**
     * 선택한 행을 앞·뒤 두 행으로 나눈다.
     * 복수 구간 행이면 segSplitIndex로 segIds를 나누고 뒤 행 시각은 뒤 첫 구간 STT 단어 시각에서 가져온다.
     * 단일 구간(또는 구간 없음) 행이면 두 행이 원래 segIds를 공유하며, STT 단어 경계가 맞으면 뒤 행 시각을 맞춘다.
     */
    static Project splitRow(
            Project project,
            int rowIndex,
            int segSplitIndex,
            String firstKo,
            String secondKo,
            String firstJa,
            String secondJa) {
        Row row = ReviewEdits.rowAt(project, rowIndex);
        List<Integer> firstSegIds;
        List<Integer> secondSegIds;
        if (row.segIds().size() >= 2) {
            if (segSplitIndex <= 0 || segSplitIndex >= row.segIds().size()) {
                throw new IllegalArgumentException("잘못된 구간 분리 위치입니다: " + segSplitIndex);
            }
            firstSegIds = List.copyOf(row.segIds().subList(0, segSplitIndex));
            secondSegIds = List.copyOf(row.segIds().subList(segSplitIndex, row.segIds().size()));
        } else {
            firstSegIds = row.segIds();
            secondSegIds = row.segIds();
        }
        boolean questionJa = row.kind() == RowKind.QUESTION_JA;
        Long secondStart = questionJa ? null : estimateSecondStartMs(project, row, segSplitIndex, firstKo);
        String ko1 = questionJa ? null : (firstKo == null ? "" : firstKo.trim());
        String ko2 = questionJa ? null : (secondKo == null ? "" : secondKo.trim());
        String ja1 = normalizeOptionalText(firstJa, row.ja() == null);
        String ja2 = normalizeOptionalText(secondJa, row.ja() == null);
        if (questionJa && ReviewEdits.isBlank(ja1) && ReviewEdits.isBlank(ja2)) {
            throw new IllegalArgumentException("분리할 일본어 질문 내용이 비어 있습니다");
        }
        Row first = new Row(row.id(), row.kind(), row.startMs(), row.speakerId(), ko1, ja1, firstSegIds, row.flags());
        String secondId = ReviewEdits.nextRowId(project.rows(), row.id());
        Row second = new Row(secondId, row.kind(), secondStart, row.speakerId(), ko2, ja2, secondSegIds, row.flags());

        List<Row> nextRows = new ArrayList<>(project.rows().size() + 1);
        for (int i = 0; i < project.rows().size(); i++) {
            if (i == rowIndex) {
                nextRows.add(first);
                nextRows.add(second);
            } else {
                nextRows.add(project.rows().get(i));
            }
        }
        return ReviewEdits.copy(project, project.videoType(), project.speakers(), List.copyOf(nextRows),
                project.ignoredSegIds());
    }

    /** 인접한 두 행을 병합할 수 있는지 확인한다. QUESTION_JA와 한국어 행은 열 구조가 달라 합칠 수 없다. */
    static boolean canMerge(Row first, Row second) {
        if (first == null || second == null) {
            return false;
        }
        return (first.kind() == RowKind.QUESTION_JA) == (second.kind() == RowKind.QUESTION_JA);
    }

    /**
     * 인접한 두 행(firstIndex, firstIndex + 1)을 하나로 합친다.
     * segIds는 오름차순 합집합을 유지하고, startMs는 두 행 중 이른 시각(QUESTION_JA는 null)을 쓴다.
     */
    static Project mergeRows(Project project, int firstIndex) {
        Objects.requireNonNull(project, "project");
        if (firstIndex < 0 || firstIndex + 1 >= project.rows().size()) {
            throw new IllegalArgumentException("병합할 인접 행이 없습니다: " + firstIndex);
        }
        Row first = project.rows().get(firstIndex);
        Row second = project.rows().get(firstIndex + 1);
        if (!canMerge(first, second)) {
            throw new IllegalArgumentException("일본어 질문(QUESTION_JA)과 한국어 행은 병합할 수 없습니다");
        }
        boolean questionJa = first.kind() == RowKind.QUESTION_JA;
        Set<Integer> segUnion = new TreeSet<>(first.segIds());
        segUnion.addAll(second.segIds());
        Long startMs = questionJa ? null : minNonNull(first.startMs(), second.startMs());
        String speakerId = questionJa ? null : (first.speakerId() != null ? first.speakerId() : second.speakerId());
        String ko = questionJa ? null : joinOptionalText(first.ko(), second.ko());
        String ja = joinOptionalText(first.ja(), second.ja());
        List<Flag> flags = ReviewEdits.unionFlags(first.flags(), second.flags());
        if (!questionJa && first.speakerId() != null && second.speakerId() != null
                && !first.speakerId().equals(second.speakerId())) {
            flags = ReviewEdits.withFlag(flags, Flag.SPEAKER_UNSURE);
        }
        Row merged = new Row(first.id(), first.kind(), startMs, speakerId, ko, ja, List.copyOf(segUnion), flags);

        List<Row> nextRows = new ArrayList<>(project.rows().size() - 1);
        for (int i = 0; i < project.rows().size(); i++) {
            if (i == firstIndex) {
                nextRows.add(merged);
                i++;
            } else {
                nextRows.add(project.rows().get(i));
            }
        }
        return ReviewEdits.copy(project, project.videoType(), project.speakers(), List.copyOf(nextRows),
                project.ignoredSegIds());
    }

    private static Long estimateSecondStartMs(Project project, Row row, int segSplitIndex, String firstKo) {
        if (row.segIds().size() >= 2 && segSplitIndex > 0 && segSplitIndex < row.segIds().size()) {
            List<SttSegment> secondSegs = ReviewEdits.lookupSegments(
                    project, row.segIds().subList(segSplitIndex, row.segIds().size()));
            return secondSegs.isEmpty() ? row.startMs() : ReviewEdits.firstKoStartMs(secondSegs);
        }
        if (row.segIds().size() == 1) {
            SttSegment seg = ReviewEdits.segmentMap(project).get(row.segIds().getFirst());
            if (seg != null) {
                return wordStartAfterPrefix(seg, firstKo, row.startMs());
            }
        }
        return row.startMs();
    }

    /** 단일 구간에서 앞쪽 텍스트에 해당하는 STT 단어를 건너뛰고 뒤쪽 첫 단어 시각을 찾는다. */
    private static Long wordStartAfterPrefix(SttSegment seg, String firstKo, Long fallback) {
        if (ReviewEdits.isBlank(firstKo)) {
            return fallback;
        }
        List<Word> words = ReviewEdits.koWords(seg);
        if (words.size() < 2) {
            return fallback;
        }
        int targetLen = compactLength(firstKo);
        if (targetLen <= 0) {
            return fallback;
        }
        int seen = 0;
        for (int i = 0; i < words.size() - 1; i++) {
            seen += compactLength(words.get(i).text());
            if (seen >= targetLen) {
                long candidate = words.get(i + 1).startMs();
                long floor = fallback == null ? seg.startMs() : Math.max(seg.startMs(), fallback);
                return Math.min(seg.endMs(), Math.max(floor, candidate));
            }
        }
        return fallback;
    }

    private static int compactLength(String text) {
        if (text == null) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                count++;
            }
        }
        return count;
    }

    private static String[] splitTextNaturally(String raw) {
        if (raw == null || raw.isBlank()) {
            return new String[] { "", "" };
        }
        String text = raw.trim();
        if (text.length() < 2) {
            return new String[] { text, "" };
        }
        int mid = text.length() / 2;
        int bestSentence = -1;
        int bestSentenceDist = Integer.MAX_VALUE;
        for (int i = 1; i < text.length() - 1; i++) {
            char c = text.charAt(i);
            if ((c == '.' || c == '?' || c == '!' || c == '。' || c == '？' || c == '！')
                    && Math.abs(i + 1 - mid) < bestSentenceDist) {
                bestSentence = i + 1;
                bestSentenceDist = Math.abs(i + 1 - mid);
            }
        }
        if (bestSentence > 0) {
            return new String[] { text.substring(0, bestSentence).trim(), text.substring(bestSentence).trim() };
        }
        int bestSpace = -1;
        int bestSpaceDist = Integer.MAX_VALUE;
        for (int i = 1; i < text.length() - 1; i++) {
            if (Character.isWhitespace(text.charAt(i)) && Math.abs(i - mid) < bestSpaceDist) {
                bestSpace = i;
                bestSpaceDist = Math.abs(i - mid);
            }
        }
        int cut = bestSpace > 0 ? bestSpace : mid;
        return new String[] { text.substring(0, cut).trim(), text.substring(cut).trim() };
    }

    private static String joinOptionalText(String first, String second) {
        String a = first == null ? "" : first.trim();
        String b = second == null ? "" : second.trim();
        if (a.isEmpty() && b.isEmpty()) {
            return first == null && second == null ? null : "";
        }
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        return a + " " + b;
    }

    private static String normalizeOptionalText(String value, boolean preferNullWhenEmpty) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() && preferNullWhenEmpty) {
            return null;
        }
        return trimmed;
    }

    private static Long minNonNull(Long a, Long b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return Math.min(a, b);
    }
}
