package koja.ui;

import java.util.ArrayList;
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
import koja.core.Project.Row;
import koja.core.Project.RowKind;
import koja.core.Project.Speaker;
import koja.core.Project.SttSegment;
import koja.core.Project.VideoType;
import koja.core.Project.Word;

/**
 * 검수 화면의 순수 데이터 편집 연산(JavaFX 비의존).
 * 모든 메서드는 원본 {@link Project}를 변경하지 않고 새 {@link Project}를 돌려준다.
 * 행 분리·병합은 {@link RowSplitMerge}에 위임한다.
 */
final class ReviewEdits {
    private static final String KOREAN = "ko";
    private static final String JAPANESE = "ja";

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
     * QUESTION_JA에서 한국어 행으로 바꿀 때는 연결된 STT 구간에서 시간·화자·한국어 원문을 복구한다.
     */
    static Project setRowKind(Project project, int rowIndex, RowKind kind) {
        Objects.requireNonNull(kind, "kind");
        Row row = rowAt(project, rowIndex);
        if (row.kind() == kind) {
            return project;
        }
        if (kind == RowKind.QUESTION_JA) {
            String ja = isBlank(row.ja()) ? joinSegmentText(project, row.segIds()) : row.ja();
            List<Flag> flags = withoutFlag(row.flags(), Flag.SPEAKER_UNSURE);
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

    /** 숨긴 구간 목록(ignoredSegIds)에 대응하는 STT 구간을 순서대로 돌려준다. */
    static List<SttSegment> ignoredSegments(Project project) {
        Objects.requireNonNull(project, "project");
        if (project.ignoredSegIds().isEmpty()) {
            return List.of();
        }
        Map<Integer, SttSegment> byId = segmentMap(project);
        List<SttSegment> result = new ArrayList<>(project.ignoredSegIds().size());
        for (Integer id : project.ignoredSegIds()) {
            SttSegment seg = byId.get(id);
            if (seg != null) {
                result.add(seg);
            }
        }
        return List.copyOf(result);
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
        boolean korean = KOREAN.equals(seg.lang());
        String ko = koText(seg);
        String ja = JAPANESE.equals(seg.lang()) ? seg.text() : null;
        long startMs = segmentStartMs(seg);
        List<Flag> flags = new ArrayList<>(2);
        if (seg.speakerId() == null || !isSpeakerConfirmed(project, seg.speakerId())) {
            flags.add(Flag.SPEAKER_UNSURE);
        }
        if (!korean || ko.isBlank()) {
            flags.add(Flag.TEXT_UNSURE);
        }
        String id = nextRowId(project.rows(), "r" + segId);
        Row restored = new Row(id, RowKind.LINE, startMs, seg.speakerId(), ko, ja, List.of(segId), List.copyOf(flags));

        List<Row> rows = new ArrayList<>(project.rows());
        int insertAt = rows.size();
        for (int i = 0; i < rows.size(); i++) {
            Row existing = rows.get(i);
            Long existingMs = effectiveStartMs(existing, byId);
            if (existingMs == null) {
                continue;
            }
            if (existingMs > startMs) {
                insertAt = i;
                break;
            }
            if (existingMs == startMs && !existing.segIds().isEmpty() && existing.segIds().getFirst() > segId) {
                insertAt = i;
                break;
            }
        }
        rows.add(insertAt, restored);

        List<Integer> nextIgnored = project.ignoredSegIds().stream()
                .filter(existingId -> existingId != segId)
                .toList();
        return copy(project, project.videoType(), project.speakers(), List.copyOf(rows), nextIgnored);
    }

    /**
     * 검수 행을 숨겨 ignoredSegIds로 옮긴다.
     * D-045 이중 사용이나 행 분리로 다른 행이 같은 구간 ID를 아직 쓰고 있으면 그 ID는 무시 목록에 넣지 않는다.
     */
    static Project hideRow(Project project, int rowIndex) {
        Row removed = rowAt(project, rowIndex);
        List<Row> remaining = new ArrayList<>(project.rows().size() - 1);
        Set<Integer> stillUsed = new HashSet<>();
        for (int i = 0; i < project.rows().size(); i++) {
            if (i == rowIndex) {
                continue;
            }
            Row r = project.rows().get(i);
            remaining.add(r);
            stillUsed.addAll(r.segIds());
        }
        Set<Integer> nextIgnored = new TreeSet<>(project.ignoredSegIds());
        for (Integer segId : removed.segIds()) {
            if (!stillUsed.contains(segId)) {
                nextIgnored.add(segId);
            }
        }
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
