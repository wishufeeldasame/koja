package koja.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import koja.ui.RowSplitMerge.SplitPlan;
import org.junit.jupiter.api.Test;

class ReviewEditsTest {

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

        assertEquals(List.of(3), ReviewEdits.ignoredSegments(base).stream().map(SttSegment::id).toList());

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
    void hideRowMovesExclusiveSegmentsToIgnoredAndPreservesSharedSegments() {
        Project base = sampleProject();

        Project hidden = ReviewEdits.hideRow(base, 1);
        assertEquals(2, hidden.rows().size());
        assertEquals(List.of(2, 3), hidden.ignoredSegIds());

        // D-045처럼 두 행이 같은 segId(1)를 공유할 때 한 행만 숨기면 segId 1은 무시 목록에 넣지 않는다.
        Project shared = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(
                        base.rows().get(0),
                        new Row("r1_ko", RowKind.LINE, 1_200L, "S1", "첫 답변입니다", null, List.of(1), List.of())),
                List.of(3), base.glossary(), base.stages());
        Project hideOneShared = ReviewEdits.hideRow(shared, 0);
        assertEquals(List.of(3), hideOneShared.ignoredSegIds());
    }

    @Test
    void updatesSpeakerNameAndConfirmationPropagatesToRows() {
        Project base = sampleProject();

        Project confirmed = ReviewEdits.updateSpeaker(base, "S2", "선수B", true);
        assertEquals("선수B", confirmed.speakers().get(1).name());
        assertTrue(confirmed.speakers().get(1).confirmed());
        // S2의 행 r4에서 SPEAKER_UNSURE가 해제되고 TEXT_UNSURE는 유지된다.
        assertEquals(List.of(Flag.TEXT_UNSURE), confirmed.rows().get(2).flags());

        // 확정 → 미확정으로 되돌리면 SPEAKER_UNSURE가 다시 붙는다.
        Project unconfirmed = ReviewEdits.updateSpeaker(confirmed, "S2", "화자 미확인 1", false);
        assertFalse(unconfirmed.speakers().get(1).confirmed());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), unconfirmed.rows().get(2).flags());
    }

    @Test
    void addsNewSpeakerWithNextUnusedIdAndAssignsRowSpeaker() {
        Project base = sampleProject();
        Project added = ReviewEdits.addSpeaker(base, "인터뷰어", true);
        assertEquals(3, added.speakers().size());
        assertEquals("S3", added.speakers().get(2).id());

        Project reassigned = ReviewEdits.setRowSpeaker(added, 2, "S3");
        assertEquals("S3", reassigned.rows().get(2).speakerId());
        assertEquals(List.of(Flag.TEXT_UNSURE), reassigned.rows().get(2).flags());

        Project unassigned = ReviewEdits.setRowSpeaker(reassigned, 2, null);
        assertNull(unassigned.rows().get(2).speakerId());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), unassigned.rows().get(2).flags());
    }

    @Test
    void changesRowKindRespectingQuestionJaRules() {
        Project base = sampleProject();

        // LINE → QUESTION_KO: 시간·화자·텍스트 유지
        Project qko = ReviewEdits.setRowKind(base, 1, RowKind.QUESTION_KO);
        assertEquals(RowKind.QUESTION_KO, qko.rows().get(1).kind());
        assertEquals(4_150L, qko.rows().get(1).startMs());
        assertEquals("S1", qko.rows().get(1).speakerId());

        // LINE → QUESTION_JA: 시간·화자·한국어·SPEAKER_UNSURE 비움
        Project qja = ReviewEdits.setRowKind(base, 2, RowKind.QUESTION_JA);
        Row changed = qja.rows().get(2);
        assertEquals(RowKind.QUESTION_JA, changed.kind());
        assertNull(changed.startMs());
        assertNull(changed.speakerId());
        assertNull(changed.ko());
        assertEquals("다음 질문입니다", changed.ja());
        assertEquals(List.of(Flag.TEXT_UNSURE), changed.flags());

        // QUESTION_JA → LINE: 연결된 STT 구간에서 시간·화자·한국어 후보 복구
        Project backToLine = ReviewEdits.setRowKind(base, 0, RowKind.LINE);
        Row restored = backToLine.rows().get(0);
        assertEquals(RowKind.LINE, restored.kind());
        assertEquals(1_200L, restored.startMs());
        assertEquals("S2", restored.speakerId());
        assertEquals("첫 답변입니다", restored.ko());
        assertEquals(List.of(Flag.SPEAKER_UNSURE), restored.flags());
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

        // QUESTION_JA에는 SPEAKER_UNSURE를 달지 않는다.
        Project qjaFlagAttempt = ReviewEdits.setFlag(base, 0, Flag.SPEAKER_UNSURE, true);
        assertEquals(List.of(), qjaFlagAttempt.rows().get(0).flags());
    }

    @Test
    void splitsSingleSegmentRowUsingWordTimestamps() {
        Project base = sampleProject();
        SplitPlan plan = RowSplitMerge.defaultSplitPlan(base, 1);

        assertEquals("안녕하세요.", plan.firstKo());
        assertEquals("반갑습니다.", plan.secondKo());
        assertEquals(5_400L, plan.secondStartMs());

        Project split = RowSplitMerge.splitRow(base, 1, 0, plan.firstKo(), plan.secondKo(), "こんにちは。", "初めまして。");
        assertEquals(4, split.rows().size());
        Row first = split.rows().get(1);
        Row second = split.rows().get(2);
        assertEquals("r2", first.id());
        assertEquals("r2_2", second.id());
        assertEquals(4_150L, first.startMs());
        assertEquals(5_400L, second.startMs());
        assertEquals(List.of(2), first.segIds());
        assertEquals(List.of(2), second.segIds());
        assertEquals("안녕하세요.", first.ko());
        assertEquals("반갑습니다.", second.ko());
    }

    @Test
    void splitsMultiSegmentRowBySegmentBoundary() {
        Project base = sampleProject();
        Row multi = new Row("r_multi", RowKind.LINE, 4_150L, "S1", "안녕하세요. 반갑습니다. 다음 질문입니다", null,
                List.of(2, 4), List.of());
        Project withMulti = new Project(
                base.version(), base.source(), base.meta(), base.videoType(), base.speakers(), base.sttSegments(),
                List.of(multi), List.of(1, 3), base.glossary(), base.stages());

        SplitPlan plan = RowSplitMerge.splitPlanAtSegment(withMulti, 0, 1);
        assertEquals(1, plan.segSplitIndex());
        assertEquals("안녕하세요. 반갑습니다.", plan.firstKo());
        assertEquals("다음 질문입니다", plan.secondKo());
        assertEquals(11_100L, plan.secondStartMs());

        Project split = RowSplitMerge.splitRow(withMulti, 0, 1, plan.firstKo(), plan.secondKo(), null, null);
        assertEquals(2, split.rows().size());
        assertEquals(List.of(2), split.rows().get(0).segIds());
        assertEquals(List.of(4), split.rows().get(1).segIds());
        assertEquals(4_150L, split.rows().get(0).startMs());
        assertEquals(11_100L, split.rows().get(1).startMs());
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
        assertEquals("r2", combined.id());
        assertEquals(RowKind.LINE, combined.kind());
        assertEquals(4_150L, combined.startMs());
        assertEquals("S1", combined.speakerId());
        assertEquals("안녕하세요. 반갑습니다. 다음 질문입니다", combined.ko());
        assertEquals("こんにちは。", combined.ja());
        assertEquals(List.of(2, 4), combined.segIds());
        assertEquals(List.of(Flag.SPEAKER_UNSURE, Flag.TEXT_UNSURE), combined.flags());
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
