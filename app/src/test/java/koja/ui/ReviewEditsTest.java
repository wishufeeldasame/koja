package koja.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
import koja.core.StageStore.SpeakerRole;
import koja.core.StageStore.Unit;
import koja.core.StageStore.UnitRow;
import koja.engine.Pipeline;
import koja.ui.ReviewEdits.HiddenItem;
import koja.ui.ReviewEdits.RowsLoadResult;
import koja.ui.RowSplitMerge.SplitPlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewEditsTest {
    @TempDir
    Path tmp;

    private static Project sampleProject() {
        List<Speaker> speakers = List.of(
                new Speaker("S1", "선수A", true),
                new Speaker("S2", "화자 미확인 1", false));
        List<SttSegment> segments = List.of(
                new SttSegment(1, 1_000, 3_000, "질문입니다", "ja", "S2",
                        List.of(new Word(1_100, 2_800, "질문입니다")),
                        new KoCandidate("첫 답변입니다", List.of(new Word(1_200, 2_900, "첫 답변입니다")))),
                new SttSegment(2, 4_000, 7_000, "안녕하세요. 반갑습니다.", "ko", "S1",
                        List.of(new Word(4_150, 5_100, "안녕하세요."), new Word(5_400, 6_800, "반갑습니다.")),
                        null),
                new SttSegment(3, 8_000, 10_000, "잠깐 쉬었다 갈게요", "ko", "S2",
                        List.of(new Word(8_200, 9_800, "잠깐 쉬었다 갈게요")),
                        null),
                new SttSegment(4, 11_000, 13_000, "다음 질문입니다", "ko", "S1",
                        List.of(new Word(11_100, 12_900, "다음 질문입니다")),
                        null));
        List<Row> rows = List.of(
                new Row("r1", RowKind.QUESTION_JA, null, null, null, "질문입니다", List.of(1), List.of()),
                new Row("r2", RowKind.LINE, 4_150L, "S1", "안녕하세요. 반갑습니다.", "こんにちは。", List.of(2), List.of()),
                new Row("r4", RowKind.LINE, 11_100L, "S2", "다음 질문입니다", null, List.of(4),
                        List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE)));
        return new Project(
                Project.CURRENT_VERSION,
                new Project.Source("sample.mp4", 20_000),
                new Project.Meta("테스트", "", List.of()),
                VideoType.INTERVIEW_JA,
                speakers,
                segments,
                rows,
                List.of(3),
                "valorant",
                Map.of("stt", new Project.Stage("whisper", true)));
    }

    @Test
    void restoresIgnoredSegmentInTimelineOrderAndRemovesFromIgnoredList() {
        Project base = sampleProject();

        List<HiddenItem> hidden = ReviewEdits.hiddenItems(base, null);
        assertEquals(1, hidden.size());
        assertEquals(3, hidden.get(0).segId());
        assertFalse(hidden.get(0).isUnit());

        Project restored = ReviewEdits.restoreIgnoredSegment(base, 3);

        assertEquals(List.of(), restored.ignoredSegIds());
        assertEquals(4, restored.rows().size());
        Row added = restored.rows().get(2);
        assertEquals(RowKind.LINE, added.kind());
        assertEquals(8_200L, added.startMs());
        assertEquals("S2", added.speakerId());
        assertEquals("잠깐 쉬었다 갈게요", added.ko());
        assertEquals(List.of(3), added.segIds());
        assertEquals(List.of(Flag.SPEAKER_UNSURE), added.flags());
    }

    @Test
    void restoresNonKoreanIgnoredSegmentWithKoCandidateAndTextUnsure() {
        Project base = sampleProject();
        Project withIgnoredJa = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(base.rows().get(1)), List.of(1, 3), base.glossary(), base.stages());

        Project restored = ReviewEdits.restoreIgnoredSegment(withIgnoredJa, 1);

        assertEquals(List.of(3), restored.ignoredSegIds());
        Row added = restored.rows().get(0);
        assertEquals(1_200L, added.startMs());
        assertEquals("첫 답변입니다", added.ko());
        assertEquals("질문입니다", added.ja());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), added.flags());
    }

    @Test
    void surfacesAndRestoresPartiallyIgnoredUnitsFromRowsJson() {
        Project base = sampleProject();
        Unit kept = new Unit(1, 2, 4_000, 5_200, "ko", "S1", "안녕하세요.",
                List.of(new Word(4_150, 5_100, "안녕하세요.")), null);
        Unit ignoredClause = new Unit(2, 2, 5_300, 7_000, "ko", "S2", "반갑습니다.",
                List.of(new Word(5_400, 6_800, "반갑습니다.")), null);
        RowsResult rowsResult = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.INTERVIEW_JA,
                Map.of("S1", SpeakerRole.INTERVIEWEE, "S2", SpeakerRole.INTERPRETER),
                List.of(kept, ignoredClause),
                List.of(new UnitRow("r2", RowKind.LINE, List.of(1), List.of())),
                List.of(2));

        List<HiddenItem> hidden = ReviewEdits.hiddenItems(base, rowsResult);
        assertEquals(2, hidden.size());
        assertTrue(hidden.get(0).isUnit());
        assertEquals(2, hidden.get(0).unitId());
        assertEquals(5_400L, hidden.get(0).displayStartMs());
        assertEquals("반갑습니다.", hidden.get(0).text());

        // 일부 절만 무시된 구간의 표시 행(r2)은 숨기면 복원 시 무시 절과 중복되므로 숨기기를 막는다.
        assertFalse(ReviewEdits.canHideRow(base, 1, rowsResult));

        Project restored = ReviewEdits.restoreHiddenItem(base, hidden.get(0), rowsResult);
        assertEquals(4, restored.rows().size());
        Row added = restored.rows().get(2);
        assertEquals("ru2", added.id());
        assertEquals(5_400L, added.startMs());
        assertEquals("반갑습니다.", added.ko());
        assertEquals(List.of(2), added.segIds());
        assertEquals(List.of(Flag.SPEAKER_UNSURE), added.flags());

        // 복구한 단위는 숨긴 목록에서 사라지고, 다시 숨기면 되돌아온다.
        assertEquals(1, ReviewEdits.hiddenItems(restored, rowsResult).size());
        assertTrue(ReviewEdits.canHideRow(restored, 2, rowsResult));
        Project hiddenAgain = ReviewEdits.hideRow(restored, 2, rowsResult);
        assertEquals(3, hiddenAgain.rows().size());
        assertEquals(2, ReviewEdits.hiddenItems(hiddenAgain, rowsResult).size());

        // 복원한 ru2 행을 위 행(r2)과 병합해도 병합 ID(r2+ru2)가 단위를 추적해 숨긴 목록에 중복 노출되지 않는다.
        Project mergedWithRestored = RowSplitMerge.mergeRows(restored, 1);
        assertEquals("r2+ru2", mergedWithRestored.rows().get(1).id());
        assertEquals(1, ReviewEdits.hiddenItems(mergedWithRestored, rowsResult).size());

        // 반대로 복원한 ru2가 앞 행이고 뒤 행과 병합돼도 ID가 ru2+m으로 바뀌어 단일 복구 행으로 오인되지 않는다.
        Project ruFirst = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(restored.rows().get(2), base.rows().get(1), base.rows().get(2)),
                base.ignoredSegIds(), base.glossary(), base.stages());
        Project mergedRuFirst = RowSplitMerge.mergeRows(ruFirst, 0);
        assertEquals("ru2+m", mergedRuFirst.rows().get(0).id());
        assertEquals(1, ReviewEdits.hiddenItems(mergedRuFirst, rowsResult).size());
        assertTrue(ReviewEdits.willLoseEditsOnHide(mergedRuFirst, 0, rowsResult));

        // 복원한 ru2 행을 둘로 분리하면 ru2_1·ru2_2가 되어 단독 복구 행으로 취급되지 않고 숨기기를 막는다.
        Project splitRestored = RowSplitMerge.splitRow(restored, 2, 0, "반갑", "습니다.", null, null, rowsResult);
        assertEquals("ru2_1", splitRestored.rows().get(2).id());
        assertEquals("ru2_2", splitRestored.rows().get(3).id());
        assertFalse(ReviewEdits.canHideRow(splitRestored, 2, rowsResult));
    }

    @Test
    void insertsRestoredUnitBeforeQuestionJaUsingQuestionUnitTimestamp() {
        SttSegment seg = new SttSegment(1, 1_000, 4_500, "앞 잡담 質問です", "ja", "S1",
                List.of(new Word(1_000, 1_900, "앞 잡담"), new Word(2_500, 4_000, "質問です")), null);
        Unit uBefore = new Unit(1, 1, 1_000, 2_000, "ko", "S2", "앞 잡담",
                List.of(new Word(1_000, 1_900, "앞 잡담")), null);
        Unit uQuestion = new Unit(2, 1, 2_500, 4_000, "ja", "S1", "質問です",
                List.of(new Word(2_500, 4_000, "質問です")), null);
        RowsResult rowsResult = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.INTERVIEW_JA,
                Map.of("S1", SpeakerRole.INTERVIEWER_JA, "S2", SpeakerRole.STAFF),
                List.of(uBefore, uQuestion),
                List.of(new UnitRow("q1", RowKind.QUESTION_JA, List.of(2), List.of())),
                List.of(1));
        Project project = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 5_000),
                new Project.Meta("t", "", List.of()),
                VideoType.INTERVIEW_JA,
                List.of(new Speaker("S1", "인터뷰어", true), new Speaker("S2", "관계자", true)),
                List.of(seg),
                List.of(new Row("q1", RowKind.QUESTION_JA, null, null, null, "質問です", List.of(1), List.of())),
                List.of(), "valorant",
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));

        Project restored = ReviewEdits.restoreIgnoredUnit(project, 1, rowsResult);
        assertEquals(2, restored.rows().size());
        assertEquals("ru1", restored.rows().get(0).id());
        assertEquals("q1", restored.rows().get(1).id());

        // 되살린 뒤쪽 절을 QUESTION_JA로 바꾼 뒤 앞쪽 절을 되살려도 ru<N> 절 시각으로 올바른 위치에 정렬된다.
        RowsResult twoIgnored = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.INTERVIEW_JA,
                Map.of("S1", SpeakerRole.INTERVIEWER_JA, "S2", SpeakerRole.STAFF),
                List.of(uBefore, uQuestion),
                List.of(),
                List.of(1, 2));
        Project emptyRowsProject = new Project(
                project.version(), project.source(), project.meta(), project.videoType(), project.speakers(),
                project.sttSegments(), List.of(), List.of(), project.glossary(), project.stages());
        Project withLaterRestored = ReviewEdits.restoreIgnoredUnit(emptyRowsProject, 2, twoIgnored);
        Project laterAsQja = ReviewEdits.setRowKind(withLaterRestored, 0, RowKind.QUESTION_JA, twoIgnored, true);
        Project withEarlierRestored = ReviewEdits.restoreIgnoredUnit(laterAsQja, 1, twoIgnored);
        assertEquals("ru1", withEarlierRestored.rows().get(0).id());
        assertEquals("ru2", withEarlierRestored.rows().get(1).id());
    }

    @Test
    void doesNotResurfaceIndividualUnitsAfterWholeIgnoredSegmentIsRestored() {
        Project base = sampleProject();
        // 구간 3의 모든 단위(10, 11)가 무시된 경우: project.ignoredSegIds에만 3이 있고 전체 복원 뒤 절이 다시 뜨면 안 된다.
        Unit u1 = new Unit(1, 2, 4_000, 7_000, "ko", "S1", "안녕하세요. 반갑습니다.",
                List.of(new Word(4_150, 5_100, "안녕하세요."), new Word(5_400, 6_800, "반갑습니다.")), null);
        Unit u10 = new Unit(10, 3, 8_000, 9_000, "ko", "S2", "잠깐",
                List.of(new Word(8_200, 8_900, "잠깐")), null);
        Unit u11 = new Unit(11, 3, 9_000, 10_000, "ko", "S2", "쉬었다 갈게요",
                List.of(new Word(9_100, 9_800, "쉬었다 갈게요")), null);
        RowsResult rowsResult = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.INTERVIEW_JA,
                Map.of("S1", SpeakerRole.INTERVIEWEE, "S2", SpeakerRole.STAFF),
                List.of(u1, u10, u11),
                List.of(new UnitRow("r2", RowKind.LINE, List.of(1), List.of())),
                List.of(10, 11));

        assertEquals(1, ReviewEdits.hiddenItems(base, rowsResult).size());
        Project restoredWhole = ReviewEdits.restoreIgnoredSegment(base, 3);
        assertEquals(List.of(), ReviewEdits.hiddenItems(restoredWhole, rowsResult));
    }

    @Test
    void hideRowProtectsEditedRowsAndBlocksSharedOrEmptySegments() {
        Project base = sampleProject();

        // 번역(ja)이 있는 행 r2는 편집 손실 대상이라 기본 hideRow가 거부하고, 명시 확인(allowDiscardEdits=true) 때만 숨긴다.
        assertTrue(ReviewEdits.canHideRow(base, 1));
        assertTrue(ReviewEdits.willLoseEditsOnHide(base, 1, null));
        assertThrows(IllegalStateException.class, () -> ReviewEdits.hideRow(base, 1));
        Project hiddenConfirmed = ReviewEdits.hideRow(base, 1, null, true);
        assertEquals(2, hiddenConfirmed.rows().size());
        assertEquals(List.of(2, 3), hiddenConfirmed.ignoredSegIds());

        // STT 원문 그대로인 미편집 행은 확인 없이 바로 숨길 수 있지만, 플래그만 바꿔도 손실 확인이 필요하다.
        Project uneditedRowProject = ReviewEdits.restoreIgnoredSegment(base, 3);
        assertFalse(ReviewEdits.willLoseEditsOnHide(uneditedRowProject, 2, null));
        Project flagEdited = ReviewEdits.toggleFlag(uneditedRowProject, 2, Flag.TEXT_UNSURE);
        assertTrue(ReviewEdits.willLoseEditsOnHide(flagEdited, 2, null));
        assertThrows(IllegalStateException.class, () -> ReviewEdits.hideRow(flagEdited, 2));
        Project hiddenLossless = ReviewEdits.hideRow(uneditedRowProject, 2);
        assertEquals(List.of(3), hiddenLossless.ignoredSegIds());

        // 두 행이 같은 segId(1)를 공유하면 숨긴 행이 복구 불가하므로 숨기기를 막는다(D-033).
        Project shared = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(
                        base.rows().get(0),
                        new Row("r1_ko", RowKind.LINE, 1_200L, "S1", "첫 답변입니다", null, List.of(1), List.of())),
                List.of(3), base.glossary(), base.stages());
        assertFalse(ReviewEdits.canHideRow(shared, 0));
        assertFalse(ReviewEdits.canHideRow(shared, 1));
        assertThrows(IllegalArgumentException.class, () -> ReviewEdits.hideRow(shared, 0));

        // 연결된 segIds가 빈 행도 복구 불가하므로 막는다.
        Project emptySegs = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(new Row("r0", RowKind.QUESTION_JA, null, null, null, "질문", List.of(), List.of())),
                List.of(), base.glossary(), base.stages());
        assertFalse(ReviewEdits.canHideRow(emptySegs, 0));
        assertThrows(IllegalArgumentException.class, () -> ReviewEdits.hideRow(emptySegs, 0));
    }

    @Test
    void updatesSpeakerNameAndConfirmationPropagatesToRows() {
        Project base = sampleProject();

        Project confirmed = ReviewEdits.updateSpeaker(base, "S2", "선수B", true);
        assertEquals("선수B", confirmed.speakers().get(1).name());
        assertTrue(confirmed.speakers().get(1).confirmed());
        assertEquals(List.of(Flag.TEXT_UNSURE), confirmed.rows().get(2).flags());

        Project unconfirmed = ReviewEdits.updateSpeaker(confirmed, "S2", "화자 미확인 1", false);
        assertFalse(unconfirmed.speakers().get(1).confirmed());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), unconfirmed.rows().get(2).flags());
    }

    @Test
    void addsNewSpeakerWithManualPrefixAvoidingDiarizerCollision() {
        Project base = sampleProject();
        Project added = ReviewEdits.addSpeaker(base, "인터뷰어", true);
        assertEquals(3, added.speakers().size());
        assertEquals("M1", added.speakers().get(2).id());

        Project reassigned = ReviewEdits.setRowSpeaker(added, 2, "M1");
        assertEquals("M1", reassigned.rows().get(2).speakerId());
        assertEquals(List.of(Flag.TEXT_UNSURE), reassigned.rows().get(2).flags());

        Project unassigned = ReviewEdits.setRowSpeaker(reassigned, 2, null);
        assertNull(unassigned.rows().get(2).speakerId());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), unassigned.rows().get(2).flags());
    }

    @Test
    void changesRowKindRespectingQuestionJaRulesWithoutCopyingKoreanStt() {
        Project base = sampleProject();

        // LINE → QUESTION_KO: 시간·화자·텍스트 유지
        Project qko = ReviewEdits.setRowKind(base, 1, RowKind.QUESTION_KO);
        assertEquals(RowKind.QUESTION_KO, qko.rows().get(1).kind());
        assertEquals(4_150L, qko.rows().get(1).startMs());
        assertEquals("S1", qko.rows().get(1).speakerId());

        // 한국어·화자·시각이 있는 행을 QUESTION_JA로 바꿀 때는 확인(allowDiscardFields=true)이 필요하다.
        assertTrue(ReviewEdits.willLoseFieldsOnKindChange(base, 2, RowKind.QUESTION_JA));
        assertThrows(IllegalStateException.class, () -> ReviewEdits.setRowKind(base, 2, RowKind.QUESTION_JA));

        // ja가 비어 있는 한국어 행(segId=4, lang=ko) → QUESTION_JA: 한국어 STT를 ja에 복사하지 않고 빈 칸 + TEXT_UNSURE
        Project qjaFromKo = ReviewEdits.setRowKind(base, 2, RowKind.QUESTION_JA, null, true);
        Row changed = qjaFromKo.rows().get(2);
        assertEquals(RowKind.QUESTION_JA, changed.kind());
        assertNull(changed.startMs());
        assertNull(changed.speakerId());
        assertNull(changed.ko());
        assertEquals("", changed.ja());
        assertEquals(List.of(Flag.TEXT_UNSURE), changed.flags());

        // 일본어 원문 구간(segId=1, lang=ja)이 연결된 행 → QUESTION_JA: 일본어 원문만 자동 채움
        Project lineWithJaSeg = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(new Row("r1_ko", RowKind.LINE, 1_200L, "S1", "첫 답변입니다", null, List.of(1), List.of())),
                List.of(), base.glossary(), base.stages());
        Row qjaFromJa = ReviewEdits.setRowKind(lineWithJaSeg, 0, RowKind.QUESTION_JA, null, true).rows().get(0);
        assertEquals("질문입니다", qjaFromJa.ja());
        assertEquals(List.of(), qjaFromJa.flags());

        // QUESTION_JA → LINE: 연결된 STT 구간에서 시간·화자·한국어 후보 복구 + 비한국어 후보라 TEXT_UNSURE 포함
        Project backToLine = ReviewEdits.setRowKind(base, 0, RowKind.LINE);
        Row restored = backToLine.rows().get(0);
        assertEquals(RowKind.LINE, restored.kind());
        assertEquals(1_200L, restored.startMs());
        assertEquals("S2", restored.speakerId());
        assertEquals("첫 답변입니다", restored.ko());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), restored.flags());
    }

    @Test
    void setRowKindUsesOnlyRowUnitsFromRowsJsonAndFlagsEmptyKo() {
        // 구간 1에 일본어 질문 절(unit 1, ko 후보 없음, 확정 화자 S1)과 한국어 답변 절(unit 2)이 함께 있는 경우
        SttSegment mixedSeg = new SttSegment(1, 1_000, 5_000, "質問です 답변입니다", "ja", "S1",
                List.of(new Word(1_100, 2_500, "質問です"), new Word(3_000, 4_800, "답변입니다")),
                new KoCandidate("전체 후보", List.of(new Word(1_200, 4_800, "전체 후보"))));
        Unit uQuestion = new Unit(1, 1, 1_000, 2_600, "ja", "S1", "質問です",
                List.of(new Word(1_100, 2_500, "質問です")), null);
        Unit uAnswer = new Unit(2, 1, 2_900, 5_000, "ko", "S2", "답변입니다",
                List.of(new Word(3_000, 4_800, "답변입니다")), null);
        RowsResult rowsResult = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.INTERVIEW_JA,
                Map.of("S1", SpeakerRole.INTERVIEWER_JA, "S2", SpeakerRole.INTERVIEWEE),
                List.of(uQuestion, uAnswer),
                List.of(
                        new UnitRow("q1", RowKind.QUESTION_JA, List.of(1), List.of()),
                        new UnitRow("a1", RowKind.LINE, List.of(2), List.of())),
                List.of());
        Project project = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 6_000),
                new Project.Meta("t", "", List.of()),
                VideoType.INTERVIEW_JA,
                List.of(new Speaker("S1", "인터뷰어", true), new Speaker("S2", "선수A", true)),
                List.of(mixedSeg),
                List.of(
                        new Row("q1", RowKind.QUESTION_JA, null, null, null, "質問です", List.of(1), List.of()),
                        new Row("a1", RowKind.LINE, 3_000L, "S2", "답변입니다", null, List.of(1), List.of())),
                List.of(), "valorant", Map.of());

        // q1(unit 1만 속함, ko 후보 없음)을 LINE으로 바꾸면 부모 구간 전체 후보("전체 후보")를 당기지 않고 빈 칸 + TEXT_UNSURE를 단다.
        Row q1AsLine = ReviewEdits.setRowKind(project, 0, RowKind.LINE, rowsResult).rows().get(0);
        assertEquals(RowKind.LINE, q1AsLine.kind());
        assertEquals(1_100L, q1AsLine.startMs());
        assertEquals("S1", q1AsLine.speakerId());
        assertEquals("", q1AsLine.ko());
        assertEquals(List.of(Flag.TEXT_UNSURE), q1AsLine.flags());

        // a1(unit 2만 속함, lang=ko)을 QUESTION_JA로 바꾸면 unit 1의 일본어 질문("質問です")을 복사하지 않는다.
        Row a1AsQuestionJa = ReviewEdits.setRowKind(project, 1, RowKind.QUESTION_JA, rowsResult, true).rows().get(1);
        assertEquals(RowKind.QUESTION_JA, a1AsQuestionJa.kind());
        assertEquals("", a1AsQuestionJa.ja());
        assertEquals(List.of(Flag.TEXT_UNSURE), a1AsQuestionJa.flags());

        // q1 일본어 오타를 교정한 뒤 LINE으로 바꿔도 원래 UnitRow(q1) 연결이 유지돼 시각·화자를 그대로 복원한다.
        Project editedJaQuestion = ReviewEdits.setRowJa(project, 0, "質問ですよ");
        Row editedQ1AsLine = ReviewEdits.setRowKind(editedJaQuestion, 0, RowKind.LINE, rowsResult).rows().get(0);
        assertEquals(1_100L, editedQ1AsLine.startMs());
        assertEquals("S1", editedQ1AsLine.speakerId());
        assertEquals(List.of(Flag.TEXT_UNSURE), editedQ1AsLine.flags());

        // 분리된 QUESTION_JA 앞 행(q1_1)과 뒤 행(q1_2) 모두 파생 ID라 원래 절 전체를 채우지 않고 startMs=null로 둔다.
        Project splitQuestion = RowSplitMerge.splitRow(project, 0, 0, null, null, "質問", "です", rowsResult);
        assertEquals("q1_1", splitQuestion.rows().get(0).id());
        assertEquals("q1_2", splitQuestion.rows().get(1).id());
        Row splitFirstConverted = ReviewEdits.setRowKind(splitQuestion, 0, RowKind.LINE, rowsResult).rows().get(0);
        assertNull(splitFirstConverted.startMs());
        assertNull(splitFirstConverted.speakerId());
        assertEquals("", splitFirstConverted.ko());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), splitFirstConverted.flags());

        Row unmatchedConverted = ReviewEdits.setRowKind(splitQuestion, 1, RowKind.LINE, rowsResult).rows().get(1);
        assertNull(unmatchedConverted.startMs());
        assertNull(unmatchedConverted.speakerId());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), unmatchedConverted.flags());

        // 구조화 프로젝트에서 rows.json이 없어도(백업 열기 등) 부모 STT 구간 전체("전체 후보")로 채우지 않는다.
        Project structuredWithoutRowsJson = new Project(
                project.version(), project.source(), project.meta(), project.videoType(), project.speakers(),
                project.sttSegments(), project.rows(), project.ignoredSegIds(), project.glossary(),
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));
        Row noRowsJsonConverted = ReviewEdits.setRowKind(structuredWithoutRowsJson, 0, RowKind.LINE, null).rows().get(0);
        assertNull(noRowsJsonConverted.startMs());
        assertNull(noRowsJsonConverted.speakerId());
        assertEquals("", noRowsJsonConverted.ko());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), noRowsJsonConverted.flags());
    }

    @Test
    void splitsMergedRowFindingActualFirstWordWhenSecondSegmentStartsMidClause() {
        SttSegment seg1 = new SttSegment(1, 1_000, 3_000, "앞 답변", "ko", "S1",
                List.of(new Word(1_000, 2_000, "앞"), new Word(2_000, 3_000, "답변")), null);
        // 구간 2의 앞 절(5_000ms)은 무시되고 뒤 절(7_200ms)이 같은 단어("네")로 시작하는 경우
        SttSegment seg2 = new SttSegment(2, 5_000, 9_500, "네 네 알겠습니다", "ko", "S1",
                List.of(new Word(5_000, 5_500, "네"), new Word(7_200, 7_600, "네"), new Word(7_700, 9_400, "알겠습니다")),
                null);
        Unit u1 = new Unit(1, 1, 1_000, 3_000, "ko", "S1", "앞 답변", seg1.words(), null);
        Unit u2Ignored = new Unit(2, 2, 5_000, 5_600, "ko", "S2", "네", List.of(new Word(5_000, 5_500, "네")), null);
        Unit u3Kept = new Unit(3, 2, 7_200, 9_500, "ko", "S1", "네 알겠습니다",
                List.of(new Word(7_200, 7_600, "네"), new Word(7_700, 9_400, "알겠습니다")), null);
        RowsResult rowsResult = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.INTERVIEW_JA,
                Map.of("S1", SpeakerRole.INTERVIEWEE, "S2", SpeakerRole.STAFF),
                List.of(u1, u2Ignored, u3Kept),
                List.of(
                        new UnitRow("r1", RowKind.LINE, List.of(1), List.of()),
                        new UnitRow("r2", RowKind.LINE, List.of(3), List.of())),
                List.of(2));
        Row merged = new Row("r1", RowKind.LINE, 1_000L, "S1", "앞 답변 네 알겠습니다", null, List.of(1, 2), List.of());
        Project project = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 10_000),
                new Project.Meta("t", "", List.of()),
                VideoType.INTERVIEW_JA,
                List.of(new Speaker("S1", "선수A", true), new Speaker("S2", "관계자", true)),
                List.of(seg1, seg2),
                List.of(merged),
                List.of(), "valorant",
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));

        Project split = RowSplitMerge.splitRow(project, 0, 1, "앞 답변", "네", null, null, rowsResult);
        assertEquals(1_000L, split.rows().get(0).startMs());
        // 무시된 앞 절(5_000ms "네")이 아니라 포함된 뒤 절(7_200ms "네") 시각을 골라야 한다.
        assertEquals(7_200L, split.rows().get(1).startMs());

        // 구간 경계 분리 초안도 부모 전체 대신 rows.json의 비무시 절을 segId별로 나눠야 한다.
        SplitPlan plan = RowSplitMerge.splitPlanAtSegment(project, 0, 1, rowsResult);
        assertFalse(plan.textPreservedFromRow());
        assertEquals("앞 답변", plan.firstKo());
        assertEquals("네 알겠습니다", plan.secondKo());
        assertEquals(7_200L, plan.secondStartMs());
    }

    @Test
    void splitsSingleSegmentSkippingHiddenMiddleClauseWordTimestamp() {
        SttSegment seg = new SttSegment(1, 1_000, 4_000, "앞말 숨김말 뒷말", "ko", "S1",
                List.of(
                        new Word(1_000, 1_800, "앞말"),
                        new Word(2_400, 2_700, "숨김말"),
                        new Word(2_800, 3_900, "뒷말")),
                null);
        Unit u1 = new Unit(1, 1, 1_000, 1_900, "ko", "S1", "앞말", List.of(new Word(1_000, 1_800, "앞말")), null);
        Unit u2Ignored = new Unit(2, 1, 2_400, 2_700, "ko", "S2", "숨김말", List.of(new Word(2_400, 2_700, "숨김말")), null);
        Unit u3 = new Unit(3, 1, 2_800, 4_000, "ko", "S1", "뒷말", List.of(new Word(2_800, 3_900, "뒷말")), null);
        RowsResult rowsResult = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.FREE,
                Map.of("S1", SpeakerRole.INTERVIEWEE, "S2", SpeakerRole.STAFF),
                List.of(u1, u2Ignored, u3),
                List.of(new UnitRow("r1", RowKind.LINE, List.of(1, 3), List.of())),
                List.of(2));
        Project project = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 5_000),
                new Project.Meta("t", "", List.of()),
                VideoType.FREE,
                List.of(new Speaker("S1", "선수A", true)),
                List.of(seg),
                List.of(new Row("r1", RowKind.LINE, 1_000L, "S1", "앞말 뒷말", null, List.of(1), List.of())),
                List.of(), "valorant",
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));

        Project split = RowSplitMerge.splitRow(project, 0, 0, "앞말", "뒷말", null, null, rowsResult);
        assertEquals(1_000L, split.rows().get(0).startMs());
        // 숨긴 중간 절(2_400ms)을 건너뛰고 실제 뒤 발언(2_800ms)을 골라야 한다.
        assertEquals(2_800L, split.rows().get(1).startMs());
    }

    @Test
    void singleWordRowSplitDoesNotBorrowNextRowWordTimestampAndRespectsSurrogatePairs() {
        SttSegment seg = new SttSegment(1, 1_000, 3_000, "안녕 하세요", "ko", "S1",
                List.of(new Word(1_000, 1_500, "안녕"), new Word(2_000, 2_800, "하세요")), null);
        Unit u1 = new Unit(1, 1, 1_000, 1_500, "ko", "S1", "안녕", List.of(new Word(1_000, 1_500, "안녕")), null);
        Unit u2 = new Unit(2, 1, 2_000, 2_800, "ko", "S1", "하세요", List.of(new Word(2_000, 2_800, "하세요")), null);
        RowsResult rowsResult = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.FREE,
                Map.of("S1", SpeakerRole.INTERVIEWEE),
                List.of(u1, u2),
                List.of(
                        new UnitRow("r1", RowKind.LINE, List.of(1), List.of()),
                        new UnitRow("r2", RowKind.LINE, List.of(2), List.of())),
                List.of());
        Project project = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 4_000),
                new Project.Meta("t", "", List.of()),
                VideoType.FREE,
                List.of(new Speaker("S1", "선수A", true)),
                List.of(seg),
                List.of(
                        new Row("r1", RowKind.LINE, 1_000L, "S1", "안녕", null, List.of(1), List.of()),
                        new Row("r2", RowKind.LINE, 2_000L, "S1", "하세요", null, List.of(1), List.of()),
                        new Row("q_sur", RowKind.QUESTION_JA, null, null, null, "\uD842\uDFB7野家", List.of(), List.of()),
                        new Row("q_one", RowKind.QUESTION_JA, null, null, null, "\uD842\uDFB7", List.of(), List.of())),
                List.of(), "valorant",
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));

        // 1단어 행 r1을 나눠도 다른 행 r2의 2_000ms를 빌려 오지 않고 r1의 1_000ms를 유지한다.
        Project splitOneWord = RowSplitMerge.splitRow(project, 0, 0, "안", "녕", null, null, rowsResult);
        assertEquals(1_000L, splitOneWord.rows().get(1).startMs());

        // UTF-16 서로게이트 쌍(𠮷) 중간을 자르지 않는다.
        SplitPlan surPlan = RowSplitMerge.defaultSplitPlan(project, 2, rowsResult);
        assertFalse(Character.isHighSurrogate(surPlan.firstJa().charAt(surPlan.firstJa().length() - 1)));
        assertFalse(Character.isLowSurrogate(surPlan.secondJa().charAt(0)));
        assertEquals("\uD842\uDFB7野家", surPlan.firstJa() + surPlan.secondJa());

        SplitPlan oneCharPlan = RowSplitMerge.defaultSplitPlan(project, 3, rowsResult);
        assertEquals("\uD842\uDFB7", oneCharPlan.firstJa());
        assertEquals("", oneCharPlan.secondJa());
    }

    @Test
    void validatesRowsJsonBindingForBackupMismatchAndCorruption() throws IOException {
        Unit u1 = new Unit(1, 1, 1_000, 3_000, "ko", "S1", "안녕", List.of(new Word(1_000, 2_500, "안녕")), null);
        RowsResult validRows = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.FREE,
                Map.of("S1", SpeakerRole.INTERVIEWEE),
                List.of(u1),
                List.of(new UnitRow("r1", RowKind.LINE, List.of(1), List.of())),
                List.of());
        Project project = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 5_000),
                new Project.Meta("t", "", List.of()),
                VideoType.FREE,
                List.of(new Speaker("S1", "선수A", true)),
                List.of(new SttSegment(1, 1_000, 3_000, "안녕", "ko", "S1")),
                List.of(new Row("r1", RowKind.LINE, 1_000L, "S1", "안녕", null, List.of(1), List.of())),
                List.of(), "valorant",
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));

        Path projectFile = tmp.resolve(ProjectFiles.PROJECT);
        Path backupFile = tmp.resolve("project-backup.json");
        Path rowsFile = tmp.resolve(ProjectFiles.ROWS);
        StageStore.saveRows(validRows, rowsFile);

        // 같은 폴더의 백업 json에는 현재 rows.json을 연결하지 않는다.
        RowsLoadResult backupLoad = ReviewEdits.loadRowsResult(backupFile, project);
        assertNull(backupLoad.rows());
        assertFalse(backupLoad.hasWarning());

        // 일치하는 project.json은 정상 연결된다.
        RowsLoadResult validLoad = ReviewEdits.loadRowsResult(projectFile, project);
        assertNotNull(validLoad.rows());
        assertFalse(validLoad.hasWarning());

        // 다른 엔진의 project.json이면 연결을 비활성화하고 경고한다.
        Project otherEngine = new Project(
                project.version(), project.source(), project.meta(), project.videoType(), project.speakers(),
                project.sttSegments(), project.rows(), project.ignoredSegIds(), project.glossary(),
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-26b-a4b", true)));
        RowsLoadResult mismatchLoad = ReviewEdits.loadRowsResult(projectFile, otherEngine);
        assertNull(mismatchLoad.rows());
        assertTrue(mismatchLoad.hasWarning());

        // rows.json이 손상되면 오류를 삼키지 않고 경고 문구를 돌려준다.
        Files.writeString(rowsFile, "{corrupt", StandardCharsets.UTF_8);
        RowsLoadResult corruptLoad = ReviewEdits.loadRowsResult(projectFile, project);
        assertNull(corruptLoad.rows());
        assertTrue(corruptLoad.hasWarning());
    }

    @Test
    void restoringIgnoredSegmentAfterMergeOrHideDoesNotCollideWithRowsJsonUnitRowIds() throws IOException {
        List<SttSegment> segs = List.of(
                new SttSegment(1, 1_000, 2_000, "무시된 구간", "ko", "S1",
                        List.of(new Word(1_000, 1_900, "무시된 구간")), null),
                new SttSegment(2, 3_000, 4_000, "둘째 구간", "ko", "S1",
                        List.of(new Word(3_000, 3_900, "둘째 구간")), null),
                new SttSegment(3, 5_000, 6_000, "셋째 구간", "ko", "S1",
                        List.of(new Word(5_000, 5_900, "셋째 구간")), null),
                new SttSegment(4, 7_000, 8_000, "넷째 구간", "ko", "S1",
                        List.of(new Word(7_000, 7_900, "넷째 구간")), null));
        List<Unit> units = List.of(
                new Unit(1, 1, 1_000, 2_000, "ko", "S1", "무시된 구간", segs.get(0).words(), null),
                new Unit(2, 2, 3_000, 4_000, "ko", "S1", "둘째 구간", segs.get(1).words(), null),
                new Unit(3, 3, 5_000, 6_000, "ko", "S1", "셋째 구간", segs.get(2).words(), null),
                new Unit(4, 4, 7_000, 8_000, "ko", "S1", "넷째 구간", segs.get(3).words(), null));
        RowsResult rowsResult = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.FREE,
                Map.of("S1", SpeakerRole.INTERVIEWEE),
                units,
                List.of(
                        new UnitRow("r1", RowKind.LINE, List.of(2), List.of()),
                        new UnitRow("r2", RowKind.LINE, List.of(3), List.of()),
                        new UnitRow("r3", RowKind.LINE, List.of(3, 4), List.of())),
                List.of(1));

        // 시나리오 A: r1([2]) + r2([3]) 병합 → r1+m 상태에서 숨긴 구간 1을 되살려도 r1과 충돌하지 않는다.
        Project scenarioA = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 9_000),
                new Project.Meta("t", "", List.of()),
                VideoType.FREE,
                List.of(new Speaker("S1", "선수A", true)),
                segs,
                List.of(
                        new Row("r1", RowKind.LINE, 3_000L, "S1", "둘째 구간", null, List.of(2), List.of()),
                        new Row("r2", RowKind.LINE, 5_000L, "S1", "셋째 구간", null, List.of(3), List.of())),
                List.of(1), "valorant",
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));
        Project mergedA = RowSplitMerge.mergeRows(scenarioA, 0);
        Project restoredA = ReviewEdits.restoreIgnoredSegment(mergedA, 1, rowsResult);
        assertEquals("rs1", restoredA.rows().get(0).id());
        assertTrue(ReviewEdits.isConsistentWithProject(restoredA, "llama-server/gemma-4-e4b", rowsResult));

        // 시나리오 B: 복수 구간 행 r3([3, 4])을 숨긴 뒤 앞 구간 3만 되살려도 UnitRow r3([3, 4])와 충돌하지 않는다.
        RowsResult rowsResultB = new RowsResult(
                StageStore.CURRENT_VERSION,
                "llama-server/gemma-4-e4b",
                VideoType.FREE,
                Map.of("S1", SpeakerRole.INTERVIEWEE),
                units,
                List.of(
                        new UnitRow("r1", RowKind.LINE, List.of(2), List.of()),
                        new UnitRow("r3", RowKind.LINE, List.of(3, 4), List.of())),
                List.of(1));
        Project scenarioB = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 9_000),
                new Project.Meta("t", "", List.of()),
                VideoType.FREE,
                List.of(new Speaker("S1", "선수A", true)),
                segs,
                List.of(
                        new Row("r1", RowKind.LINE, 3_000L, "S1", "둘째 구간", null, List.of(2), List.of()),
                        new Row("r3", RowKind.LINE, 5_000L, "S1", "셋째 구간 넷째 구간", null, List.of(3, 4), List.of())),
                List.of(1), "valorant",
                Map.of(Pipeline.ROWS, new Project.Stage("llama-server/gemma-4-e4b", true)));
        Project hiddenB = ReviewEdits.hideRow(scenarioB, 1, rowsResultB, true);
        Project restoredB = ReviewEdits.restoreIgnoredSegment(hiddenB, 3, rowsResultB);
        assertEquals("rs3", restoredB.rows().get(1).id());
        assertTrue(ReviewEdits.isConsistentWithProject(restoredB, "llama-server/gemma-4-e4b", rowsResultB));

        // 저장 후 다시 열기와 처리 창 정합성 검사 모두 OK를 유지한다.
        Path projectFile = tmp.resolve(ProjectFiles.PROJECT);
        Path rowsFile = tmp.resolve(ProjectFiles.ROWS);
        StageStore.saveRows(rowsResultB, rowsFile);
        RowsLoadResult reloaded = ReviewEdits.loadRowsResult(projectFile, restoredB);
        assertNotNull(reloaded.rows());
        assertFalse(reloaded.hasWarning());
        assertEquals(PipelineDialog.RowsFileState.OK, PipelineDialog.inspectRowsFile(projectFile, restoredB).state());
    }

    @Test
    void splitPlanCountsCodePointsConsistentlyWhenFirstSegmentHasSurrogatePairs() {
        // 앞 구간에 보조 평면 문자(𠮷, UTF-16 2단위 / 코드포인트 1개)가 있어도 뒤 행 첫 글자가 앞 행으로 밀리지 않아야 한다.
        SttSegment seg1 = new SttSegment(1, 1_000, 2_000, "\uD842\uDFB7野", "ko", "S1",
                List.of(new Word(1_000, 1_900, "\uD842\uDFB7野")), null);
        SttSegment seg2 = new SttSegment(2, 3_000, 4_000, "家です", "ko", "S1",
                List.of(new Word(3_000, 3_900, "家です")), null);
        Project project = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 5_000),
                new Project.Meta("t", "", List.of()),
                VideoType.FREE,
                List.of(new Speaker("S1", "선수A", true)),
                List.of(seg1, seg2),
                List.of(new Row("r1+m", RowKind.LINE, 1_000L, "S1", "\uD842\uDFB7野 家 です", null,
                        List.of(1, 2), List.of())),
                List.of(), "valorant", Map.of());

        SplitPlan plan = RowSplitMerge.splitPlanAtSegment(project, 0, 1, null);
        assertFalse(plan.textPreservedFromRow());
        assertEquals("\uD842\uDFB7野", plan.firstKo());
        assertEquals("家 です", plan.secondKo());
    }

    @Test
    void togglesAndClearsFlagsIndividually() {
        Project base = sampleProject();

        Project clearedOne = ReviewEdits.toggleFlag(base, 2, Flag.TEXT_UNSURE);
        assertEquals(List.of(Flag.SPEAKER_UNSURE), clearedOne.rows().get(2).flags());

        Project readded = ReviewEdits.toggleFlag(clearedOne, 2, Flag.TEXT_UNSURE);
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), readded.rows().get(2).flags());

        Project clearedAll = ReviewEdits.clearAllFlags(readded, 2);
        assertEquals(List.of(), clearedAll.rows().get(2).flags());

        Project qjaFlagAttempt = ReviewEdits.setFlag(base, 0, Flag.SPEAKER_UNSURE, true);
        assertEquals(List.of(), qjaFlagAttempt.rows().get(0).flags());
    }

    @Test
    void splitsSingleSegmentRowFromCurrentRowStartMsWord() {
        SttSegment longSeg = new SttSegment(10, 1_000, 10_000, "하나 둘 셋 넷 다섯 여섯", "ko", "S1",
                List.of(
                        new Word(1_000, 2_000, "하나"),
                        new Word(2_000, 3_000, "둘"),
                        new Word(4_000, 5_000, "셋"),
                        new Word(5_000, 6_000, "넷"),
                        new Word(7_000, 8_000, "다섯"),
                        new Word(8_000, 9_500, "여섯")),
                null);
        // 구간 중간(3번째 단어, 4_000ms)부터 시작하는 행을 둘로 나눌 때 5번째 단어(7_000ms)를 찾아야 한다.
        Row midRow = new Row("r10_b", RowKind.LINE, 4_000L, "S1", "셋 넷 다섯 여섯", null, List.of(10), List.of());
        Project project = new Project(
                Project.CURRENT_VERSION,
                new Project.Source("a.mp4", 10_000),
                new Project.Meta("t", "", List.of()),
                VideoType.FREE,
                List.of(new Speaker("S1", "선수A", true)),
                List.of(longSeg),
                List.of(midRow),
                List.of(),
                "valorant",
                Map.of());

        Project split = RowSplitMerge.splitRow(project, 0, 0, "셋 넷", "다섯 여섯", null, null);
        assertEquals(2, split.rows().size());
        assertEquals(4_000L, split.rows().get(0).startMs());
        assertEquals(7_000L, split.rows().get(1).startMs());
    }

    @Test
    void splitsMultiSegmentRowPreservingEditedOrPartialClauseText() {
        Project base = sampleProject();
        // 원본과 일치하면 구간 경계 텍스트를 그대로 사용한다.
        Row unedited = new Row("r_multi", RowKind.LINE, 4_150L, "S1", "안녕하세요. 반갑습니다. 다음 질문입니다", null,
                List.of(2, 4), List.of());
        Project withUnedited = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(unedited), List.of(1, 3), base.glossary(), base.stages());
        SplitPlan exact = RowSplitMerge.splitPlanAtSegment(withUnedited, 0, 1);
        assertFalse(exact.textPreservedFromRow());
        assertEquals("안녕하세요. 반갑습니다.", exact.firstKo());
        assertEquals("다음 질문입니다", exact.secondKo());
        assertEquals(11_100L, exact.secondStartMs());

        // 띄어쓰기만 교정한 복수 구간 행을 나눌 때는 교정한 띄어쓰기를 보존한다.
        Row spacingEdited = new Row("r_space", RowKind.LINE, 4_150L, "S1", "안녕하세요. 반갑습니다. 다음질문입니다", null,
                List.of(2, 4), List.of());
        Project withSpacing = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(spacingEdited), List.of(1, 3), base.glossary(), base.stages());
        SplitPlan preservedSpacing = RowSplitMerge.splitPlanAtSegment(withSpacing, 0, 1);
        assertFalse(preservedSpacing.textPreservedFromRow());
        assertEquals("안녕하세요. 반갑습니다.", preservedSpacing.firstKo());
        assertEquals("다음질문입니다", preservedSpacing.secondKo());

        // 사용자가 교정했거나 일부 절이 제외된 행은 부모 구간 전체로 덮지 않고 현재 행 텍스트를 보존한다.
        Row edited = new Row("r_edited", RowKind.LINE, 4_150L, "S1", "교정한 앞 문장. 교정한 뒤 문장.", null,
                List.of(2, 4), List.of());
        Project withEdited = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(edited), List.of(1, 3), base.glossary(), base.stages());
        SplitPlan preserved = RowSplitMerge.splitPlanAtSegment(withEdited, 0, 1);
        assertTrue(preserved.textPreservedFromRow());
        assertEquals("교정한 앞 문장.", preserved.firstKo());
        assertEquals("교정한 뒤 문장.", preserved.secondKo());
        assertEquals(11_100L, preserved.secondStartMs());
    }

    @Test
    void mergesAdjacentRowsMaintainingSegIdOrderTimelineTextAndFlags() {
        Project base = sampleProject();

        assertFalse(RowSplitMerge.canMerge(base.rows().get(0), base.rows().get(1)));
        assertThrows(IllegalArgumentException.class, () -> RowSplitMerge.mergeRows(base, 0));

        assertTrue(RowSplitMerge.canMerge(base.rows().get(1), base.rows().get(2)));
        Project merged = RowSplitMerge.mergeRows(base, 1);

        assertEquals(2, merged.rows().size());
        Row combined = merged.rows().get(1);
        assertEquals("r2+m", combined.id());
        assertEquals(RowKind.LINE, combined.kind());
        assertEquals(4_150L, combined.startMs());
        assertEquals("S1", combined.speakerId());
        assertEquals("안녕하세요. 반갑습니다. 다음 질문입니다", combined.ko());
        assertEquals("こんにちは。", combined.ja());
        assertEquals(List.of(2, 4), combined.segIds());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), combined.flags());
    }

    @Test
    void blocksMergeThatWouldReorderTextAroundRestoredSegment() {
        Project base = sampleProject();
        Row around = new Row("r1", RowKind.LINE, 4_150L, "S1", "앞 뒤", null, List.of(2, 4), List.of());
        Project hidden = new Project(base.version(), base.source(), base.meta(), base.videoType(), base.speakers(),
                base.sttSegments(), List.of(around), List.of(1, 3), base.glossary(), base.stages());
        Project restored = ReviewEdits.restoreIgnoredSegment(hidden, 3);
        assertEquals(List.of(List.of(2, 4), List.of(3)), restored.rows().stream().map(Row::segIds).toList());

        assertFalse(RowSplitMerge.canMerge(restored.rows().get(0), restored.rows().get(1)));
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> RowSplitMerge.mergeRows(restored, 0));
        assertEquals(RowSplitMerge.OUT_OF_ORDER_MERGE, e.getMessage());

        // 안내한 순서(되살린 행 숨기기 → 분리 → 되살리기)를 따르면 STT 순서로 병합된다.
        Project split = RowSplitMerge.splitRow(ReviewEdits.hideRow(restored, 1), 0, 1, "앞", "뒤", null, null, null);
        Project ordered = ReviewEdits.restoreIgnoredSegment(split, 3);
        assertEquals(List.of(List.of(2), List.of(3), List.of(4)), ordered.rows().stream().map(Row::segIds).toList());
        assertTrue(RowSplitMerge.canMerge(ordered.rows().get(0), ordered.rows().get(1)));
    }

    @Test
    void blocksMergeThatWouldReorderClausesInsideOneSegment() {
        Project base = sampleProject();
        List<Unit> units = List.of(
                new Unit(1, 2, 4_100, 4_600, "ko", "S1", "앞", List.of(new Word(4_150, 4_600, "앞")), null),
                new Unit(2, 2, 4_700, 4_900, "ko", "S1", "…", List.of(new Word(4_700, 4_900, "…")), null),
                new Unit(3, 2, 5_000, 5_500, "ko", "S1", "뒤", List.of(new Word(5_000, 5_500, "뒤")), null));
        RowsResult rowsResult = new RowsResult(StageStore.CURRENT_VERSION, "llm", VideoType.FREE,
                Map.of("S1", SpeakerRole.INTERVIEWEE), units,
                List.of(new UnitRow("r1", RowKind.LINE, List.of(1, 3), List.of())), List.of(2));
        Row around = new Row("r1", RowKind.LINE, 4_150L, "S1", "앞 뒤", null, List.of(2), List.of());
        Project hidden = new Project(base.version(), base.source(), base.meta(), base.videoType(), base.speakers(),
                base.sttSegments(), List.of(around), List.of(), base.glossary(), base.stages());
        Project restored = ReviewEdits.restoreIgnoredUnit(hidden, 2, rowsResult);
        assertEquals(List.of("r1", "ru2"), restored.rows().stream().map(Row::id).toList());

        assertFalse(RowSplitMerge.canMerge(restored.rows().get(0), restored.rows().get(1), rowsResult));
        assertThrows(IllegalArgumentException.class, () -> RowSplitMerge.mergeRows(restored, 0, rowsResult));

        // 절 순서대로인 원래 행·되살린 행은 계속 병합된다.
        RowsResult ordered = new RowsResult(StageStore.CURRENT_VERSION, "llm", VideoType.FREE,
                rowsResult.speakerRoles(), units,
                List.of(new UnitRow("r1", RowKind.LINE, List.of(1), List.of()),
                        new UnitRow("r2", RowKind.LINE, List.of(3), List.of())), List.of(2));
        Row last = new Row("r2", RowKind.LINE, 5_000L, "S1", "뒤", null, List.of(2), List.of());
        Row head = new Row("r1", RowKind.LINE, 4_150L, "S1", "앞", null, List.of(2), List.of());
        assertTrue(RowSplitMerge.canMerge(head, restored.rows().get(1), ordered));
        assertTrue(RowSplitMerge.canMerge(restored.rows().get(1), last, ordered));
        assertTrue(RowSplitMerge.canMerge(head, last, ordered));
        // 같은 구간을 분리한 행은 rows.json에서 절을 찾지 못해도 병합된다.
        Project split = RowSplitMerge.splitRow(hidden, 0, 0, "앞", "뒤", null, null, rowsResult);
        assertTrue(RowSplitMerge.canMerge(split.rows().get(0), split.rows().get(1), rowsResult));
    }

    @Test
    void mergesAdjacentQuestionJaRowsWithoutStartMsOrSpeaker() {
        Project base = sampleProject();
        Project twoQuestions = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(
                        new Row("q1", RowKind.QUESTION_JA, null, null, null, "最初の質問", List.of(1), List.of()),
                        new Row("q2", RowKind.QUESTION_JA, null, null, null, "続きの質問", List.of(2),
                                List.of(Flag.TEXT_UNSURE))),
                List.of(), base.glossary(), base.stages());

        Project merged = RowSplitMerge.mergeRows(twoQuestions, 0);
        assertEquals(1, merged.rows().size());
        Row q = merged.rows().get(0);
        assertEquals("q1+m", q.id());
        assertEquals(RowKind.QUESTION_JA, q.kind());
        assertNull(q.startMs());
        assertNull(q.speakerId());
        assertNull(q.ko());
        assertEquals("最初の質問 続きの質問", q.ja());
        assertEquals(List.of(1, 2), q.segIds());
        assertEquals(List.of(Flag.TEXT_UNSURE), q.flags());
    }

    @Test
    void changesVideoTypeIncludingAutoDetectNull() {
        Project base = sampleProject();
        assertEquals(VideoType.FREE, ReviewEdits.setVideoType(base, VideoType.FREE).videoType());
        assertNull(ReviewEdits.setVideoType(base, null).videoType());
    }
}
