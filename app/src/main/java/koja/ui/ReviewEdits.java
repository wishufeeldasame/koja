package koja.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import koja.core.ProjectFiles;
import koja.core.StageStore;
import koja.core.StageStore.RowsResult;
import koja.core.StageStore.Unit;
import koja.core.StageStore.UnitRow;
import koja.engine.Pipeline;

/**
 * 검수 화면의 순수 데이터 편집 연산(JavaFX 비의존).
 * 모든 메서드는 원본 {@link Project}를 변경하지 않고 새 {@link Project}를 돌려준다.
 * 행 분리·병합은 {@link RowSplitMerge}에 위임한다.
 */
final class ReviewEdits {
    private static final String KOREAN = "ko";
    private static final String JAPANESE = "ja";
    static final String RESTORED_UNIT_PREFIX = "ru";
    static final String RESTORED_SEGMENT_PREFIX = "rs";
    private static final Pattern RESTORED_UNIT_TOKEN = Pattern.compile("(?:^|\\+)ru(\\d+)(?=$|_|\\+)");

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

    /** rows.json 연결 결과. 손상되었거나 현재 project.json과 맞지 않으면 rows는 null이고 warning에 이유를 담는다. */
    record RowsLoadResult(RowsResult rows, String warning) {
        boolean hasWarning() {
            return warning != null && !warning.isBlank();
        }
    }

    /**
     * project.json과 같은 구조화 실행의 rows.json만 연결한다.
     * 같은 폴더의 백업 파일(project.json이 아님)이나 엔진·구간 범위가 어긋난 rows.json은 연결하지 않으며,
     * 파일이 손상된 경우 오류를 삼키지 않고 경고 문구로 알린다(D-073).
     */
    static RowsLoadResult loadRowsResult(Path projectFile, Project project) {
        if (projectFile == null || project == null) {
            return new RowsLoadResult(null, null);
        }
        // 폴더의 rows.json은 project.json 전용이다. 백업 파일에는 연결하지 않는다.
        if (!ProjectFiles.PROJECT.equals(projectFile.getFileName().toString())) {
            return new RowsLoadResult(null, null);
        }
        Project.Stage stage = project.stages() == null ? null : project.stages().get(Pipeline.ROWS);
        if (stage == null || !stage.done() || "segment-1to1".equals(stage.engine())) {
            return new RowsLoadResult(null, null);
        }
        Path rowsFile = projectFile.toAbsolutePath().resolveSibling(ProjectFiles.ROWS);
        if (!Files.isRegularFile(rowsFile)) {
            return new RowsLoadResult(null, null);
        }
        RowsResult loaded;
        try {
            loaded = StageStore.loadRows(rowsFile);
        } catch (IOException e) {
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            return new RowsLoadResult(null,
                    "rows.json을 읽을 수 없어 일부 숨긴 절을 표시하지 못했습니다(" + msg
                            + "). 처리 → 전사·화자 구분·구조화·번역 실행으로 구조화를 다시 실행할 수 있습니다.");
        }
        if (!isConsistentWithProject(project, stage.engine(), loaded)) {
            return new RowsLoadResult(null,
                    "현재 폴더의 rows.json이 이 프로젝트의 구조화 결과와 일치하지 않아 일부 숨긴 절 연결을 비활성화했습니다.");
        }
        return new RowsLoadResult(loaded, null);
    }

    static boolean isConsistentWithProject(Project project, String stageEngine, RowsResult rowsResult) {
        if (!Objects.equals(stageEngine, rowsResult.engine())) {
            return false;
        }
        Map<Integer, SttSegment> byId = segmentMap(project);
        Map<Integer, Unit> unitById = unitMap(rowsResult);
        for (Unit u : rowsResult.units()) {
            SttSegment parent = byId.get(u.segId());
            if (parent == null) {
                return false;
            }
            if (u.startMs() < parent.startMs() || u.endMs() > parent.endMs()) {
                return false;
            }
            if (!Objects.equals(u.lang(), parent.lang())) {
                return false;
            }
        }
        Map<String, List<Integer>> unitRowSegIds = new HashMap<>(rowsResult.rows().size() * 2);
        for (UnitRow ur : rowsResult.rows()) {
            Set<Integer> segs = new TreeSet<>();
            for (Integer uid : ur.unitIds()) {
                Unit u = unitById.get(uid);
                if (u != null) {
                    segs.add(u.segId());
                }
            }
            unitRowSegIds.put(ur.id(), List.copyOf(segs));
        }
        for (Row row : project.rows()) {
            List<Integer> expectedSegs = unitRowSegIds.get(row.id());
            if (expectedSegs != null && !expectedSegs.equals(row.segIds())) {
                return false;
            }
        }
        return true;
    }

    static boolean willLoseFieldsOnKindChange(Project project, int rowIndex, RowKind targetKind) {
        Objects.requireNonNull(targetKind, "targetKind");
        Row row = rowAt(project, rowIndex);
        if (targetKind != RowKind.QUESTION_JA || row.kind() == RowKind.QUESTION_JA) {
            return false;
        }
        return !isBlank(row.ko()) || row.speakerId() != null || row.startMs() != null;
    }

    static Project setRowKind(Project project, int rowIndex, RowKind kind) {
        return setRowKind(project, rowIndex, kind, null, false);
    }

    static Project setRowKind(Project project, int rowIndex, RowKind kind, RowsResult rowsResult) {
        return setRowKind(project, rowIndex, kind, rowsResult, false);
    }

    /**
     * 행 종류를 바꾼다. QUESTION_JA로 바꿀 때 한국어·화자·시각이 지워지면 allowDiscardFields=true 확인을 요구한다.
     * rows.json이 있으면 해당 행에 실제로 속한 절(Unit)만 참조하고, 대응을 잃었으면 시각을 0으로 만들지 않고 비운다(절대 규칙 1·2).
     */
    static Project setRowKind(
            Project project, int rowIndex, RowKind kind, RowsResult rowsResult, boolean allowDiscardFields) {
        Objects.requireNonNull(kind, "kind");
        Row row = rowAt(project, rowIndex);
        if (row.kind() == kind) {
            return project;
        }
        if (!allowDiscardFields && willLoseFieldsOnKindChange(project, rowIndex, kind)) {
            throw new IllegalStateException("QUESTION_JA로 바꾸면 한국어·화자·시각이 비워집니다. 확인이 필요합니다");
        }
        List<Unit> matchedUnits = findMatchingUnits(row, rowsResult);
        // 부모 STT 구간 전체 폴백은 M2(1:1) 행에만 허용한다. 구조화 프로젝트에서 rows.json이나 절 대응을 잃었으면 비워 둔다.
        boolean useParentSegmentFallback = rowsResult == null && !isStructuredProject(project);
        if (kind == RowKind.QUESTION_JA) {
            List<Flag> flags = withoutFlag(row.flags(), Flag.SPEAKER_UNSURE);
            String ja = row.ja();
            if (isBlank(ja)) {
                String jaFromSource = useParentSegmentFallback
                        ? joinJapaneseSegmentText(project, row.segIds())
                        : joinJapaneseUnitText(matchedUnits);
                if (!jaFromSource.isEmpty()) {
                    ja = jaFromSource;
                } else {
                    ja = "";
                    flags = withFlag(flags, Flag.TEXT_UNSURE);
                }
            }
            Row updated = new Row(row.id(), kind, null, null, null, ja, row.segIds(), flags);
            return replaceRow(project, rowIndex, updated);
        }
        if (row.kind() == RowKind.QUESTION_JA) {
            Long startMs;
            String speakerId;
            String ko;
            boolean autoFilledNonKorean = false;
            if (!useParentSegmentFallback) {
                if (!matchedUnits.isEmpty()) {
                    startMs = firstKoUnitStartMs(matchedUnits);
                    speakerId = matchedUnits.getFirst().speakerId();
                    if (isBlank(row.ko())) {
                        ko = joinUnitKo(matchedUnits);
                        autoFilledNonKorean = matchedUnits.stream().anyMatch(u -> !KOREAN.equals(u.lang()));
                    } else {
                        ko = row.ko();
                    }
                } else {
                    // 절 대응을 복원할 수 없으면 시각을 0초로 지어내지 않고 비워 둔다(절대 규칙 1·2).
                    startMs = null;
                    speakerId = null;
                    ko = isBlank(row.ko()) ? "" : row.ko();
                }
            } else {
                List<SttSegment> segs = lookupSegments(project, row.segIds());
                startMs = segs.isEmpty() ? null : firstKoStartMs(segs);
                speakerId = segs.isEmpty() ? null : segs.getFirst().speakerId();
                if (isBlank(row.ko())) {
                    ko = joinSegmentKo(segs);
                    autoFilledNonKorean = segs.stream().anyMatch(s -> !KOREAN.equals(s.lang()));
                } else {
                    ko = row.ko();
                }
            }
            List<Flag> flags = row.flags();
            if (speakerId == null || !isSpeakerConfirmed(project, speakerId)) {
                flags = withFlag(flags, Flag.SPEAKER_UNSURE);
            }
            if (isBlank(ko) || autoFilledNonKorean) {
                flags = withFlag(flags, Flag.TEXT_UNSURE);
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

    /** 화자표에 새 화자를 추가한다. 자동 화자 구분(S1…)과 겹치지 않도록 수동 접두사 M1, M2…를 부여한다. */
    static Project addSpeaker(Project project, String name, boolean confirmed) {
        Objects.requireNonNull(project, "project");
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("화자 이름이 비어 있습니다");
        }
        Set<String> usedIds = project.speakers().stream().map(Speaker::id).collect(Collectors.toSet());
        int n = 1;
        while (usedIds.contains("M" + n)) {
            n++;
        }
        List<Speaker> speakers = new ArrayList<>(project.speakers());
        speakers.add(new Speaker("M" + n, trimmed, confirmed));
        return copy(project, project.videoType(), List.copyOf(speakers), project.rows(), project.ignoredSegIds());
    }

    /**
     * 숨긴 구간(project.ignoredSegIds)과 rows.json의 일부만 무시된 절(ignoredUnitIds)을 시간 순으로 합친다(D-033·D-073).
     * 모든 절이 무시된 구간은 project.ignoredSegIds로만 관리하므로, 전체 복원 뒤 개별 절이 중복 노출되지 않는다.
     */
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
            Map<Integer, Unit> unitById = unitMap(rowsResult);
            // rows.json의 행이 하나라도 쓰는 segId만 "일부 절만 무시된 구간"이다.
            Set<Integer> partiallyUsedSegs = new HashSet<>();
            for (UnitRow ur : rowsResult.rows()) {
                for (Integer uid : ur.unitIds()) {
                    Unit u = unitById.get(uid);
                    if (u != null) {
                        partiallyUsedSegs.add(u.segId());
                    }
                }
            }
            Set<Integer> restoredUnits = restoredUnitIdsInProject(project);
            for (Integer unitId : rowsResult.ignoredUnitIds()) {
                Unit u = unitById.get(unitId);
                if (u != null && partiallyUsedSegs.contains(u.segId())
                        && !ignoredSegs.contains(u.segId())
                        && !restoredUnits.contains(u.id())) {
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
        return restoreIgnoredSegment(project, item.segId(), rowsResult);
    }

    static Project restoreIgnoredSegment(Project project, int segId) {
        return restoreIgnoredSegment(project, segId, null);
    }

    /** 숨긴 구간 하나를 LINE 행으로 되살려 시간 순서에 맞는 위치에 넣고 ignoredSegIds에서 뺀다(D-033). */
    static Project restoreIgnoredSegment(Project project, int segId, RowsResult rowsResult) {
        Objects.requireNonNull(project, "project");
        if (!project.ignoredSegIds().contains(segId)) {
            throw new IllegalArgumentException("숨긴 구간 목록에 없는 구간 ID입니다: " + segId);
        }
        Map<Integer, SttSegment> byId = segmentMap(project);
        SttSegment seg = byId.get(segId);
        if (seg == null) {
            throw new IllegalArgumentException("STT 구간 목록에 없는 구간 ID입니다: " + segId);
        }
        // rows.json의 UnitRow ID(r1..rN)와 충돌해 거짓 불일치가 생기지 않도록 전용 접두사(rs)와 예약 ID 회피를 함께 쓴다.
        String id = nextRowId(project.rows(), rowsResult, RESTORED_SEGMENT_PREFIX + segId);
        Row restored = buildRestoredRow(project, id, segId, seg.lang(), seg.speakerId(),
                seg.text(), seg.ko(), seg.words(), seg.startMs());
        List<Row> rows = insertByTime(project.rows(), restored, segId, byId, rowsResult);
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
        Unit target = unitMap(rowsResult).get(unitId);
        if (target == null) {
            throw new IllegalArgumentException("rows.json에 없는 단위 ID입니다: " + unitId);
        }
        if (restoredUnitIdsInProject(project).contains(unitId)) {
            throw new IllegalArgumentException("이미 복구된 단위입니다: " + unitId);
        }
        String rowId = RESTORED_UNIT_PREFIX + unitId;
        Row restored = buildRestoredRow(project, rowId, target.segId(), target.lang(), target.speakerId(),
                target.text(), target.ko(), target.words(), target.startMs());
        List<Row> rows = insertByTime(project.rows(), restored, target.segId(), segmentMap(project), rowsResult);
        return copy(project, project.videoType(), project.speakers(), rows, project.ignoredSegIds());
    }

    /**
     * 행을 복구 가능하게 숨길 수 있는지 확인한다(D-033).
     * 연결된 STT 구간이 없거나 다른 행과 구간 ID를 공유하는 행은 숨기면 복구할 수 없으므로 막는다.
     * 단, rows.json 무시 단위에서 복구한 단일 행(ru<unitId>)은 같은 복원 단위 토큰을 가진 다른 행이 없을 때만 허용한다.
     */
    static boolean canHideRow(Project project, int rowIndex, RowsResult rowsResult) {
        if (project == null || rowIndex < 0 || rowIndex >= project.rows().size()) {
            return false;
        }
        Row target = project.rows().get(rowIndex);
        if (isPureRestoredUnitRow(target, rowsResult)) {
            Integer unitId = pureRestoredUnitId(target.id());
            for (int i = 0; i < project.rows().size(); i++) {
                if (i != rowIndex && restoredUnitIdsInRowId(project.rows().get(i).id()).contains(unitId)) {
                    return false;
                }
            }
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
        // 일부 절만 무시된 구간의 행을 숨기면 복원 시 부모 구간 전체가 살아나 무시 절과 중복되므로 숨기기를 막는다(D-033·D-073).
        if (rowsResult != null && !rowsResult.ignoredUnitIds().isEmpty()) {
            Map<Integer, Unit> unitById = unitMap(rowsResult);
            Set<Integer> segsWithIgnoredUnits = new HashSet<>();
            for (Integer ignoredUnitId : rowsResult.ignoredUnitIds()) {
                Unit u = unitById.get(ignoredUnitId);
                if (u != null) {
                    segsWithIgnoredUnits.add(u.segId());
                }
            }
            for (Integer segId : target.segIds()) {
                if (segsWithIgnoredUnits.contains(segId)) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean canHideRow(Project project, int rowIndex) {
        return canHideRow(project, rowIndex, null);
    }

    /**
     * 이 행을 숨긴 뒤 되살릴 때 교정·번역·화자·종류·묶음 변경이 사라지는지 확인한다.
     * project.json은 숨긴 행을 별도 저장하지 않고 ignoredSegIds만 보관하므로 편집 손실 여부를 사전에 알린다.
     */
    static boolean willLoseEditsOnHide(Project project, int rowIndex, RowsResult rowsResult) {
        Row target = rowAt(project, rowIndex);
        if (isPureRestoredUnitRow(target, rowsResult)) {
            Integer unitId = pureRestoredUnitId(target.id());
            Unit unit = unitId == null ? null : unitMap(rowsResult).get(unitId);
            if (unit == null) {
                return true;
            }
            Row baseline = buildRestoredRow(project, target.id(), unit.segId(), unit.lang(), unit.speakerId(),
                    unit.text(), unit.ko(), unit.words(), unit.startMs());
            return !sameEditableContent(target, baseline);
        }
        if (target.segIds().size() != 1) {
            return true;
        }
        SttSegment seg = segmentMap(project).get(target.segIds().getFirst());
        if (seg == null) {
            return true;
        }
        Row baseline = buildRestoredRow(project, target.id(), seg.id(), seg.lang(), seg.speakerId(),
                seg.text(), seg.ko(), seg.words(), seg.startMs());
        return !sameEditableContent(target, baseline);
    }

    static Project hideRow(Project project, int rowIndex) {
        return hideRow(project, rowIndex, null, false);
    }

    static Project hideRow(Project project, int rowIndex, RowsResult rowsResult) {
        return hideRow(project, rowIndex, rowsResult, false);
    }

    /**
     * 검수 행을 숨긴다.
     * 복구 불가한 공유 구간·빈 구간 행은 거부하며, 편집·번역 내용이 있는 행은 allowDiscardEdits=true 확인 없이는 숨기지 않는다.
     */
    static Project hideRow(Project project, int rowIndex, RowsResult rowsResult, boolean allowDiscardEdits) {
        Row removed = rowAt(project, rowIndex);
        if (!canHideRow(project, rowIndex, rowsResult)) {
            throw new IllegalArgumentException("다른 행과 STT 구간을 공유하거나 연결된 구간이 없어 숨길 수 없습니다");
        }
        if (!allowDiscardEdits && willLoseEditsOnHide(project, rowIndex, rowsResult)) {
            throw new IllegalStateException("교정·번역·화자·종류 변경이 있는 행은 확인 없이 숨길 수 없습니다");
        }
        List<Row> remaining = new ArrayList<>(project.rows().size() - 1);
        for (int i = 0; i < project.rows().size(); i++) {
            if (i != rowIndex) {
                remaining.add(project.rows().get(i));
            }
        }
        if (isPureRestoredUnitRow(removed, rowsResult)) {
            return copy(project, project.videoType(), project.speakers(), List.copyOf(remaining),
                    project.ignoredSegIds());
        }
        Set<Integer> nextIgnored = new TreeSet<>(project.ignoredSegIds());
        nextIgnored.addAll(removed.segIds());
        return copy(project, project.videoType(), project.speakers(), List.copyOf(remaining), List.copyOf(nextIgnored));
    }

    /** 행 ID 문자열에 포함된 모든 복원 단위 ID(ru<N>)를 추출한다. 병합·분리 후에도 추적을 유지한다. */
    static Set<Integer> restoredUnitIdsInRowId(String rowId) {
        if (rowId == null || rowId.isEmpty()) {
            return Set.of();
        }
        Set<Integer> ids = new TreeSet<>();
        Matcher m = RESTORED_UNIT_TOKEN.matcher(rowId);
        while (m.find()) {
            try {
                ids.add(Integer.parseInt(m.group(1)));
            } catch (NumberFormatException ignored) {
                // 정수 범위를 넘는 토큰은 무시한다.
            }
        }
        return ids;
    }

    static Set<Integer> restoredUnitIdsInProject(Project project) {
        Set<Integer> ids = new HashSet<>();
        for (Row r : project.rows()) {
            ids.addAll(restoredUnitIdsInRowId(r.id()));
        }
        return ids;
    }

    /**
     * 두 행을 병합할 때 뒤 행의 복원 단위 ID(+ru<N>)를 병합 행 ID에 보존한다.
     * 병합된 행은 항상 파생 ID(+m 또는 +ru<N>)를 가져 원래 rows.json의 단일 UnitRow·단독 복구 행과 구분된다.
     */
    static String mergeRowIds(String firstId, String secondId) {
        Set<Integer> firstUnits = restoredUnitIdsInRowId(firstId);
        Set<Integer> secondUnits = restoredUnitIdsInRowId(secondId);
        StringBuilder sb = new StringBuilder(firstId);
        boolean appended = false;
        for (Integer unitId : secondUnits) {
            if (!firstUnits.contains(unitId)) {
                sb.append('+').append(RESTORED_UNIT_PREFIX).append(unitId);
                appended = true;
            }
        }
        if (!appended && !firstId.contains("+")) {
            sb.append("+m");
        }
        return sb.toString();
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
        return nextRowId(rows, null, base);
    }

    static String nextRowId(List<Row> rows, RowsResult rowsResult, String base) {
        Set<String> used = rows.stream().map(Row::id).collect(Collectors.toCollection(HashSet::new));
        if (rowsResult != null) {
            for (UnitRow ur : rowsResult.rows()) {
                if (ur.id() != null) {
                    used.add(ur.id());
                }
            }
        }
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

    static boolean isStructuredProject(Project project) {
        Project.Stage stage = project == null || project.stages() == null ? null : project.stages().get(Pipeline.ROWS);
        return stage != null && !"segment-1to1".equals(stage.engine());
    }

    /**
     * 본문 교정과 무관하게 행 ID·segIds로 rows.json의 원래 절(Unit)을 찾는다.
     * 분리(_1/_2)나 병합(+m/+ruN)된 행은 원래 UnitRow ID와 달라지므로 자동으로 매칭에서 제외된다.
     */
    static List<Unit> findMatchingUnits(Row row, RowsResult rowsResult) {
        if (rowsResult == null) {
            return List.of();
        }
        Map<Integer, Unit> byId = unitMap(rowsResult);
        if (isPureRestoredUnitRow(row, rowsResult)) {
            Integer unitId = pureRestoredUnitId(row.id());
            Unit u = unitId == null ? null : byId.get(unitId);
            if (u != null && List.of(u.segId()).equals(row.segIds())) {
                return List.of(u);
            }
            return List.of();
        }
        for (UnitRow ur : rowsResult.rows()) {
            if (Objects.equals(ur.id(), row.id())) {
                List<Unit> units = new ArrayList<>(ur.unitIds().size());
                Set<Integer> segs = new TreeSet<>();
                for (Integer uid : ur.unitIds()) {
                    Unit u = byId.get(uid);
                    if (u != null) {
                        units.add(u);
                        segs.add(u.segId());
                    }
                }
                if (List.copyOf(segs).equals(row.segIds())) {
                    return List.copyOf(units);
                }
                return List.of();
            }
        }
        return List.of();
    }

    private static Map<Integer, Unit> unitMap(RowsResult rowsResult) {
        Map<Integer, Unit> map = new HashMap<>(rowsResult.units().size() * 2);
        for (Unit u : rowsResult.units()) {
            map.put(u.id(), u);
        }
        return map;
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

    private static String joinJapaneseUnitText(List<Unit> units) {
        return units.stream()
                .filter(u -> JAPANESE.equals(u.lang()))
                .map(Unit::text)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.joining(" "));
    }

    static String unitKoText(Unit u) {
        return KOREAN.equals(u.lang()) ? (u.text() == null ? "" : u.text()) : u.ko() == null ? "" : u.ko().text();
    }

    private static long unitStartMs(Unit u) {
        List<Word> words = KOREAN.equals(u.lang()) || u.ko() == null ? u.words() : u.ko().words();
        return words == null || words.isEmpty() ? u.startMs() : words.getFirst().startMs();
    }

    private static long firstKoUnitStartMs(List<Unit> units) {
        for (Unit u : units) {
            if (!unitKoText(u).isBlank()) {
                return unitStartMs(u);
            }
        }
        return unitStartMs(units.getFirst());
    }

    static String joinUnitKo(List<Unit> units) {
        return units.stream()
                .map(ReviewEdits::unitKoText)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.joining(" "));
    }

    private static boolean sameEditableContent(Row a, Row b) {
        return a.kind() == b.kind()
                && Objects.equals(a.speakerId(), b.speakerId())
                && Objects.equals(normalizeEmpty(a.ko()), normalizeEmpty(b.ko()))
                && Objects.equals(normalizeEmpty(a.ja()), normalizeEmpty(b.ja()))
                && Objects.equals(canonicalFlags(a.flags()), canonicalFlags(b.flags()));
    }

    private static String normalizeEmpty(String s) {
        return s == null ? "" : s.trim();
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

    private static List<Row> insertByTime(
            List<Row> existing, Row restored, int segId, Map<Integer, SttSegment> byId, RowsResult rowsResult) {
        List<Row> rows = new ArrayList<>(existing);
        long startMs = restored.startMs();
        int insertAt = rows.size();
        for (int i = 0; i < rows.size(); i++) {
            Row cur = rows.get(i);
            Long curMs = effectiveStartMs(cur, byId, rowsResult);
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

    private static Integer pureRestoredUnitId(String rowId) {
        if (rowId == null || !rowId.startsWith(RESTORED_UNIT_PREFIX)) {
            return null;
        }
        String suffix = rowId.substring(RESTORED_UNIT_PREFIX.length());
        if (suffix.isEmpty()) {
            return null;
        }
        for (int i = 0; i < suffix.length(); i++) {
            if (!Character.isDigit(suffix.charAt(i))) {
                return null;
            }
        }
        try {
            return Integer.parseInt(suffix);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isPureRestoredUnitRow(Row row, RowsResult rowsResult) {
        if (rowsResult == null) {
            return false;
        }
        Integer unitId = pureRestoredUnitId(row.id());
        if (unitId == null || !rowsResult.ignoredUnitIds().contains(unitId)) {
            return false;
        }
        Unit unit = unitMap(rowsResult).get(unitId);
        return unit != null && List.of(unit.segId()).equals(row.segIds());
    }

    private static Long effectiveStartMs(Row row, Map<Integer, SttSegment> byId, RowsResult rowsResult) {
        if (row.startMs() != null) {
            return row.startMs();
        }
        if (rowsResult != null) {
            Map<Integer, Unit> units = unitMap(rowsResult);
            Integer restoredUnitId = pureRestoredUnitId(row.id());
            if (restoredUnitId != null) {
                Unit restored = units.get(restoredUnitId);
                if (restored != null) {
                    List<Word> words = restored.words();
                    return words == null || words.isEmpty() ? restored.startMs() : words.getFirst().startMs();
                }
            }
            for (UnitRow ur : rowsResult.rows()) {
                if (Objects.equals(ur.id(), row.id()) && !ur.unitIds().isEmpty()) {
                    Unit first = units.get(ur.unitIds().getFirst());
                    if (first != null) {
                        List<Word> words = first.words();
                        return words == null || words.isEmpty() ? first.startMs() : words.getFirst().startMs();
                    }
                }
            }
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
