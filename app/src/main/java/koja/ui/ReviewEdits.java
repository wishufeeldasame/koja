package koja.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import koja.core.Project;
import koja.core.Project.Flag;
import koja.core.Project.KoCandidate;
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import koja.core.Project.Speaker;
import koja.core.Project.SttSegment;
import koja.core.Project.VideoType;
import koja.core.Project.Word;
import koja.core.StageStore.RowsResult;
import koja.core.StageStore.Unit;

/**
 * 검수 화면의 순수 데이터 편집 연산(JavaFX 비의존).
 * 모든 메서드는 원본 {@link Project}를 변경하지 않고 새 {@link Project}를 돌려준다.
 * 행 분리·병합은 {@link RowSplitMerge}에 위임한다.
 */
final class ReviewEdits {
    private static final String KOREAN = "ko";
    private static final String JAPANESE = "ja";
    static final String RESTORED_UNIT_PREFIX = "ru";

    /** 숨긴 구간 패널에 표시할 항목(전체 STT 구간 또는 rows.json의 일부 무시 단위, D-033·D-073). */
    record HiddenItem(
            int segId,
            Integer unitId,
            long startMs,
            long endMs,
            String speakerId,
            String lang,
            String text,
            KoCandidate ko,
            List<Word> words) {
        boolean isUnit() {
            return unitId != null;
        }

        long displayStartMs() {
            List<Word> target = KOREAN.equals(lang) || ko == null ? words : ko.words();
            return target == null || target.isEmpty() ? startMs : target.getFirst().startMs();
        }
    }

    private ReviewEdits() {}

    static Project setVideoType(Project project, VideoType videoType) {
        Objects.requireNonNull(project, "project");
        return copy(project, videoType, project.speakers(), project.rows(), project.ignoredSegIds());
    }

    static Project setRowKo(Project project, int rowIndex, String ko) {
        Row row = rowAt(project, rowIndex);
        if (row.kind() == RowKind.QUESTION_JA) {
            return project;
        }
        String next = ko == null ? "" : ko;
        if (next.equals(row.ko())) {
            return project;
        }
        Row updated = new Row(row.id(), row.kind(), row.startMs(), row.speakerId(), next, row.ja(),
                row.segIds(), row.flags());
        return replaceRow(project, rowIndex, updated);
    }

    static Project setRowJa(Project project, int rowIndex, String ja) {
        Row row = rowAt(project, rowIndex);
        String next = ja == null ? "" : ja;
        if (next.equals(row.ja())) {
            return project;
        }
        Row updated = new Row(row.id(), row.kind(), row.startMs(), row.speakerId(), row.ko(), next,
                row.segIds(), row.flags());
        return replaceRow(project, rowIndex, updated);
    }

    /**
     * 행 종류를 바꾼다. QUESTION_JA로 바꿀 때는 시간·화자·한국어 칸과 SPEAKER_UNSURE를 비우고(설계 5장),
     * 일본어 STT 원문이 확인된 구간만 ja를 자동 채우며 없으면 빈 칸과 TEXT_UNSURE를 남긴다(절대 규칙 2).
     */
    static Project setRowKind(Project project, int rowIndex, RowKind kind) {
        Objects.requireNonNull(kind, "kind");
        Row row = rowAt(project, rowIndex);
        if (row.kind() == kind) {
            return project;
        }
        if (kind == RowKind.QUESTION_JA) {
            List<Flag> flags = withoutFlag(row.flags(), Flag.SPEAKER_UNSURE);
            String ja = row.ja();
            if (isBlank(ja)) {
                String jaFromStt = joinJapaneseSegmentText(project, row.segIds());
                if (!jaFromStt.isEmpty()) {
                    ja = jaFromStt;
                } else {
                    ja = "";
                    flags = withFlag(flags, Flag.TEXT_UNSURE);
                }
            }
            Row updated = new Row(row.id(), kind, null, null, null, ja, row.segIds(), flags);
            return replaceRow(project, rowIndex, updated);
        }
        if (row.kind() == RowKind.QUESTION_JA) {
            List<SttSegment> segs = lookupSegments(project, row.segIds());
            Long startMs = segs.isEmpty() ? 0L : firstKoStartMs(segs);
            String speakerId = segs.isEmpty() ? null : segs.getFirst().speakerId();
            String ko = isBlank(row.ko()) ? joinSegmentKo(segs) : row.ko();
            List<Flag> flags = row.flags();
            if (speakerId == null || !isSpeakerConfirmed(project, speakerId)) {
                flags = withFlag(flags, Flag.SPEAKER_UNSURE);
            }
            Row updated = new Row(row.id(), kind, startMs, speakerId, ko, row.ja(), row.segIds(), flags);
            return replaceRow(project, rowIndex, updated);
        }
        Row updated = new Row(row.id(), kind, row.startMs(), row.speakerId(), row.ko(), row.ja(),
                row.segIds(), row.flags());
        return replaceRow(project, rowIndex, updated);
    }

    /** 행의 화자를 바꾼다. QUESTION_JA는 화자가 없으므로 바꾸지 않는다. */
    static Project setRowSpeaker(Project project, int rowIndex, String speakerId) {
        Row row = rowAt(project, rowIndex);
        if (row.kind() == RowKind.QUESTION_JA) {
            return project;
        }
        if (speakerId != null && findSpeaker(project, speakerId) == null) {
            throw new IllegalArgumentException("존재하지 않는 화자 ID입니다: " + speakerId);
        }
        List<Flag> flags = speakerId == null || !isSpeakerConfirmed(project, speakerId)
                ? withFlag(row.flags(), Flag.SPEAKER_UNSURE)
                : withoutFlag(row.flags(), Flag.SPEAKER_UNSURE);
        Row updated = new Row(row.id(), row.kind(), row.startMs(), speakerId, row.ko(), row.ja(),
                row.segIds(), flags);
        return replaceRow(project, rowIndex, updated);
    }

    static Project toggleFlag(Project project, int rowIndex, Flag flag) {
        Objects.requireNonNull(flag, "flag");
        Row row = rowAt(project, rowIndex);
        return setFlag(project, rowIndex, flag, !row.flags().contains(flag));
    }

    static Project setFlag(Project project, int rowIndex, Flag flag, boolean enabled) {
        Objects.requireNonNull(flag, "flag");
        Row row = rowAt(project, rowIndex);
        if (enabled && flag == Flag.SPEAKER_UNSURE && row.kind() == RowKind.QUESTION_JA) {
            return project;
        }
        List<Flag> next = enabled ? withFlag(row.flags(), flag) : withoutFlag(row.flags(), flag);
        if (next.equals(row.flags())) {
            return project;
        }
        Row updated = new Row(row.id(), row.kind(), row.startMs(), row.speakerId(), row.ko(), row.ja(),
                row.segIds(), next);
        return replaceRow(project, rowIndex, updated);
    }

    static Project clearAllFlags(Project project, int rowIndex) {
        Row row = rowAt(project, rowIndex);
        if (row.flags().isEmpty()) {
            return project;
        }
        Row updated = new Row(row.id(), row.kind(), row.startMs(), row.speakerId(), row.ko(), row.ja(),
                row.segIds(), List.of());
        return replaceRow(project, rowIndex, updated);
    }

    /**
     * 화자표 항목의 이름과 확정 여부를 수정한다.
     * 미확정에서 확정으로 바뀌면 해당 화자 행의 SPEAKER_UNSURE를 모두 해제하고,
     * 확정에서 미확정으로 바뀌면 해당 화자 행에 SPEAKER_UNSURE를 다시 표시한다.
     */
    static Project updateSpeaker(Project project, String speakerId, String name, boolean confirmed) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(speakerId, "speakerId");
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("화자 이름이 비어 있습니다");
        }
        Speaker old = findSpeaker(project, speakerId);
        if (old == null) {
            throw new IllegalArgumentException("존재하지 않는 화자 ID입니다: " + speakerId);
        }
        List<Speaker> speakers = new ArrayList<>(project.speakers().size());
        for (Speaker s : project.speakers()) {
            speakers.add(s.id().equals(speakerId) ? new Speaker(s.id(), trimmed, confirmed) : s);
        }
        List<Row> rows = project.rows();
        if (old.confirmed() != confirmed) {
            List<Row> updatedRows = new ArrayList<>(rows.size());
            for (Row r : rows) {
                if (speakerId.equals(r.speakerId()) && r.kind() != RowKind.QUESTION_JA) {
                    List<Flag> flags = confirmed
                            ? withoutFlag(r.flags(), Flag.SPEAKER_UNSURE)
                            : withFlag(r.flags(), Flag.SPEAKER_UNSURE);
                    updatedRows.add(new Row(r.id(), r.kind(), r.startMs(), r.speakerId(), r.ko(), r.ja(),
                            r.segIds(), flags));
                } else {
                    updatedRows.add(r);
                }
            }
            rows = List.copyOf(updatedRows);
        }
        return copy(project, project.videoType(), List.copyOf(speakers), rows, project.ignoredSegIds());
    }

    /** 화자표에 새 화자를 추가한다. ID는 기존 화자와 겹치지 않는 S1, S2… 순서로 부여한다. */
    static Project addSpeaker(Project project, String name, boolean confirmed) {
        Objects.requireNonNull(project, "project");
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("화자 이름이 비어 있습니다");
        }
        Set<String> usedIds = project.speakers().stream().map(Speaker::id).collect(Collectors.toSet());
        int n = 1;
        while (usedIds.contains("S" + n)) {
            n++;
        }
        List<Speaker> speakers = new ArrayList<>(project.speakers());
        speakers.add(new Speaker("S" + n, trimmed, confirmed));
        return copy(project, project.videoType(), List.copyOf(speakers), project.rows(), project.ignoredSegIds());
    }

    /** 숨긴 구간(project.ignoredSegIds)과 rows.json의 일부 무시 단위(ignoredUnitIds)를 시간 순으로 합쳐 돌려준다(D-033·D-073). */
    static List<HiddenItem> hiddenItems(Project project, RowsResult rowsResult) {
        Objects.requireNonNull(project, "project");
        List<HiddenItem> result = new ArrayList<>();
        Map<Integer, SttSegment> byId = segmentMap(project);
        Set<Integer> ignoredSegs = new HashSet<>(project.ignoredSegIds());
        for (Integer id : project.ignoredSegIds()) {
            SttSegment seg = byId.get(id);
            if (seg != null) {
                result.add(new HiddenItem(seg.id(), null, seg.startMs(), seg.endMs(),
                        seg.speakerId(), seg.lang(), seg.text(), seg.ko(), seg.words()));
            }
        }
        if (rowsResult != null && !rowsResult.ignoredUnitIds().isEmpty()) {
            Set<String> existingRowIds = project.rows().stream().map(Row::id).collect(Collectors.toSet());
            Map<Integer, Unit> unitById = new HashMap<>(rowsResult.units().size() * 2);
            for (Unit u : rowsResult.units()) {
                unitById.put(u.id(), u);
            }
            for (Integer unitId : rowsResult.ignoredUnitIds()) {
                Unit u = unitById.get(unitId);
                if (u != null && !ignoredSegs.contains(u.segId())
                        && !existingRowIds.contains(RESTORED_UNIT_PREFIX + u.id())) {
                    result.add(new HiddenItem(u.segId(), u.id(), u.startMs(), u.endMs(),
                            u.speakerId(), u.lang(), u.text(), u.ko(), u.words()));
                }
            }
        }
        result.sort(Comparator.comparingLong(HiddenItem::displayStartMs)
                .thenComparingInt(HiddenItem::segId)
                .thenComparingInt(h -> h.unitId() == null ? 0 : h.unitId()));
        return List.copyOf(result);
    }

    static Project restoreHiddenItem(Project project, HiddenItem item, RowsResult rowsResult) {
        Objects.requireNonNull(item, "item");
        if (item.isUnit()) {
            return restoreIgnoredUnit(project, item.unitId(), rowsResult);
        }
        return restoreIgnoredSegment(project, item.segId());
    }

    /** 숨긴 구간 하나를 LINE 행으로 되살려 시간 순서에 맞는 위치에 넣고 ignoredSegIds에서 뺀다(D-033). */
    static Project restoreIgnoredSegment(Project project, int segId) {
        Objects.requireNonNull(project, "project");
        if (!project.ignoredSegIds().contains(segId)) {
            throw new IllegalArgumentException("숨긴 구간 목록에 없는 구간 ID입니다: " + segId);
        }
        Map<Integer, SttSegment> byId = segmentMap(project);
        SttSegment seg = byId.get(segId);
        if (seg == null) {
            throw new IllegalArgumentException("STT 구간 목록에 없는 구간 ID입니다: " + segId);
        }
        String id = nextRowId(project.rows(), "r" + segId);
        Row restored = buildRestoredRow(project, id, segId, seg.lang(), seg.speakerId(),
                seg.text(), seg.ko(), seg.words(), seg.startMs());
        List<Row> rows = insertByTime(project.rows(), restored, segId, byId);
        List<Integer> nextIgnored = project.ignoredSegIds().stream()
                .filter(existingId -> existingId != segId)
                .toList();
        return copy(project, project.videoType(), project.speakers(), rows, nextIgnored);
    }

    /** rows.json의 일부 무시 단위(ignoredUnitIds)를 해당 절의 텍스트와 시각으로 LINE 행으로 복구한다(D-073). */
    static Project restoreIgnoredUnit(Project project, int unitId, RowsResult rowsResult) {
        Objects.requireNonNull(project, "project");
        if (rowsResult == null || !rowsResult.ignoredUnitIds().contains(unitId)) {
            throw new IllegalArgumentException("무시 단위 목록에 없는 단위 ID입니다: " + unitId);
        }
        Unit target = null;
        for (Unit u : rowsResult.units()) {
            if (u.id() == unitId) {
                target = u;
                break;
            }
        }
        if (target == null) {
            throw new IllegalArgumentException("rows.json에 없는 단위 ID입니다: " + unitId);
        }
        String rowId = RESTORED_UNIT_PREFIX + unitId;
        for (Row r : project.rows()) {
            if (rowId.equals(r.id())) {
                throw new IllegalArgumentException("이미 복구된 단위입니다: " + unitId);
            }
        }
        Row restored = buildRestoredRow(project, rowId, target.segId(), target.lang(), target.speakerId(),
                target.text(), target.ko(), target.words(), target.startMs());
        List<Row> rows = insertByTime(project.rows(), restored, target.segId(), segmentMap(project));
        return copy(project, project.videoType(), project.speakers(), rows, project.ignoredSegIds());
    }

    /**
     * 행을 복구 가능하게 숨길 수 있는지 확인한다(D-033).
     * 연결된 STT 구간이 없거나 다른 행과 구간 ID를 공유하는 행은 숨기면 복구할 수 없으므로 막는다.
     * 단, rows.json 무시 단위에서 복구한 행(ru<unitId>)은 제거 시 해당 단위가 다시 숨긴 목록에 돌아오므로 허용한다.
     */
    static boolean canHideRow(Project project, int rowIndex, RowsResult rowsResult) {
        if (project == null || rowIndex < 0 || rowIndex >= project.rows().size()) {
            return false;
        }
        Row target = project.rows().get(rowIndex);
        if (isRestoredUnitRow(target, rowsResult)) {
            return true;
        }
        if (target.segIds().isEmpty()) {
            return false;
        }
        Set<Integer> usedByOthers = new HashSet<>();
        for (int i = 0; i < project.rows().size(); i++) {
            if (i != rowIndex) {
                usedByOthers.addAll(project.rows().get(i).segIds());
            }
        }
        for (Integer segId : target.segIds()) {
            if (usedByOthers.contains(segId)) {
                return false;
            }
        }
        return true;
    }

    static boolean canHideRow(Project project, int rowIndex) {
        return canHideRow(project, rowIndex, null);
    }

    static Project hideRow(Project project, int rowIndex) {
        return hideRow(project, rowIndex, null);
    }

    /** 검수 행을 숨긴다. 복구 불가한 공유 구간·빈 구간 행은 거부해 편집 손실을 막는다(D-033). */
    static Project hideRow(Project project, int rowIndex, RowsResult rowsResult) {
        Row removed = rowAt(project, rowIndex);
        if (!canHideRow(project, rowIndex, rowsResult)) {
            throw new IllegalArgumentException("다른 행과 STT 구간을 공유하거나 연결된 구간이 없어 숨길 수 없습니다");
        }
        List<Row> remaining = new ArrayList<>(project.rows().size() - 1);
        for (int i = 0; i < project.rows().size(); i++) {
            if (i != rowIndex) {
                remaining.add(project.rows().get(i));
            }
        }
        if (isRestoredUnitRow(removed, rowsResult)) {
            return copy(project, project.videoType(), project.speakers(), List.copyOf(remaining),
                    project.ignoredSegIds());
        }
        Set<Integer> nextIgnored = new TreeSet<>(project.ignoredSegIds());
        nextIgnored.addAll(removed.segIds());
        return copy(project, project.videoType(), project.speakers(), List.copyOf(remaining), List.copyOf(nextIgnored));
    }

    /** STT 구간에서 한국어 행 시작 시각(첫 단어 시각, 없으면 구간 시작, D-040)을 구한다. */
    static long segmentStartMs(SttSegment seg) {
        List<Word> words = koWords(seg);
        return words.isEmpty() ? seg.startMs() : words.getFirst().startMs();
    }

    static List<Word> koWords(SttSegment seg) {
        return KOREAN.equals(seg.lang()) || seg.ko() == null ? seg.words() : seg.ko().words();
    }

    static String koText(SttSegment seg) {
        return KOREAN.equals(seg.lang()) ? seg.text() : seg.ko() == null ? "" : seg.ko().text();
    }

    static long firstKoStartMs(List<SttSegment> segs) {
        for (SttSegment s : segs) {
            if (!koText(s).isBlank()) {
                return segmentStartMs(s);
            }
        }
        return segmentStartMs(segs.getFirst());
    }

    static List<SttSegment> lookupSegments(Project project, List<Integer> segIds) {
        if (segIds == null || segIds.isEmpty()) {
            return List.of();
        }
        Map<Integer, SttSegment> byId = segmentMap(project);
        List<SttSegment> result = new ArrayList<>(segIds.size());
        for (Integer id : segIds) {
            SttSegment seg = byId.get(id);
            if (seg != null) {
                result.add(seg);
            }
        }
        return result;
    }

    static Map<Integer, SttSegment> segmentMap(Project project) {
        Map<Integer, SttSegment> map = new HashMap<>(project.sttSegments().size() * 2);
        for (SttSegment s : project.sttSegments()) {
            map.put(s.id(), s);
        }
        return map;
    }

    static String joinSegmentText(Project project, List<Integer> segIds) {
        return lookupSegments(project, segIds).stream()
                .map(SttSegment::text)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.joining(" "));
    }

    private static String joinJapaneseSegmentText(Project project, List<Integer> segIds) {
        return lookupSegments(project, segIds).stream()
                .filter(s -> JAPANESE.equals(s.lang()))
                .map(SttSegment::text)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.joining(" "));
    }

    static String joinSegmentKo(List<SttSegment> segs) {
        return segs.stream()
                .map(ReviewEdits::koText)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.joining(" "));
    }

    static List<Flag> withFlag(List<Flag> flags, Flag flag) {
        if (flags.contains(flag)) {
            return canonicalFlags(flags);
        }
        List<Flag> next = new ArrayList<>(flags);
        next.add(flag);
        return canonicalFlags(next);
    }

    static List<Flag> withoutFlag(List<Flag> flags, Flag flag) {
        if (!flags.contains(flag)) {
            return flags;
        }
        List<Flag> next = new ArrayList<>(flags.size());
        for (Flag f : flags) {
            if (f != flag) {
                next.add(f);
            }
        }
        return List.copyOf(next);
    }

    static List<Flag> unionFlags(List<Flag> a, List<Flag> b) {
        List<Flag> combined = new ArrayList<>(a);
        for (Flag f : b) {
            if (!combined.contains(f)) {
                combined.add(f);
            }
        }
        return canonicalFlags(combined);
    }

    static String nextRowId(List<Row> rows, String base) {
        Set<String> used = rows.stream().map(Row::id).collect(Collectors.toSet());
        if (!used.contains(base)) {
            return base;
        }
        int suffix = 2;
        while (used.contains(base + "_" + suffix)) {
            suffix++;
        }
        return base + "_" + suffix;
    }

    static Row rowAt(Project project, int rowIndex) {
        Objects.requireNonNull(project, "project");
        if (rowIndex < 0 || rowIndex >= project.rows().size()) {
            throw new IndexOutOfBoundsException("잘못된 행 인덱스입니다: " + rowIndex);
        }
        return project.rows().get(rowIndex);
    }

    static Project copy(
            Project p,
            VideoType videoType,
            List<Speaker> speakers,
            List<Row> rows,
            List<Integer> ignoredSegIds) {
        return new Project(
                p.version(),
                p.source(),
                p.meta(),
                videoType,
                speakers,
                p.sttSegments(),
                rows,
                ignoredSegIds,
                p.glossary(),
                p.stages());
    }

    static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static Row buildRestoredRow(
            Project project,
            String rowId,
            int segId,
            String lang,
            String speakerId,
            String text,
            KoCandidate koCandidate,
            List<Word> words,
            long fallbackStartMs) {
        boolean korean = KOREAN.equals(lang);
        String ko = korean ? (text == null ? "" : text) : koCandidate == null ? "" : koCandidate.text();
        String ja = JAPANESE.equals(lang) ? text : null;
        List<Word> targetWords = korean || koCandidate == null ? words : koCandidate.words();
        long startMs = targetWords == null || targetWords.isEmpty()
                ? fallbackStartMs
                : targetWords.getFirst().startMs();
        List<Flag> flags = new ArrayList<>(2);
        if (speakerId == null || !isSpeakerConfirmed(project, speakerId)) {
            flags.add(Flag.SPEAKER_UNSURE);
        }
        if (!korean || ko.isBlank()) {
            flags.add(Flag.TEXT_UNSURE);
        }
        return new Row(rowId, RowKind.LINE, startMs, speakerId, ko, ja, List.of(segId), List.copyOf(flags));
    }

    private static List<Row> insertByTime(List<Row> existing, Row restored, int segId, Map<Integer, SttSegment> byId) {
        List<Row> rows = new ArrayList<>(existing);
        long startMs = restored.startMs();
        int insertAt = rows.size();
        for (int i = 0; i < rows.size(); i++) {
            Row cur = rows.get(i);
            Long curMs = effectiveStartMs(cur, byId);
            if (curMs == null) {
                continue;
            }
            if (curMs > startMs) {
                insertAt = i;
                break;
            }
            if (curMs == startMs && !cur.segIds().isEmpty() && cur.segIds().getFirst() > segId) {
                insertAt = i;
                break;
            }
        }
        rows.add(insertAt, restored);
        return List.copyOf(rows);
    }

    private static boolean isRestoredUnitRow(Row row, RowsResult rowsResult) {
        if (rowsResult == null || row.id() == null || !row.id().startsWith(RESTORED_UNIT_PREFIX)) {
            return false;
        }
        String suffix = row.id().substring(RESTORED_UNIT_PREFIX.length());
        try {
            int unitId = Integer.parseInt(suffix);
            return rowsResult.ignoredUnitIds().contains(unitId);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static Long effectiveStartMs(Row row, Map<Integer, SttSegment> byId) {
        if (row.startMs() != null) {
            return row.startMs();
        }
        for (Integer segId : row.segIds()) {
            SttSegment seg = byId.get(segId);
            if (seg != null) {
                return seg.startMs();
            }
        }
        return null;
    }

    private static Speaker findSpeaker(Project project, String speakerId) {
        for (Speaker s : project.speakers()) {
            if (s.id().equals(speakerId)) {
                return s;
            }
        }
        return null;
    }

    private static boolean isSpeakerConfirmed(Project project, String speakerId) {
        Speaker s = findSpeaker(project, speakerId);
        return s != null && s.confirmed();
    }

    private static List<Flag> canonicalFlags(List<Flag> flags) {
        List<Flag> ordered = new ArrayList<>(flags.size());
        for (Flag f : Flag.values()) {
            if (flags.contains(f)) {
                ordered.add(f);
            }
        }
        return List.copyOf(ordered);
    }

    private static Project replaceRow(Project project, int rowIndex, Row updated) {
        List<Row> rows = new ArrayList<>(project.rows());
        rows.set(rowIndex, updated);
        return copy(project, project.videoType(), project.speakers(), List.copyOf(rows), project.ignoredSegIds());
    }
}
